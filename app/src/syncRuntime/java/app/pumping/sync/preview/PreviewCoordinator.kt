package app.pumping.sync.preview

import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.transport.CombinedIpRetry
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.metricResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import us.voidpoint.arqs.e2ee.RelationshipId

/** One owner schedules both routes against one durable application outbox. */
internal class PreviewCoordinator(private val observe: (ObservationEvent) -> Unit) {
    data class Outcome(
        val paired: Boolean,
        val direct: ResultCode?,
        val relay: ResultCode?,
        val pending: Int,
        val custody: Int,
        val directReceipts: Int,
        val relayReceipts: Int,
        val freshness: FreshnessCheck? = null,
        val pulled: Int = 0,
        val receivedViaRelay: Int = 0,
        val sentDirectly: Int = 0,
        val relayRouteReady: Boolean? = null,
    ) {
        val directProgress get() = sentDirectly > 0 || pulled > 0
        val needsDirectFollowup get() = directProgress && freshness != FreshnessCheck.VERIFIED
    }

    private var relayFailed = false
    private var cached: Pair<RelationshipId, OpaqueRoute>? = null
    private var nextEnrollment = 0L
    private var nextIntent = 0L
    private val ipRetry = CombinedIpRetry()

    fun retryDirect() {
        cached = null
        ipRetry.connected()
    }

