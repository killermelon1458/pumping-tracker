package app.pumping.sync.preview

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.R
import app.pumping.data.Allocation
import app.pumping.data.Feeding
import app.pumping.data.FeedingWithdrawalRequest
import app.pumping.data.PumpDatabase
import app.pumping.data.Repository
import app.pumping.data.Session
import app.pumping.data.saveFeeding
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.SyncGroup
import app.pumping.sync.SyncProgress
import app.pumping.sync.installSyncTriggers
import app.pumping.sync.transport.OpaqueRoute
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import org.json.JSONObject
import us.voidpoint.arqs.e2ee.ApplicationContext
import us.voidpoint.arqs.e2ee.E2ee
import us.voidpoint.arqs.e2ee.E2eeConfig
import us.voidpoint.arqs.e2ee.InspectedArtifact
import us.voidpoint.arqs.e2ee.InspectedInvitation
import us.voidpoint.arqs.e2ee.InspectedResponse
import us.voidpoint.arqs.e2ee.PairingApproval
import us.voidpoint.arqs.e2ee.ReceiveOutcome
import us.voidpoint.arqs.e2ee.OpenResult
import us.voidpoint.arqs.e2ee.VerifiedMessage
import us.voidpoint.arqs.e2ee.RelationshipId
import us.voidpoint.arqs.e2ee.android.AndroidE2ee
import us.voidpoint.arqs.e2ee.android.AndroidE2eeClock
import us.voidpoint.arqs.e2ee.android.AndroidKeystoreKeyProtector
import us.voidpoint.arqs.e2ee.android.BackupExclusion
import us.voidpoint.arqs.e2ee.android.SupportSqliteStores
import us.voidpoint.arqs.e2ee.android.TransactionRunner

