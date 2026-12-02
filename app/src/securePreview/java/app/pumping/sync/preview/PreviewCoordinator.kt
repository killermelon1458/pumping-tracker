package app.pumping.sync.preview

import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.transport.OpaqueRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import us.voidpoint.arqs.e2ee.RelationshipId

/** One foreground owner schedules the two routes against the same durable application outbox. */
internal class PreviewCoordinator(private val observe: (ObservationEvent) -> Unit) {
    data class Outcome(
        val paired: Boolean,
        val direct: ResultCode?,
        val relay: ResultCode?,
        val pending: Int,
        val custody: Int,
        val directReceipts: Int,
        val relayReceipts: Int,
    )

    private var relayFailed = false
    private var cached: Pair<RelationshipId, OpaqueRoute>? = null

    fun retryDirect() { cached = null }

    suspend fun advance(
        replica: SecurePreview,
        direct: (suspend (RelationshipId) -> OpaqueRoute?)?,
        relay: PreviewRelayPort?,
        pollDue: Boolean,
        checkDirect: Boolean = false,
    ): Outcome {
        val peer = withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() }
            ?: return Outcome(false, null, null, 0, 0, 0, 0)
        val initial = replica.pending(peer)
        var directResult: ResultCode? = null
        var relayResult: ResultCode? = null
        var directReceipts = 0
        if (direct != null && (initial.isNotEmpty() || checkDirect)) {
            val started = syncClock()
            directResult = attempt(if (relay == null) 20_000 else 2_200) {
                val route = cached?.takeIf { it.first == peer }?.second
                    ?: direct(peer)?.also { cached = peer to it }
                    ?: return@attempt ResultCode.UNAVAILABLE
                for (group in initial.take(if (relay == null) 4 else 1)) {
                    replica.send(peer, group, route)
                    directReceipts++
                }
                ResultCode.SUCCESS
            }
            if (directResult != ResultCode.SUCCESS) retryDirect()
            observe(ObservationEvent(Observation.PREVIEW_CONNECT, directResult, PathKind.IP,
                durationMs = syncClock() - started))
            if (relayFailed && directReceipts > 0) {
                observe(ObservationEvent(Observation.ROUTE_FALLBACK, ResultCode.SUCCESS, PathKind.IP,
                    fromPath = PathKind.ARQS))
                relayFailed = false
            }
        }

        val afterDirect = replica.pending(peer)
        // Poll incoming independently of direct success. Only submit outbound when direct
        // is unavailable. A successful bounded LAN batch keeps preference for the next batch.
        val offerRelay = afterDirect.isNotEmpty() && directResult != ResultCode.SUCCESS
        if (relay != null && (pollDue || offerRelay)) {
            val fallback = offerRelay && directResult != null
            if (fallback) observe(ObservationEvent(Observation.ROUTE_FALLBACK, ResultCode.STARTED,
                PathKind.ARQS, fromPath = PathKind.IP))
            relayResult = attempt(6_000) {
                if (relay.cycle(replica, submitPending = offerRelay)) ResultCode.SUCCESS else ResultCode.UNAVAILABLE
            }
            if (relayResult != ResultCode.SUCCESS) relayFailed = true
            val relayOutcome = when {
                relayResult != ResultCode.SUCCESS -> relayResult
                replica.relayCustodyCount(peer) > 0 -> ResultCode.QUEUED
                else -> ResultCode.PENDING
            }
            if (fallback) observe(ObservationEvent(Observation.ROUTE_FALLBACK, relayOutcome,
                PathKind.ARQS, fromPath = PathKind.IP))
        }
        val remaining = replica.pending(peer)
        val remainingIds = remaining.mapTo(hashSetOf()) { it.id }
        val confirmed = afterDirect.count { it.id !in remainingIds }
        return Outcome(true, directResult, relayResult, remaining.size, replica.relayCustodyCount(peer),
            directReceipts, confirmed)
    }

    private suspend fun attempt(budgetMs: Long, block: suspend () -> ResultCode): ResultCode =
        try {
            withTimeoutOrNull(budgetMs) { block() } ?: ResultCode.TIMEOUT
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            ResultCode.FAILURE
        }
}