    suspend fun advance(
        replica: SecurePreview,
        direct: (suspend (RelationshipId) -> OpaqueRoute?)?,
        relay: PreviewRelayPort?,
        pollDue: Boolean,
        checkDirect: Boolean = false,
    ): Outcome = coroutineScope {
        val peer = withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() }
            ?: return@coroutineScope Outcome(false, null, null, 0, 0, 0, 0)
        val beforeDirect = replica.receiptCount(PathKind.IP)
        val beforeRelay = replica.receiptCount(PathKind.ARQS)
        val beforeIncoming = replica.relayApplicationCount()
        val beforeRelayFreshness = replica.lastRelayReconciliation
        val initial = replica.pending(peer, if (relay == null) 4 else 1)
        val relayReady = relay?.hasRoute(peer) == true
        val directDue = direct != null && ipRetry.mayAttempt(syncClock(), relayReady = relayReady && !relayFailed)
        val poll = if (relay != null && pollDue) async {
            attempt(5_000) {
                if (relay.cycle(replica, submitPending = false, checkProgress = !directDue)) ResultCode.SUCCESS else ResultCode.UNAVAILABLE
            }
        } else null
        var directResult: ResultCode? = null
        var directReceipts = 0
        var pulled = 0
        var freshness: FreshnessCheck? = null
        val enroll = relay != null && directDue && !relayReady && syncClock() >= nextEnrollment
        val intent = directDue && syncClock() >= nextIntent && replica.directIntentPending(peer)
        if (direct != null && directDue && (initial.isNotEmpty() || checkDirect || enroll || intent)) {
            val started = syncClock()
            val route = cached?.takeIf { it.first == peer }?.second ?: try {
                withTimeoutOrNull(2_200) { direct(peer) }?.also { cached = peer to it }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            if (route != null && intent) {
                nextIntent = syncClock() + 8_000
                attempt(1_200) { replica.probe(peer, route); ResultCode.SUCCESS }
            }
            // The route offer has its own budget before any ordinary batch. A slow data transfer
            // cannot consume it, and at most one offer per interval leaves a turn for the records.
            if (enroll) {
                nextEnrollment = syncClock() + 15_000
                if (route != null && replica.peerAllows(peer, SyncTransport.RELAY)) {
                    val result = attempt(7_000) {
                        if (replica.enrollRelay(peer, route, requireNotNull(relay))) ResultCode.SUCCESS else ResultCode.PENDING
                    }
                    observe(ObservationEvent(Observation.RELAY_ROUTE_ENROLLMENT, result, PathKind.ARQS))
                }
            }
            directResult = attempt(if (relay == null) 20_000 else 2_200) {
                if (route == null) return@attempt ResultCode.UNAVAILABLE
                if (!replica.peerAllows(peer, SyncTransport.IP)) {
                    if (!intent) replica.probe(peer, route)
                    return@attempt ResultCode.UNAVAILABLE
                }
                for (group in initial) {
                    try {
                        replica.send(peer, group, route)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: Exception) {
                        // A peer that missed our activation can only answer a control request.
                        replica.reconcileDirect(peer, route)
                        throw failure
                    }
                    directReceipts++
                }
                // Always give the remote outbox a turn, including while we have our own backlog.
                // Small slices let ARQS polling and lifecycle cancellation stay responsive.
                repeat(if (relay == null) 4 else 1) {
                    freshness = replica.reconcileDirect(peer, route)
                    if (freshness != FreshnessCheck.RECEIVED) return@attempt ResultCode.SUCCESS
                    pulled++
                }
                ResultCode.SUCCESS
            }
            when (directResult) {
                ResultCode.SUCCESS -> ipRetry.connected()
                ResultCode.UNAVAILABLE, ResultCode.DISCONNECTED, ResultCode.TIMEOUT -> {
                    cached = null
                    if (relayReady) ipRetry.unavailable(syncClock())
                }
                else -> cached = null
            }
            observe(ObservationEvent(Observation.PREVIEW_CONNECT, directResult, PathKind.IP,
                durationMs = syncClock() - started))
            if (relayFailed && directReceipts > 0) {
                observe(ObservationEvent(Observation.ROUTE_FALLBACK, ResultCode.SUCCESS, PathKind.IP,
                    fromPath = PathKind.ARQS))
                relayFailed = false
            }
        }

        val directUnavailable = directResult != ResultCode.SUCCESS
        val offerRelay = replica.pendingCount(peer) > 0 && directUnavailable
        val checkViaRelay = directDue && directUnavailable && pollDue
        val submission = if (relay != null && (offerRelay || checkViaRelay)) {
            if (directResult != null) observe(ObservationEvent(Observation.ROUTE_FALLBACK, ResultCode.STARTED,
                PathKind.ARQS, fromPath = PathKind.IP))
            attempt(6_000) {
                if (relay.cycle(replica, submitPending = offerRelay, pollInbox = poll == null, checkProgress = checkViaRelay)) ResultCode.SUCCESS else ResultCode.UNAVAILABLE
            }.also { result ->
                if (directResult != null) observe(ObservationEvent(Observation.ROUTE_FALLBACK, when {
                    result != ResultCode.SUCCESS -> result
                    relay.custodyCount(replica, peer) > 0 -> ResultCode.QUEUED
                    else -> ResultCode.PENDING
                }, PathKind.ARQS, fromPath = PathKind.IP))
            }
        } else null
        val polled = poll?.await()
        val relayResult = if (submission == null || submission == ResultCode.SUCCESS) polled ?: submission else submission
        if (relayResult != null) relayFailed = relayResult != ResultCode.SUCCESS
        val verifiedViaRelay = replica.lastRelayReconciliation != beforeRelayFreshness
        Outcome(true, directResult, relayResult, replica.pendingCount(peer), relay?.custodyCount(replica, peer) ?: 0,
            replica.receiptCount(PathKind.IP) - beforeDirect, replica.receiptCount(PathKind.ARQS) - beforeRelay,
            freshness.takeIf { directResult == ResultCode.SUCCESS }
                ?: FreshnessCheck.VERIFIED.takeIf { verifiedViaRelay },
            pulled, replica.relayApplicationCount() - beforeIncoming, directReceipts, relay?.hasRoute(peer))
    }

    private suspend fun attempt(budgetMs: Long, block: suspend () -> ResultCode): ResultCode =
        try {
            withTimeoutOrNull(budgetMs) { block() } ?: ResultCode.TIMEOUT
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            failure.metricResult()
        }
}