/** No connection to the app's production repository, backup flow or user-supplied record data. */
internal class SecurePreview private constructor(
    private val room: PumpDatabase,
    private val e2ee: E2ee,
    private val observe: (ObservationEvent) -> Unit,
) : Closeable {
    private val repository = Repository(room, observe = observe)
    private val reconciliation = MutableStateFlow<Long?>(null)
    val lastReconciliation = reconciliation.asStateFlow()
    private data class RelayProbe(val peer: RelationshipId, val id: UUID, val progress: SyncProgress, val started: Long)
    private val relayProbe = java.util.concurrent.atomic.AtomicReference<RelayProbe>()
    private val relayApplications = java.util.concurrent.atomic.AtomicInteger()
    private val ipReceipts = java.util.concurrent.atomic.AtomicInteger()
    private val relayReceipts = java.util.concurrent.atomic.AtomicInteger()
    private val successfulPath = MutableStateFlow<Pair<PathKind, Long>?>(null)
    val lastSuccessfulPath = successfulPath.asStateFlow()
    fun relayApplicationCount(): Int = relayApplications.get()
    fun receiptCount(path: PathKind) = (if (path == PathKind.ARQS) relayReceipts else ipReceipts).get()
    private fun authenticatedSuccess(path: PathKind) {
        successfulPath.value = path to System.currentTimeMillis()
    }
    var lastRelayReconciliation: Long? = null
        private set
    val committedChanges = room.syncDao().watchLocal().distinctUntilChanged()
    private val inboundProgress = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val directInboundProgress = inboundProgress.asSharedFlow()
    private fun sql(): SupportSQLiteDatabase = room.openHelper.writableDatabase

    fun activeRelationshipOrNull() = e2ee.relationships()
        .singleOrNull { it.state == us.voidpoint.arqs.e2ee.store.RelationshipState.ACTIVE }?.relationshipId

    fun activeRelationship() = requireNotNull(activeRelationshipOrNull()) { "No single active preview relationship" }

    fun fingerprint(): String = e2ee.identityId.toHex()
    fun invitation(lifetimeMillis: Long? = null) =
        (if (lifetimeMillis == null) e2ee.createInvitation() else e2ee.createInvitation(lifetimeMillis)).text()

    fun inspect(text: String) = e2ee.inspect(text)

    /** The local initiator is the authority for its pending invitation's expiry. */
    fun inspectForReview(text: String): InspectedArtifact = inspect(text).also { artifact ->
        if (artifact is InspectedResponse) {
            val state = e2ee.listInvitations().singleOrNull { it.invitationId == artifact.invitationId }?.state
            if (state == null || state == us.voidpoint.arqs.e2ee.store.InvitationState.EXPIRED ||
                state == us.voidpoint.arqs.e2ee.store.InvitationState.CANCELLED) throw UnavailablePairingReview()
        }
    }
    fun previousPairing(artifact: InspectedArtifact): RelationshipId? =
        e2ee.relationships().singleOrNull { it.state == us.voidpoint.arqs.e2ee.store.RelationshipState.ACTIVE &&
            it.peerIdentityId == artifact.peerIdentityId }?.relationshipId

    /** Call only after explicit approval of the externally authenticated identity. */
    fun approvePhysicallyScanned(artifact: InspectedArtifact, replace: RelationshipId? = null): PairingResult {
        fun approve(approval: PairingApproval): PairingResult = when (artifact) {
            is InspectedInvitation -> e2ee.acceptInvitation(artifact, approval).let {
                PairingResult(it.relationshipId, it.responseText())
            }
            is InspectedResponse -> e2ee.completePairing(artifact, approval).let {
                PairingResult(it.relationshipId, null)
            }
        }
        return try {
            approve(PairingApproval.of(artifact.peerIdentityId))
        } catch (failure: us.voidpoint.arqs.e2ee.E2eeException) {
            if (replace == null || failure.category != us.voidpoint.arqs.e2ee.ErrorCategory.PAIRING_CONFLICT) throw failure
            approve(PairingApproval.replacing(artifact.peerIdentityId, replace))
        }
    }

    suspend fun seed() {
        val started = syncClock()
        val now = System.currentTimeMillis()
        repository.saveSession(Session(start = now - 60_000, end = now, activeSeconds = 60, volume = 25_000))
        observe.timing(Observation.PREVIEW_LOCAL_COMMIT, started)
    }

    suspend fun seedFeedingAndStash() {
        val started = syncClock()
        val now = System.currentTimeMillis()
        repository.addBag(Allocation(100_000, "Fridge", 4), now)
        val bag = repository.dao.allBags().last()
        repository.saveFeeding(
            Feeding(start = now, total = 30_000),
            listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 40_000)),
        )
        observe.timing(Observation.PREVIEW_LOCAL_COMMIT, started)
    }

    suspend fun editSyntheticSession() {
        val session = repository.dao.allSessions().single()
        repository.saveSession(session.copy(volume = session.volume + 1_000))
    }

    suspend fun deleteSyntheticSession() = repository.deleteSession(repository.dao.allSessions().single().id)

    internal suspend fun seedAccumulatedHistory() {
        // Fixed synthetic dates spread out the rows so the transport fixture tests reconciliation
        // throughput independently of the separately tested overlap/duplicate review policy.
        val base = 1_700_000_000_000L
        repeat(12) { index ->
            val start = base + index * 86_400_000L
            repository.saveSession(Session(start = start, end = start + 60_000,
                activeSeconds = 60, volume = 25_000L + index * 1_000L))
            repository.addBag(Allocation(100_000, "Fridge", 4), start)
            val bag = repository.dao.allBags().last()
            repository.saveFeeding(Feeding(start = start, total = 30_000),
                listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 40_000)))
        }
        val sessions = repository.dao.allSessions()
        repository.saveSession(sessions.first().copy(volume = 42_000))
        repository.deleteSession(sessions.last().id)
    }

    suspend fun counts(): String = withContext(Dispatchers.IO) {
        "${queueSize("sessions")} pumps · ${queueSize("feedings")} feeds · ${queueSize("bags")} bags"
    }

    suspend fun groups(): List<SyncGroup> = repository.sync.groups()

    suspend fun outgoing(): List<SyncGroup> {
        val local = repository.sync.localState()
        return groups().filter { it.origin == "${local.replica}/${local.epoch}" }.sortedBy { it.sequence }
    }
    suspend fun sessionCount(): Int = withContext(Dispatchers.IO) { queueSize("sessions") }

    suspend fun prepare(peer: RelationshipId, group: SyncGroup): ByteArray = withContext(Dispatchers.IO) {
        require(group.dataset == DATASET && group.kind != "checkpoint")
        // Only groups in this isolated Room file may leave it.
        require(room.syncDao().group(group.id) == group)
        val peerKey = peer.toHex()
        storedEnvelope(peerKey, group.id) ?: run {
            val sealed = e2ee.seal(peer, encodeGroup(group)).envelopeBytes()
            room.runInTransaction(Callable {
                require(queueSize("preview_outbox") < 64 || storedEnvelope(peerKey, group.id) != null)
                if (isConfirmed(peer, group.id)) sealed
                else {
                    sql().execSQL("INSERT OR IGNORE INTO preview_outbox VALUES (?, ?, ?)", arrayOf(peerKey, group.id, sealed))
                    requireNotNull(storedEnvelope(peerKey, group.id))
                }
            })
        }
    }

    suspend fun send(peer: RelationshipId, group: SyncGroup, route: OpaqueRoute): Unit = withContext(Dispatchers.IO) {
        val preparing = syncClock()
        val wire = prepare(peer, group)
        observe.timing(Observation.PREVIEW_OUTBOX_READY, preparing)
        val sending = syncClock()
        val returned = route.exchange(wire)
        observe.timing(Observation.PREVIEW_EXCHANGE, sending)
        val receiving = syncClock()
        val response = e2ee.open(returned).verifiedMessage ?: error("Unverified application receipt")
        require(response.relationshipId == peer)
        acceptReceipt(response, group, PathKind.IP, receiving)
    }

    private fun acceptReceipt(response: VerifiedMessage, group: SyncGroup, path: PathKind, started: Long): Boolean {
        val receipt = decode(response.payload())
        require(receipt.getString("type") == "receipt" && receipt.getString("id") == group.id &&
            receipt.getString("digest") == group.digest)
        var queuedAt: Long? = null
        var previouslyConfirmed = false
        val prefix = "operation:${response.relationshipId.toHex()}:"
        val suffix = ":${group.id}"
        val accepted = e2ee.acceptVerified(response) { _, _ ->
            previouslyConfirmed = isConfirmed(response.relationshipId, group.id)
            queuedAt = sql().query(
                "SELECT min(queued_at) FROM preview_relay_custody WHERE substr(id,1,length(?))=? AND substr(id,-length(?))=?",
                arrayOf(prefix, prefix, suffix, suffix),
            ).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
            sql().execSQL("DELETE FROM preview_outbox WHERE peer=? AND operation=?", arrayOf(response.relationshipId.toHex(), group.id))
            sql().execSQL(
                "DELETE FROM preview_submissions WHERE substr(id,1,length(?))=? AND substr(id,-length(?))=?",
                arrayOf("operation:${response.relationshipId.toHex()}:", "operation:${response.relationshipId.toHex()}:",
                    ":${group.id}", ":${group.id}"),
            )
            sql().execSQL(
                "DELETE FROM preview_relay_custody WHERE substr(id,1,length(?))=? AND substr(id,-length(?))=?",
                arrayOf("operation:${response.relationshipId.toHex()}:", "operation:${response.relationshipId.toHex()}:",
                    ":${group.id}", ":${group.id}"),
            )
            sql().execSQL("INSERT OR IGNORE INTO preview_confirmed VALUES (?, ?)", arrayOf(response.relationshipId.toHex(), group.id))
        }
        require(accepted.outcome == ReceiveOutcome.ACCEPTED || accepted.outcome == ReceiveOutcome.DUPLICATE)
        observe(ObservationEvent(Observation.PREVIEW_RECEIPT,
            if (accepted.outcome == ReceiveOutcome.ACCEPTED && !previouslyConfirmed) ResultCode.SUCCESS else ResultCode.DUPLICATE,
            path, durationMs = syncClock() - started))
        queuedAt?.let { queued ->
            val duration = System.currentTimeMillis() - queued
            if (duration >= 0) observe(ObservationEvent(Observation.RELAY_CUSTODY_TO_RECEIPT,
                ResultCode.SUCCESS, path, durationMs = duration))
        }
        val confirmed = accepted.outcome == ReceiveOutcome.ACCEPTED && !previouslyConfirmed
        if (confirmed) {
            (if (path == PathKind.ARQS) relayReceipts else ipReceipts).incrementAndGet()
            authenticatedSuccess(path)
        }
        return confirmed
    }

    private suspend fun pendingArguments(peer: RelationshipId): Array<String> {
        val local = repository.sync.localState()
        return arrayOf(local.dataset, "${local.replica}/${local.epoch}", peer.toHex())
    }

    private suspend fun countRows(query: String, peer: RelationshipId): Int =
        sql().query(query, pendingArguments(peer)).use {
            check(it.moveToFirst())
            it.getInt(0)
        }

    suspend fun pendingCount(peer: RelationshipId): Int = withContext(Dispatchers.IO) {
        countRows("SELECT count(*) $PENDING_GROUPS", peer)
    }

    suspend fun confirmedCount(peer: RelationshipId): Int = withContext(Dispatchers.IO) {
        sql().query("SELECT count(*) FROM preview_confirmed WHERE peer=?", arrayOf(peer.toHex())).use {
            check(it.moveToFirst())
            it.getInt(0)
        }
    }

    suspend fun pending(peer: RelationshipId, limit: Int = Int.MAX_VALUE): List<SyncGroup> = withContext(Dispatchers.IO) {
        require(limit > 0)
        val args = pendingArguments(peer)
        sql().query("SELECT g.id $PENDING_GROUPS ORDER BY g.sequence LIMIT ?", args + limit.toString())
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            .mapNotNull { room.syncDao().group(it) }
    }

    /** Checks a paired live peer and pulls at most one missing operation. */
    suspend fun reconcileDirect(peer: RelationshipId, route: OpaqueRoute): FreshnessCheck = withContext(Dispatchers.IO) {
        val started = syncClock()
        val local = repository.sync.progress()
        val nonce = UUID.randomUUID().toString()
        val request = JSONObject().put("type", "progress-v1").put("challenge", nonce).put("progress", local.json())
        val reply = exchangeControl(peer, route, request)
        val body = decode(reply.payload())
        require(body.getString("challenge") == nonce)
        val remote = readProgress(body.getJSONObject("progress"))
        require(remote.dataset == local.dataset)
        val result = when (body.getString("type")) {
            "group" -> {
                val group = decodeGroup(body)
                require(group.dataset == local.dataset && group.kind != "checkpoint")
                val receipt = applyAndReply(acceptVerified(reply, group, PathKind.IP))
                val confirmation = e2ee.open(route.exchange(receipt)).verifiedMessage ?: error("Unverified receipt confirmation")
                require(confirmation.relationshipId == peer)
                val recorded = decode(confirmation.payload())
                require(recorded.optString("type") == "receipt-recorded-v1" &&
                    recorded.optString("id") == group.id && recorded.optString("digest") == group.digest)
                authenticatedSuccess(PathKind.IP)
                FreshnessCheck.RECEIVED
            }
            "progress-v1" -> when {
                remote.checkpoint != local.checkpoint -> FreshnessCheck.CHECKPOINT_REQUIRED
                remote.complete && remote == local && repository.sync.progress() == local -> {
                    reconciliation.value = System.currentTimeMillis()
                    authenticatedSuccess(PathKind.IP)
                    FreshnessCheck.VERIFIED
                }
                else -> FreshnessCheck.DIFFERENT
            }
            else -> error("Unsupported progress response")
        }
        observe(ObservationEvent(Observation.PREVIEW_RECONCILIATION,
            if (result == FreshnessCheck.VERIFIED) ResultCode.SUCCESS else ResultCode.PENDING,
            PathKind.IP, durationMs = syncClock() - started))
        result
    }

    private suspend fun exchangeControl(peer: RelationshipId, route: OpaqueRoute, request: JSONObject): VerifiedMessage {
        val sent = e2ee.seal(peer, request.toString().encodeToByteArray()).envelopeBytes()
        val opened = requireNotNull(e2ee.open(route.exchange(sent)).verifiedMessage)
        require(opened.relationshipId == peer)
        return opened
    }

    suspend fun enrollRelay(peer: RelationshipId, route: OpaqueRoute, relay: PreviewRelayPort): Boolean =
        withContext(Dispatchers.IO) {
            val offer = relay.invite() ?: return@withContext false
            val nonce = UUID.randomUUID().toString()
            val reply = exchangeControl(peer, route, JSONObject().put("type", "relay-route-v1")
                .put("challenge", nonce).put("hint", offer.json()))
            val body = decode(reply.payload())
            require(body.getString("type") == "relay-route-result-v1" && body.getString("challenge") == nonce)
            val confirmed = body.optJSONObject("hint")?.let(RelayHint::decode) ?: return@withContext false
            require(confirmed.code == null)
            relay.approve(peer, confirmed, responding = false)
            relay.hasRoute(peer)
        }

    private suspend fun answerProgress(peer: RelationshipId, body: JSONObject): ByteArray {
        val challenge = body.getString("challenge")
        require(UUID.fromString(challenge).toString() == challenge)
        val remote = readProgress(body.getJSONObject("progress"))
        val local = repository.sync.progress()
        require(remote.dataset == local.dataset)
        val group = if (local.checkpoint == remote.checkpoint) {
            val missing = if (local.through.any { (writer, through) ->
                    through > (remote.through[writer] ?: 0L)
                }) repository.sync.changesSince(remote.through, 1).firstOrNull() else null
            // A progress claim is not a receipt. Re-offer an outstanding group when a
            // previous pull applied it but lost its return receipt.
            missing ?: pending(peer, 1).firstOrNull()
        } else null
        val result = group?.let(::groupJson) ?: JSONObject().put("type", "progress-v1")
        result.put("challenge", challenge).put("progress", local.json())
        val bytes = result.toString().encodeToByteArray()
        require(bytes.size <= PAYLOAD_LIMIT)
        return e2ee.seal(peer, bytes).envelopeBytes()
    }

    /** A relay freshness challenge is short-lived and process-local. A restart creates a fresh challenge. */
    suspend fun relayProgressRequest(peer: RelationshipId): Pair<UUID, ByteArray>? = withContext(Dispatchers.IO) {
        val progress = repository.sync.progress()
        val now = syncClock()
        val previous = relayProbe.get()
        if (previous != null && previous.peer == peer &&
            now - previous.started < if (previous.progress == progress) 30_000 else 2_000) return@withContext null
        val probe = RelayProbe(peer, UUID.randomUUID(), progress, now)
        val json = JSONObject().put("type", "relay-progress-request-v1").put("challenge", probe.id.toString())
        val wire = e2ee.seal(peer, json.toString().encodeToByteArray()).envelopeBytes()
        if (relayProbe.compareAndSet(previous, probe)) probe.id to wire else null
    }

    private suspend fun verifyRelayProgress(verified: VerifiedMessage, body: JSONObject) {
        val probe = relayProbe.get() ?: return
        if (verified.relationshipId != probe.peer || body.optString("challenge") != probe.id.toString() ||
            syncClock() - probe.started > 60_000) return
        val remote = readProgress(body.getJSONObject("progress"))
        val local = repository.sync.progress()
        if (!relayProbe.compareAndSet(probe, null)) return
        val same = local.complete && remote == local && probe.progress == local
        if (same) {
            val time = System.currentTimeMillis()
            lastRelayReconciliation = time
            reconciliation.value = time
            authenticatedSuccess(PathKind.ARQS)
        }
        observe(ObservationEvent(Observation.PREVIEW_RECONCILIATION,
            if (same) ResultCode.SUCCESS else ResultCode.PENDING, PathKind.ARQS,
            durationMs = syncClock() - probe.started))
    }

    /** The caller retains relay custody on any exception, including a failed reply submission. */
    suspend fun relayReceive(peer: RelationshipId, envelope: ByteArray, reply: suspend (ByteArray) -> Unit): Boolean =
        withContext(Dispatchers.IO) {
            val started = syncClock()
            val open = e2ee.open(envelope)
            when (open.status) {
                OpenResult.Status.PERMANENT_REJECT -> return@withContext true
                // Preview routes require pairing first. Leave unverified deferred ciphertext at the relay.
                OpenResult.Status.PAIRING_DEFERRED, OpenResult.Status.TRANSIENT,
                OpenResult.Status.IDENTITY_UNAVAILABLE -> return@withContext false
                OpenResult.Status.VERIFIED -> Unit
            }
            val verified = requireNotNull(open.verifiedMessage)
            if (verified.relationshipId != peer) return@withContext true
            val body = try {
                decode(verified.payload())
            } catch (_: IllegalArgumentException) {
                return@withContext true
            } catch (_: org.json.JSONException) {
                return@withContext true
            }
            when (body.optString("type")) {
                "relay-progress-request-v1" -> {
                    val challenge = body.optString("challenge")
                    if (runCatching { UUID.fromString(challenge).toString() }.getOrNull() != challenge) return@withContext true
                    val response = JSONObject().put("type", "relay-progress-response-v1")
                        .put("challenge", challenge).put("progress", repository.sync.progress().json())
                    reply(e2ee.seal(peer, response.toString().encodeToByteArray()).envelopeBytes())
                }
                "relay-progress-response-v1" -> verifyRelayProgress(verified, body)
                "receipt" -> {
                    val group = room.syncDao().group(body.optString("id"))
                    if (group != null && body.optString("digest") == group.digest) acceptReceipt(verified, group, PathKind.ARQS, started)
                }
                "group" -> {
                    val group = try {
                        decodeGroup(body)
                    } catch (_: org.json.JSONException) {
                        return@withContext true
                    }
                    if (group.dataset != DATASET || group.kind == "checkpoint") return@withContext true
                    val appliedBefore = room.syncDao().receipt(group.id)?.outcome == "applied"
                    val delivery = acceptVerified(verified, group, PathKind.ARQS)
                    // Keep the server copy until apply and the return envelope's relay submission succeed.
                    val receipt = applyAndReply(delivery)
                    if (!appliedBefore) {
                        relayApplications.incrementAndGet()
                        authenticatedSuccess(PathKind.ARQS)
                    }
                    reply(receipt)
                }
            }
            true
        }

    suspend fun probe(peer: RelationshipId, route: OpaqueRoute) = withContext(Dispatchers.IO) {
        val challenge = UUID.randomUUID().toString()
        val wire = e2ee.seal(peer, control("connect", challenge)).envelopeBytes()
        val response = requireNotNull(e2ee.open(route.exchange(wire)).verifiedMessage)
        require(response.relationshipId == peer)
        val body = decode(response.payload())
        require(body.optString("type") == "connected" && body.optString("challenge") == challenge)
    }

    private fun control(type: String, challenge: String) =
        JSONObject().put("type", type).put("challenge", challenge).toString().encodeToByteArray()

    suspend fun rememberPeerRoute(peer: RelationshipId, card: PairingCard) = withContext(Dispatchers.IO) {
        // Retain only routing hints. Public invitation/response data stays with the library.
        val hints = card.copy(artifact = "route", relay = null).encode()
        sql().execSQL("INSERT OR REPLACE INTO preview_peer_route VALUES (?,?)", arrayOf(peer.toHex(), hints))
    }

    suspend fun peerRoute(peer: RelationshipId): PairingCard? = withContext(Dispatchers.IO) {
        sql().query("SELECT hints FROM preview_peer_route WHERE peer=?", arrayOf(peer.toHex())).use {
            if (it.moveToFirst()) PairingCard.decode(it.getString(0)) else null
        }
    }

    suspend fun receive(envelope: ByteArray, relay: PreviewRelayPort? = null): ByteArray = withContext(Dispatchers.IO) {
        val receiving = syncClock()
        val opened = requireNotNull(e2ee.open(envelope).verifiedMessage)
        observe.timing(Observation.PREVIEW_AUTHENTICATE, receiving)
        val body = decode(opened.payload())
        if (body.optString("type") == "relay-route-v1") {
            require(opened.relationshipId == activeRelationshipOrNull())
            val challenge = body.getString("challenge")
            require(UUID.fromString(challenge).toString() == challenge)
            val hint = RelayHint.decode(body.getJSONObject("hint"))
            require(hint.code != null)
            // Consume the authenticated application-level enrollment request before making an external change.
            // An interrupted attempt can use a fresh request and reuse the same active relay link.
            val accepted = e2ee.acceptVerified(opened) { _, _ -> }
            val response = if (accepted.outcome == ReceiveOutcome.ACCEPTED && relay?.enabled() == true) {
                relay.approve(opened.relationshipId, hint, responding = true)
            } else null
            val result = JSONObject().put("type", "relay-route-result-v1").put("challenge", challenge)
                .put("hint", response?.json() ?: JSONObject.NULL)
            e2ee.seal(opened.relationshipId, result.toString().encodeToByteArray()).envelopeBytes()
        } else if (body.optString("type") == "progress-v1") {
            answerProgress(opened.relationshipId, body)
        } else if (body.optString("type") == "receipt") {
            val group = requireNotNull(room.syncDao().group(body.getString("id")))
            if (acceptReceipt(opened, group, PathKind.IP, receiving)) inboundProgress.tryEmit(Unit)
            val result = JSONObject().put("type", "receipt-recorded-v1").put("id", group.id).put("digest", group.digest)
            e2ee.seal(opened.relationshipId, result.toString().encodeToByteArray()).envelopeBytes()
        } else if (body.optString("type") == "connect") {
            val challenge = body.getString("challenge")
            require(UUID.fromString(challenge).toString() == challenge)
            e2ee.seal(opened.relationshipId, control("connected", challenge)).envelopeBytes()
        } else {
            val group = decodeGroup(body)
            require(group.dataset == DATASET && group.kind != "checkpoint")
            val alreadyApplied = room.syncDao().receipt(group.id)?.outcome == "applied"
            applyAndReply(acceptVerified(opened, group, PathKind.IP)).also {
                if (!alreadyApplied) {
                    authenticatedSuccess(PathKind.IP)
                    inboundProgress.tryEmit(Unit)
                }
            }
        }
    }

    private suspend fun applyAndReply(delivery: AcceptedDelivery): ByteArray {
        check(apply(delivery.relationship.toHex(), delivery.message, delivery.operation)) {
            "Preview operation is awaiting reconciliation"
        }
        val group = delivery.operation
        return e2ee.seal(delivery.relationship, JSONObject().put("type", "receipt").put("id", group.id)
            .put("digest", group.digest).toString().encodeToByteArray()).envelopeBytes()
    }

    internal suspend fun accept(envelope: ByteArray): AcceptedDelivery = withContext(Dispatchers.IO) {
        val opened = e2ee.open(envelope).verifiedMessage ?: error("Unverified preview message")
        val group = decodeGroup(decode(opened.payload()))
        require(group.dataset == DATASET && group.kind != "checkpoint")
        acceptVerified(opened, group)
    }

    private fun acceptVerified(opened: VerifiedMessage, group: SyncGroup, path: PathKind? = null): AcceptedDelivery {
        val message = opened.messageId.toHex()
        val peer = opened.relationshipId.toHex()
        val accepted = e2ee.acceptVerified(opened) { _, _ ->
            require(queueSize("preview_inbox") < 64)
            sql().execSQL("INSERT INTO preview_inbox VALUES (?, ?, ?)", arrayOf(peer, message, opened.payload()))
        }
        val result = when (accepted.outcome) {
            ReceiveOutcome.ACCEPTED -> ResultCode.SUCCESS
            ReceiveOutcome.DUPLICATE -> ResultCode.DUPLICATE
            else -> ResultCode.FAILURE
        }
        observe(ObservationEvent(Observation.SECURE_ACCEPTANCE, result, path))
        require(result != ResultCode.FAILURE)
        return AcceptedDelivery(opened.relationshipId, message, group, accepted.outcome)
    }

    suspend fun recoverInbox() = withContext(Dispatchers.IO) {
        val pending = sql().query("SELECT peer,message,payload FROM preview_inbox ORDER BY rowid LIMIT 64").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Triple(cursor.getString(0), cursor.getString(1), cursor.getBlob(2)))
            }
        }
        pending.forEach { (peer, message, bytes) -> apply(peer, message, decodeGroup(decode(bytes))) }
    }

    suspend fun submission(key: String, wire: ByteArray): Pair<UUID, ByteArray> =
        requireNotNull(relaySubmission(key, wire))

    suspend fun relaySubmission(
        key: String, wire: ByteArray, peer: RelationshipId? = null, operation: String? = null,
    ): Pair<UUID, ByteArray>? = withContext(Dispatchers.IO) {
        room.runInTransaction(Callable {
            if (peer != null && operation != null && isConfirmed(peer, operation)) return@Callable null
            val previous = sql().query("SELECT packet,wire FROM preview_submissions WHERE id=?", arrayOf(key))
                .use { if (it.moveToFirst()) UUID.fromString(it.getString(0)) to it.getBlob(1) else null }
            previous ?: run {
                require(queueSize("preview_submissions") < 64)
                val id = UUID.randomUUID()
                sql().execSQL("INSERT INTO preview_submissions VALUES (?,?,?)", arrayOf(key, id.toString(), wire))
                id to wire
            }
        })
    }

    suspend fun relayRetryDue(key: String, now: Long): Boolean = withContext(Dispatchers.IO) {
        sql().query("SELECT queued_at FROM preview_relay_custody WHERE id=?", arrayOf(key)).use {
            !it.moveToFirst() || now - it.getLong(0) !in 0L until 60_000L
        }
    }

    suspend fun relayCustodyCount(peer: RelationshipId): Int = withContext(Dispatchers.IO) {
        val prefix = "operation:${peer.toHex()}:"
        sql().query("SELECT count(*) FROM preview_relay_custody WHERE substr(id,1,length(?))=?",
            arrayOf(prefix, prefix)).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }
    }

    suspend fun submitted(key: String, id: UUID, acceptedAt: Long? = null) = withContext(Dispatchers.IO) {
        room.runInTransaction {
            if (acceptedAt != null) {
                sql().execSQL("""
                    INSERT OR REPLACE INTO preview_relay_custody
                    SELECT id, ? FROM preview_submissions WHERE id=? AND packet=?
                """.trimIndent(), arrayOf<Any>(acceptedAt, key, id.toString()))
            }
            sql().execSQL("DELETE FROM preview_submissions WHERE id=? AND packet=?", arrayOf(key, id.toString()))
        }
    }

    private fun isConfirmed(peer: RelationshipId, group: String): Boolean =
        sql().query("SELECT 1 FROM preview_confirmed WHERE peer=? AND operation=?", arrayOf(peer.toHex(), group))
            .use { it.moveToFirst() }

    private fun queueSize(table: String): Int = sql().query("SELECT count(*) FROM $table").use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    private suspend fun apply(peer: String, message: String, group: SyncGroup): Boolean {
        val applying = syncClock()
        val applied = repository.sync.receive(group)
        observe.timing(Observation.PREVIEW_APPLY, applying,
            if (applied.outcome == "applied") ResultCode.SUCCESS else ResultCode.PENDING)
        if (applied.outcome == "applied") {
            withContext(Dispatchers.IO) {
                sql().execSQL("DELETE FROM preview_inbox WHERE peer=? AND message=?", arrayOf(peer, message))
            }
        }
        return applied.outcome == "applied"
    }

    private fun storedEnvelope(peer: String, operation: String): ByteArray? =
        sql().query("SELECT wire FROM preview_outbox WHERE peer=? AND operation=?", arrayOf(peer, operation))
            .use { if (it.moveToFirst()) it.getBlob(0) else null }

    override fun close() = room.close()

    companion object {
        private const val DATASET = "0a2b4dd8-770c-4bd8-9c50-f47226761c96"
        private const val PENDING_GROUPS = """FROM sync_groups g WHERE g.dataset=? AND g.origin=? AND g.sequence>0
            AND NOT EXISTS (SELECT 1 FROM preview_confirmed c WHERE c.peer=? AND c.operation=g.id)"""
        private const val PAYLOAD_LIMIT = 128 * 1024
        private val SECURITY_CONFIG = E2eeConfig.builder().maxPayloadBytes(PAYLOAD_LIMIT)
            .maxPendingInvitations(4).maxRelationships(4).maxDeferredEntries(0).build()
        private val PREVIEW_CONTEXT = ApplicationContext.of("dev.killermelon1458.pumping.synthetic-preview")

        suspend fun open(context: Context, slot: String = "device", observe: (ObservationEvent) -> Unit = {}): SecurePreview =
            withContext(Dispatchers.IO) {
                require(slot.matches(Regex("[a-z0-9]{1,16}")))
                val folder = File(context.noBackupFilesDir, "secure-preview").apply { mkdirs() }
                val room = Room.databaseBuilder(context, PumpDatabase::class.java, File(folder, "$slot.db").path)
                    .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                    .addCallback(object : RoomDatabase.Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            installSyncTriggers(db)
                            db.execSQL("CREATE TABLE preview_inbox (peer TEXT NOT NULL, message TEXT NOT NULL, payload BLOB NOT NULL, PRIMARY KEY(peer,message))")
                            db.execSQL("CREATE TABLE preview_outbox (peer TEXT NOT NULL, operation TEXT NOT NULL, wire BLOB NOT NULL, PRIMARY KEY(peer,operation))")
                        }
                    }).build()
                try {
                    val database = room.openHelper.writableDatabase
                    database.execSQL("PRAGMA synchronous=FULL")
                    database.execSQL("CREATE TABLE IF NOT EXISTS preview_confirmed (peer TEXT NOT NULL, operation TEXT NOT NULL, PRIMARY KEY(peer,operation))")
                    database.execSQL("CREATE TABLE IF NOT EXISTS preview_submissions (id TEXT PRIMARY KEY NOT NULL, packet TEXT NOT NULL, wire BLOB NOT NULL)")
                    database.execSQL("CREATE TABLE IF NOT EXISTS preview_relay_custody (id TEXT PRIMARY KEY NOT NULL, queued_at INTEGER NOT NULL)")
                    database.execSQL("CREATE TABLE IF NOT EXISTS preview_peer_route (peer TEXT PRIMARY KEY NOT NULL, hints TEXT NOT NULL)")
                    database.query("PRAGMA synchronous").use { check(it.moveToFirst() && it.getInt(0) == 2) }
                    val store = SupportSqliteStores.create(database, object : TransactionRunner {
                        override fun <T> runInTransaction(body: Callable<T>): T = room.runInTransaction(body)
                    })
                    check(BackupExclusion.check(context, store, R.xml.data_extraction_rules, 0).isExcluded) {
                        "Experimental security database must be excluded from backup and transfer"
                    }
                    val protector = AndroidKeystoreKeyProtector.create(context, namespace = "pumping-preview-$slot")
                    val clock = AndroidE2eeClock.create(context)
                    val engine = when (E2ee.probe(store)) {
                        E2ee.IdentityStatus.ABSENT -> AndroidE2ee.initialize(store, protector, PREVIEW_CONTEXT, SECURITY_CONFIG, clock)
                        E2ee.IdentityStatus.PRESENT -> AndroidE2ee.load(store, protector, SECURITY_CONFIG, clock)
                    }
                    val preview = SecurePreview(room, engine, observe)
                    val local = preview.repository.sync.localState()
                    if (!local.linked || local.dataset != DATASET) preview.repository.sync.adoptDataset(DATASET)
                    preview
                } catch (failure: Throwable) {
                    room.close()
                    throw failure
                }
            }

        private fun decode(bytes: ByteArray): JSONObject {
            require(bytes.size in 1..PAYLOAD_LIMIT)
            return JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
        }

        private fun groupJson(g: SyncGroup): JSONObject = JSONObject().put("type", "group")
            .put("id", g.id).put("dataset", g.dataset).put("origin", g.origin).put("sequence", g.sequence)
            .put("context", g.context).put("payload", g.payload).put("digest", g.digest)
            .put("kind", g.kind).put("importEvent", g.importEvent ?: JSONObject.NULL)

        private fun encodeGroup(g: SyncGroup): ByteArray = groupJson(g).toString().encodeToByteArray()
            .also { require(it.size <= PAYLOAD_LIMIT) }

        private fun decodeGroup(j: JSONObject): SyncGroup {
            require(j.getString("type") == "group")
            return SyncGroup(j.getString("id"), j.getString("dataset"), j.getString("origin"),
                j.getLong("sequence"), j.getString("context"), j.getString("payload"),
                j.getString("digest"), j.getString("kind"), if (j.isNull("importEvent")) null else j.getString("importEvent"))
        }
    }
}

internal class UnavailablePairingReview : IllegalStateException()

internal data class PairingResult(val relationship: RelationshipId, val response: String?)

internal data class AcceptedDelivery(
    val relationship: RelationshipId,
    val message: String,
    val operation: SyncGroup,
    val outcome: ReceiveOutcome,
)
