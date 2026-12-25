package app.pumping.sync.preview

import android.content.Context
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.BuildConfig
import app.pumping.PumpingApp
import app.pumping.R
import app.pumping.data.PumpDatabase
import app.pumping.data.Repository
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.SyncGroup
import app.pumping.sync.SyncProgress
import app.pumping.sync.syncHash
import app.pumping.sync.stableJson
import app.pumping.sync.transport.OpaqueRoute
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.Callable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import us.voidpoint.arqs.e2ee.AcceptanceResult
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

/** At most one progress question for each idle mailbox poll (20 s), so each device is confirmed well inside a minute. */
private const val RELAY_PROBE_MS = 15_000L

/** Runtime for the lab and the isolated production-interface build. */
internal class SecurePreview private constructor(
    private val room: PumpDatabase,
    private val e2ee: E2ee,
    private val observe: (ObservationEvent) -> Unit,
    private val repository: Repository,
    private val lab: Boolean,
) : Closeable {
    private val mergeReview = if (lab) null else TrackingMergeReview(repository)

    suspend fun mergePreview(peer: RelationshipId) = requireNotNull(mergeReview).preview(peer)
    suspend fun approveMerge(peer: RelationshipId, stamp: String, action: JoinChoice = JoinChoice.MERGE,
        saveRecovery: (suspend (String) -> Unit)? = null,
    ) = requireNotNull(mergeReview).approve(peer, stamp, action, saveRecovery)

    private val checkpointCache = java.util.concurrent.atomic.AtomicReference<Pair<String, ByteArray>>()
    private fun transfer() = TrackingCheckpointTransfer(sql())

    private suspend fun targetCheckpoint(peer: RelationshipId): CheckpointRequest? {
        val review = mergeReview ?: return null
        return room.withTransaction {
            if (review.fenced(peer)) return@withTransaction null
            val replacement = review.replacement(peer)
            if (replacement != null) transfer().start(peer.toHex(), replacement.dataset, replacement.digest)
            val next = transfer().next(peer.toHex()) ?: return@withTransaction null
            if (replacement != null || dataAllowed(peer) && !checkpointRecoveryBlocked(peer) &&
                repository.sync.localState().dataset == next.dataset) next else null
        }
    }

    private suspend fun checkpointPart(peer: RelationshipId, request: CheckpointRequest): JSONObject? {
        if (lab || peer != activeRelationshipOrNull() || !hasDatasetGrant(peer, request.dataset)) return null
        val checkpoint = repository.sync.retainedCheckpoint() ?: return null
        if (checkpoint.dataset != request.dataset || checkpoint.digest != request.digest) return null
        val encoded = checkpointCache.get()?.takeIf { it.first == checkpoint.digest }?.second
            ?: TrackingCheckpointTransfer.encode(checkpoint).also { checkpointCache.set(checkpoint.digest to it) }
        return TrackingCheckpointTransfer.page(request, encoded)
    }

    private suspend fun storeCheckpointPart(verified: VerifiedMessage, request: CheckpointRequest, page: JSONObject?): Boolean {
        val peer = verified.relationshipId
        if (peer != activeRelationshipOrNull() || targetCheckpoint(peer) != request) return false
        var added = false
        val stored = try { acceptControl(verified) {
            if (mergeReview?.fenced(peer) != false) return@acceptControl false
            if (page == null || validatedControl { transfer().put(peer.toHex(), request, page) } == null) {
                transfer().reject(peer.toHex(), request)
                return@acceptControl false
            }
            added = true
            true
        } } catch (rejected: PermanentlyRejectedMessage) {
            observe(ObservationEvent(Observation.CHECKPOINT, ResultCode.INVALID))
            throw rejected
        }
        if (stored) {
            if (added) recordsMoved()
            recoverTransferredCheckpoint(peer)
        }
        else observe(ObservationEvent(Observation.CHECKPOINT, ResultCode.INVALID))
        inboundProgress.tryEmit(Unit)
        return stored
    }

    private suspend fun checkpointRecoveryBlocked(peer: RelationshipId): Boolean =
        hasUnconfirmedLocalWork(peer) || room.syncDao().hasConflicts()

    private suspend fun recoverTransferredCheckpoint(peer: RelationshipId) {
        if (lab || peer != activeRelationshipOrNull()) return
        val review = requireNotNull(mergeReview)
        try {
            transfer().installWhenComplete(room, peer.toHex(), eligible = {
                !review.fenced(peer) && (review.replacement(peer) != null ||
                    dataAllowed(peer) && !checkpointRecoveryBlocked(peer))
            }) { checkpoint ->
                val replacement = review.replacement(peer)
                if (replacement != null) {
                    require(checkpoint.dataset == replacement.dataset && checkpoint.digest == replacement.digest)
                    review.applyReplacement(peer, checkpoint)
                } else {
                    requireAuthorized(peer, checkpoint.dataset)
                    val progress = repository.sync.progress()
                    if (progress.checkpoint != checkpoint.digest) {
                        val localReplica = repository.sync.replicaId()
                        val cut = JSONObject(checkpoint.context)
                        require(cut.keys().asSequence().all { origin ->
                            origin.substringBefore('/') != localReplica ||
                                cut.getLong(origin) <= (progress.through[origin] ?: 0L)
                        }) { "A remote checkpoint cannot advance locally authored history" }
                        repository.sync.recoverCheckpoint(checkpoint)
                    }
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: RejectedCheckpoint) {
            observe(ObservationEvent(Observation.CHECKPOINT, ResultCode.INVALID))
        } catch (_: Exception) {
            observe(ObservationEvent(Observation.CHECKPOINT, ResultCode.FAILURE))
        }
    }

    private suspend fun offerCheckpointRecovery(peer: RelationshipId, local: SyncProgress, remote: SyncProgress) {
        val digest = remote.checkpoint ?: return
        if (lab || local.dataset != remote.dataset || local.checkpoint == digest || hasUnconfirmedLocalWork(peer)) return
        if (local.checkpoint != null && !local.through.all { (origin, sequence) -> (remote.through[origin] ?: 0L) >= sequence }) return
        room.withTransaction {
            if (checkpointRecoveryBlocked(peer)) return@withTransaction
            requireAuthorized(peer, local.dataset)
            transfer().start(peer.toHex(), local.dataset, digest)
        }
    }

    private suspend fun answerCheckpoint(verified: VerifiedMessage, body: JSONObject): ByteArray? {
        val peer = verified.relationshipId
        val challenge = controlChallenge(body) ?: return null
        val request = validatedControl { CheckpointRequest.read(body.getJSONObject("request")) } ?: return null
        val page = validatedControl { checkpointPart(peer, request) }
        if (!acceptControl(verified) { mergeReview?.fenced(peer) == false && hasDatasetGrant(peer, request.dataset) }) return null
        return e2ee.seal(peer, JSONObject().put("type", "checkpoint-part-v1").put("challenge", challenge)
            .put("page", page ?: JSONObject.NULL).toString().encodeToByteArray()).envelopeBytes()
    }

    private fun Exception.isInvalidControl() = this is IllegalArgumentException || this is JSONException ||
        this is java.nio.charset.CharacterCodingException

    private inline fun <T> validatedControl(block: () -> T): T? = try {
        block()
    } catch (failure: Exception) {
        if (!failure.isInvalidControl()) throw failure
        null
    }

    private fun controlChallenge(body: JSONObject): String? = validatedControl {
        body.getString("challenge").also { require(UUID.fromString(it).toString() == it) }
    }

    /**
     * Shared classification of one E2EE acceptance (GIR-01). True when newly accepted, false for a duplicate.
     * A permanent refusal throws [PermanentlyRejectedMessage], which a relay mailbox removes without retrying.
     * Every other outcome, including a failed storage transaction or application handler, throws
     * [RetryableAcceptance] so the carrier keeps custody. Neither is ever an application-level receipt.
     */
    private fun AcceptanceResult.isNew(): Boolean = when (outcome) {
        ReceiveOutcome.ACCEPTED -> true
        ReceiveOutcome.DUPLICATE -> false
        ReceiveOutcome.PERMANENT_REJECT -> throw PermanentlyRejectedMessage(category?.name)
        else -> throw RetryableAcceptance(outcome.name, failureCause)
    }

    /** Consume deterministic rejections without confusing a failed storage transaction with an ACK. */
    private suspend fun acceptControl(verified: VerifiedMessage, handle: () -> Boolean): Boolean {
        var valid = true
        e2ee.acceptVerified(verified) { _, _ -> valid = handle() }.isNew()
        return valid
    }

    suspend fun retryCheckpoint() = withContext(Dispatchers.IO) {
        val peer = activeRelationshipOrNull() ?: return@withContext
        // Initial Replace still needs a fresh, verified recovery backup.
        if (dataAllowed(peer)) room.withTransaction { transfer().allowRetry(peer.toHex()) }
    }

    suspend fun revokeTrackingPeer(peer: RelationshipId) = withContext(Dispatchers.IO) {
        requireNotNull(mergeReview)
        check(peer == activeRelationshipOrNull())
        room.withTransaction {
            // The adapter owns its own transaction. Revoke application authorization
            // first and leave a durable intent to finish if either commit is interrupted.
            sql().execSQL("INSERT OR IGNORE INTO sync_interface_revocations VALUES (?)", arrayOf(peer.toHex()))
            sql().execSQL("DELETE FROM sync_interface_grants WHERE peer=?", arrayOf(peer.toHex()))
        }
        finishTrackingRevocations()
    }

    private suspend fun finishTrackingRevocations() {
        val review = requireNotNull(mergeReview)
        val pending = sql().query("SELECT peer FROM sync_interface_revocations").use {
            buildList { while (it.moveToNext()) add(RelationshipId.fromHex(it.getString(0))) }
        }
        for (peer in pending) {
            if (activeRelationshipOrNull() == peer) check(e2ee.revokeRelationship(peer))
            room.withTransaction {
                review.forget(peer)
                sql().execSQL("DELETE FROM tracking_peer_name WHERE peer=?", arrayOf(peer.toHex()))
                sql().execSQL("DELETE FROM tracking_mutual_cut WHERE peer=?", arrayOf(peer.toHex()))
                sql().execSQL("DELETE FROM preview_inbox WHERE peer=?", arrayOf(peer.toHex()))
                sql().execSQL("DELETE FROM preview_outbox WHERE peer=?", arrayOf(peer.toHex()))
                sql().execSQL("DELETE FROM preview_confirmed WHERE peer=?", arrayOf(peer.toHex()))
                sql().execSQL("DELETE FROM preview_peer_route WHERE peer=?", arrayOf(peer.toHex()))
                sql().execSQL("DELETE FROM preview_submissions")
                sql().execSQL("DELETE FROM preview_relay_custody")
                for (table in listOf("transport_intent", "transport_intent_attempt", "transport_deferred_receipt")) {
                    if (tableExists(sql(), table)) sql().execSQL("DELETE FROM $table WHERE peer=?", arrayOf(peer.toHex()))
                }
                sql().execSQL("DELETE FROM sync_interface_revocations WHERE peer=?", arrayOf(peer.toHex()))
            }
        }
        if (pending.isNotEmpty()) {
            reconciliation.value = null
            peerCoverage.value = null
            successfulPath.value = null
            checkpointCache.set(null)
        }
    }

    private fun requireLab() = check(lab)
    internal fun labRepository(): Repository {
        requireLab()
        return repository
    }
    internal fun observeLab(operation: Observation, started: Long) = observe.timing(operation, started)

    private suspend fun requireAuthorized(peer: RelationshipId, dataset: String? = null) {
        val local = repository.sync.localState()
        require((dataset == null || local.dataset == dataset) && local.linked)
        if (!lab) check(hasDatasetGrant(peer, local.dataset)) { "Review and approve the shared history before synchronizing" }
    }

    private fun hasDatasetGrant(peer: RelationshipId, dataset: String): Boolean =
        sql().query("SELECT 1 FROM sync_interface_grants WHERE peer=? AND dataset=?", arrayOf(peer.toHex(), dataset))
            .use { it.moveToFirst() }

    suspend fun isAuthorized(peer: RelationshipId): Boolean = withContext(Dispatchers.IO) { canSend(peer) }

    private suspend fun canSend(peer: RelationshipId): Boolean =
        dataAllowed(peer) && (mergeReview?.peerReady(peer) ?: true)

    private fun requirePeerOrigin(peer: RelationshipId, group: SyncGroup) {
        require(mergeReview?.ownsOrigin(peer, group.origin) != false) { "The peer did not author this operation" }
    }

    private suspend fun dataAllowed(peer: RelationshipId): Boolean {
        val local = repository.sync.localState()
        return local.linked && (lab || hasDatasetGrant(peer, local.dataset))
    }
    private val reconciliation = MutableStateFlow<Long?>(null)
    val lastReconciliation = reconciliation.asStateFlow()
    private val transferCount = MutableStateFlow(0)
    val activeTransfers = transferCount.asStateFlow()

    /**
     * Activity indicator only: brackets moving or applying records. Progress probes, polls, receipts and
     * acknowledgments must not use it; freshness is recorded separately and does not depend on it.
     */
    internal suspend fun <T> transferringRecords(block: suspend () -> T): T {
        transferCount.update { it + 1 }
        return try { block() } finally { transferCount.update { it - 1 } }
    }

    private val lastTransfer = MutableStateFlow(0L)
    /** When this device last completed a record transfer: a delivery it sent or a new operation it applied. */
    val transferAt = lastTransfer.asStateFlow()
    private val movement = MutableStateFlow<RecordActivity?>(null)
    val recordActivity = movement.asStateFlow()
    internal fun recordsMoved() {
        val now = syncClock()
        lastTransfer.value = now
        movement.update { it.moved(now) }
    }
    internal fun clearRecordActivity() { lastTransfer.value = 0L; movement.value = null }
    /** A confirmation ends the activity it covers. Records that moved after [seen] was read keep theirs. */
    private fun activityConfirmed(seen: RecordActivity?) {
        if (seen != null) movement.compareAndSet(seen, seen.copy(completed = true))
    }
    internal fun clearRelayProof() { lastRelayProofAt = null }

    suspend fun setLocalDeviceName(name: String) = withContext(Dispatchers.IO) {
        if (lab) return@withContext
        val clean = name.trim().take(48)
        sql().execSQL("INSERT OR IGNORE INTO tracking_device_name VALUES (1, '', 0)")
        sql().execSQL("UPDATE tracking_device_name SET name=?, revision=revision+1 WHERE name<>?", arrayOf(clean, clean))
    }

    suspend fun peerDeviceName(peer: RelationshipId): String? = withContext(Dispatchers.IO) {
        if (lab) return@withContext null
        sql().query("SELECT name FROM tracking_peer_name WHERE peer=?", arrayOf(peer.toHex())).use {
            if (it.moveToFirst()) it.getString(0).takeIf(String::isNotBlank) else null
        }
    }

    private fun attachDeviceName(body: JSONObject): JSONObject {
        if (!lab) sql().query("SELECT name,revision FROM tracking_device_name WHERE id=1").use {
            if (it.moveToFirst()) body.put("deviceName", JSONObject().put("name", it.getString(0)).put("revision", it.getLong(1)))
        }
        return body
    }

    private fun storePeerDeviceName(peer: RelationshipId, body: JSONObject) {
        if (lab) return
        val value = body.optJSONObject("deviceName") ?: return
        val revision = value.optLong("revision", -1)
        val label = value.optString("name")
        if (revision < 0 || label.length > 48 || label.any(Char::isISOControl)) return
        val key = peer.toHex()
        sql().execSQL("INSERT OR IGNORE INTO tracking_peer_name VALUES (?, '', -1)", arrayOf(key))
        sql().execSQL("UPDATE tracking_peer_name SET name=?, revision=? WHERE peer=? AND revision<?",
            arrayOf<Any>(label, revision, key, revision))
    }

    private val peerCoverage = MutableStateFlow<Long?>(null)
    val lastPeerCoverage = peerCoverage.asStateFlow()
    private val freshness = TrackingFreshnessLedger(::sql)

    suspend fun loadTrackingStatus(peer: RelationshipId) = withContext(Dispatchers.IO) {
        if (lab || !dataAllowed(peer)) return@withContext
        val (mutual, covered) = freshness.load(peer.toHex(), repository.sync.localState().dataset)
        reconciliation.value = mutual
        peerCoverage.value = covered
    }

    /**
     * [mutual] is the local progress that an authenticated, challenge-bound comparison found equal to the peer's.
     * Every such comparison re-stamps mutual freshness, including when no records changed since the previous one.
     */
    private suspend fun recordTrackingStatus(peer: RelationshipId, mutual: SyncProgress? = null, coverage: Long? = null) {
        if (lab || !dataAllowed(peer)) return
        val dataset = repository.sync.localState().dataset
        val seen = movement.value
        val agreed = room.withTransaction {
            if (coverage != null) freshness.recordCoverage(peer.toHex(), dataset, coverage)
            (mutual != null && repository.sync.progress() == mutual).also { if (it) freshness.recordMutual(peer.toHex(), dataset) }
        }
        // The new time is published before the activity ends, so nothing shows between "Syncing" and "Synced".
        loadTrackingStatus(peer)
        if (agreed || coverage != null && !hasUnconfirmedLocalWork(peer)) activityConfirmed(seen)
    }

    /**
     * The peer answered this device's own challenge with [remote], and everything in it is here: this device has what the peer
     * has, as of [asked] on its own clock. True also while local changes still wait to be sent (followup 22a).
     */
    private suspend fun confirmCoverage(peer: RelationshipId, remote: SyncProgress, asked: Long) {
        if (!lab && remote.tips.keys == remote.through.keys && repository.sync.covers(remote)) recordTrackingStatus(peer, coverage = asked)
    }

    private suspend fun signedState(): JSONObject = room.withTransaction {
        JSONObject().put("asOf", wallClock()).put("progress", repository.sync.progress().json())
    }

    /** Called inside replay/inbox commit. The summary alone never advances the UI. */
    private fun stageCoverage(peer: RelationshipId, dataset: String, body: JSONObject) {
        if (lab) return
        storePeerDeviceName(peer, body)
        val state = body.optJSONObject("senderState") ?: return
        val at = state.optLong("asOf", 0)
        if (at !in 1L..wallClock()) return
        val raw = state.optJSONObject("progress") ?: return
        val progress = runCatching { readProgress(raw) }.getOrNull() ?: return
        if (progress.dataset != dataset || !progress.complete || progress.tips.keys != progress.through.keys) return
        val encoded = stableJson(progress.json())
        freshness.stage(peer.toHex(), dataset, at, syncHash(encoded), encoded)
    }

    private suspend fun advanceCoverage(peer: RelationshipId) {
        if (lab || !dataAllowed(peer)) return
        val dataset = repository.sync.localState().dataset
        val seen = movement.value
        val before = freshness.load(peer.toHex(), dataset).second ?: 0L
        val covered = room.withTransaction {
            freshness.advance(peer.toHex(), dataset) { repository.sync.covers(readProgress(JSONObject(it))) }
        } ?: return
        loadTrackingStatus(peer)
        if (covered > before && covered == freshness.newest(peer.toHex(), dataset) && !hasUnconfirmedLocalWork(peer)) activityConfirmed(seen)
    }
    private data class RelayProbe(
        val peer: RelationshipId, val id: UUID, val progress: SyncProgress, val started: Long,
        val checkpoint: CheckpointRequest? = null, val asked: Long = wallClock(),
    )
    private val relayProbe = java.util.concurrent.atomic.AtomicReference<RelayProbe>()
    /** Progress questions still inside their 60 seconds. An answer takes two mailbox polls, so a newer one may already be out. */
    private val askedProgress = java.util.concurrent.atomic.AtomicReference<List<RelayProbe>>(emptyList())
    private val relayApplications = java.util.concurrent.atomic.AtomicInteger()
    private val ipReceipts = java.util.concurrent.atomic.AtomicInteger()
    private val relayReceipts = java.util.concurrent.atomic.AtomicInteger()
    private val successfulPath = MutableStateFlow<Pair<PathKind, Long>?>(null)
    val lastSuccessfulPath = successfulPath.asStateFlow()
    fun relayApplicationCount(): Int = relayApplications.get()
    fun receiptCount(path: PathKind) = (if (path == PathKind.ARQS) relayReceipts else ipReceipts).get()
    @Volatile var lastRelayProofAt: Long? = null
        private set

    private fun authenticatedSuccess(path: PathKind) {
        successfulPath.value = path to wallClock()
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

    fun cancelPendingInvitation(text: String) {
        val artifact = inspect(text) as? InspectedInvitation ?: return
        if (e2ee.listInvitations().any { it.invitationId == artifact.invitationId &&
                it.state == us.voidpoint.arqs.e2ee.store.InvitationState.PENDING }) {
            e2ee.cancelInvitation(artifact.invitationId)
        }
    }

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
        require(group.kind != "checkpoint")
        requireAuthorized(peer, group.dataset)
        require(canSend(peer))
        // A caller cannot provide an operation from a different store.
        require(room.syncDao().group(group.id) == group)
        val peerKey = peer.toHex()
        storedEnvelope(peerKey, group.id) ?: run {
            val bytes = if (lab) encodeGroup(group) else {
                val body = attachDeviceName(groupJson(group).put("senderState", signedState()))
                val enriched = withIntent(JSONObject(body.toString()), peer).toString().encodeToByteArray()
                if (enriched.size <= PAYLOAD_LIMIT) enriched
                else body.toString().encodeToByteArray().also { require(it.size <= PAYLOAD_LIMIT) }
            }
            val sealed = e2ee.seal(peer, bytes).envelopeBytes()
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
        val returned = transferringRecords {
            val wire = prepare(peer, group)
            observe.timing(Observation.PREVIEW_OUTBOX_READY, preparing)
            val sending = syncClock()
            route.exchange(wire).also { observe.timing(Observation.PREVIEW_EXCHANGE, sending) }
        }
        val receiving = syncClock()
        val response = e2ee.open(returned).verifiedMessage ?: error("Unverified application receipt")
        require(response.relationshipId == peer)
        // This device just delivered the record, so the completed transfer is real activity.
        if (acceptReceipt(response, group, PathKind.IP, receiving)) recordsMoved()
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
        accepted.isNew()
        observe(ObservationEvent(Observation.PREVIEW_RECEIPT,
            if (accepted.outcome == ReceiveOutcome.ACCEPTED && !previouslyConfirmed) ResultCode.SUCCESS else ResultCode.DUPLICATE,
            path, durationMs = syncClock() - started))
        queuedAt?.let { queued ->
            val duration = wallClock() - queued
            if (duration >= 0) observe(ObservationEvent(Observation.RELAY_CUSTODY_TO_RECEIPT,
                ResultCode.SUCCESS, path, durationMs = duration))
        }
        val confirmed = accepted.outcome == ReceiveOutcome.ACCEPTED && !previouslyConfirmed
        if (confirmed) {
            (if (path == PathKind.ARQS) relayReceipts else ipReceipts).incrementAndGet()
            authenticatedSuccess(path)
        }
        // A receipt is an acknowledgment. It does not move records, so it never drives the activity indicator,
        // in particular when it arrives later through the relay mailbox.
        return confirmed
    }

    private suspend fun pendingArguments(peer: RelationshipId): Array<String> {
        val local = repository.sync.localState()
        val origin = "${local.replica}/${local.epoch}"
        return arrayOf(local.dataset, origin, origin, peer.toHex())
    }

    private suspend fun countRows(query: String, peer: RelationshipId): Int =
        sql().query(query, pendingArguments(peer)).use {
            check(it.moveToFirst())
            it.getInt(0)
        }

    private suspend fun hasUnconfirmedLocalWork(peer: RelationshipId): Boolean =
        countRows("SELECT count(*) $PENDING_GROUPS", peer) != 0

    suspend fun pendingCount(peer: RelationshipId): Int = withContext(Dispatchers.IO) {
        if (canSend(peer)) countRows("SELECT count(*) $PENDING_GROUPS", peer) else 0
    }

    suspend fun confirmedCount(peer: RelationshipId): Int = withContext(Dispatchers.IO) {
        sql().query("SELECT count(*) FROM preview_confirmed WHERE peer=?", arrayOf(peer.toHex())).use {
            check(it.moveToFirst())
            it.getInt(0)
        }
    }

    suspend fun pending(peer: RelationshipId, limit: Int = Int.MAX_VALUE): List<SyncGroup> = withContext(Dispatchers.IO) {
        require(limit > 0)
        if (!canSend(peer)) return@withContext emptyList()
        val args = pendingArguments(peer)
        sql().query("SELECT g.id $PENDING_GROUPS ORDER BY g.sequence LIMIT ?", args + limit.toString())
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            .mapNotNull { room.syncDao().group(it) }
    }

    /** Checks a paired live peer and pulls at most one missing operation. */
    suspend fun reconcileDirect(peer: RelationshipId, route: OpaqueRoute): FreshnessCheck = withContext(Dispatchers.IO) {
        val checkpoint = targetCheckpoint(peer)
        if (checkpoint != null) return@withContext transferringRecords {
            val joining = !canSend(peer)
            val challenge = UUID.randomUUID().toString()
            val reply = exchangeControl(peer, route, JSONObject().put("type", "checkpoint-request-v1")
                .put("challenge", challenge).put("request", checkpoint.json()))
            val body = decode(reply.payload())
            require(body.optString("type") == "checkpoint-part-v1" && body.optString("challenge") == challenge)
            val installed = storeCheckpointPart(reply, checkpoint, body.optJSONObject("page"))
            if (installed && joining && canSend(peer)) exchangeMergeReview(peer, route)
            if (installed) FreshnessCheck.RECEIVED else FreshnessCheck.CHECKPOINT_REQUIRED
        }
        if (mergeReview != null && !canSend(peer)) {
            exchangeMergeReview(peer, route)
            // The reachable peer may have activated before us and need our final approval over this same route.
            if (canSend(peer)) exchangeMergeReview(peer, route)
            return@withContext FreshnessCheck.DIFFERENT
        }
        requireAuthorized(peer)
        val started = syncClock()
        val asked = wallClock()
        val local = repository.sync.progress()
        val nonce = UUID.randomUUID().toString()
        val request = attachDeviceName(JSONObject().put("type", "progress-v1").put("challenge", nonce).put("progress", local.json()))
        if (!lab) request.put("senderState", signedState())
        val reply = exchangeControl(peer, route, withIntent(request, peer))
        val body = decode(reply.payload())
        require(body.getString("challenge") == nonce)
        if (!lab && body.optString("type") == "merge-review-result-v1") {
            require(acceptMergeOffer(reply, body))
            exchangeMergeReview(peer, route)
            return@withContext FreshnessCheck.DIFFERENT
        }
        val remote = readProgress(body.getJSONObject("progress"))
        require(remote.dataset == local.dataset)
        val result = when (body.getString("type")) {
            "group" -> {
                val group = decodeGroup(body)
                require(group.dataset == local.dataset && group.kind != "checkpoint")
                requirePeerOrigin(peer, group)
                val receipt = applyAndReply(acceptVerified(reply, group, PathKind.IP))
                advanceCoverage(peer)
                if (reply.relationshipId == peer) confirmCoverage(peer, remote, asked)
                val confirmation = e2ee.open(route.exchange(receipt)).verifiedMessage ?: error("Unverified receipt confirmation")
                require(confirmation.relationshipId == peer)
                val recorded = decode(confirmation.payload())
                require(recorded.optString("type") == "receipt-recorded-v1" &&
                    recorded.optString("id") == group.id && recorded.optString("digest") == group.digest)
                authenticatedSuccess(PathKind.IP)
                FreshnessCheck.RECEIVED
            }
            "progress-v1" -> {
                val accepted = acceptProgressMetadata(reply, body, local.dataset)
                when {
                remote.checkpoint != local.checkpoint -> FreshnessCheck.CHECKPOINT_REQUIRED
                    accepted && remote.complete && remote == local && repository.sync.progress() == local -> {
                    if (lab) reconciliation.value = wallClock()
                    else recordTrackingStatus(peer, mutual = local)
                    authenticatedSuccess(PathKind.IP)
                    FreshnessCheck.VERIFIED
                }
                else -> {
                    if (accepted) confirmCoverage(peer, remote, asked)
                    FreshnessCheck.DIFFERENT
                }
                }
            }
            else -> error("Unsupported progress response")
        }
        observe(ObservationEvent(Observation.PREVIEW_RECONCILIATION,
            if (result == FreshnessCheck.VERIFIED) ResultCode.SUCCESS else ResultCode.PENDING,
            PathKind.IP, durationMs = syncClock() - started))
        result
    }

    private suspend fun acceptMergeOffer(verified: VerifiedMessage, body: JSONObject): Boolean {
        val review = requireNotNull(mergeReview)
        if (verified.relationshipId != activeRelationshipOrNull()) return false
        val localReplica = repository.sync.replicaId()
        var changed = false
        var rejected = false
        val result = e2ee.acceptVerified(verified) { _, _ ->
            try {
                changed = review.accept(verified.relationshipId, body, localReplica)
            } catch (failure: Exception) {
                if (failure.isInvalidControl()) rejected = true
                throw failure
            }
            if (changed) storePeerDeviceName(verified.relationshipId, body)
        }
        if (rejected) return false
        result.isNew()
        review.commitApproved(verified.relationshipId)
        if (changed) inboundProgress.tryEmit(Unit)
        return true
    }

    private suspend fun exchangeControl(peer: RelationshipId, route: OpaqueRoute, request: JSONObject): VerifiedMessage {
        val sent = e2ee.seal(peer, request.toString().encodeToByteArray()).envelopeBytes()
        val opened = requireNotNull(e2ee.open(route.exchange(sent)).verifiedMessage)
        require(opened.relationshipId == peer)
        return opened
    }

    private suspend fun exchangeMergeReview(peer: RelationshipId, route: OpaqueRoute) {
        val review = requireNotNull(mergeReview)
        val challenge = UUID.randomUUID().toString()
        val reply = exchangeControl(peer, route, attachDeviceName(review.offer(peer, "merge-review-v1", challenge)))
        val body = decode(reply.payload())
        require(body.optString("type") == "merge-review-result-v1" && body.optString("challenge") == challenge)
        require(acceptMergeOffer(reply, body))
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
            relay.approveTrusted(this@SecurePreview, peer, confirmed, responding = false)
            relay.hasRoute(peer)
        }

    suspend fun sealRelayRepair(peer: RelationshipId, proof: RelayRepairProof): ByteArray = withContext(Dispatchers.IO) {
        check(peer == activeRelationshipOrNull() && isAuthorized(peer))
        e2ee.seal(peer, proof.json().toString().encodeToByteArray()).envelopeBytes()
    }

    /** Only repair controls pass this path. Re-driving an exact accepted envelope is safe because the
     * persisted attempt independently checks the next phase, binding and challenge before advancing. */
    suspend fun readRelayRepair(
        peer: RelationshipId, wire: ByteArray, expected: suspend (RelayRepairProof) -> Boolean,
    ): RelayRepairProof? = withContext(Dispatchers.IO) {
        if (peer != activeRelationshipOrNull() || !isAuthorized(peer)) return@withContext null
        val opened = e2ee.open(wire).verifiedMessage ?: return@withContext null
        if (opened.relationshipId != peer) return@withContext null
        val bytes = opened.payload()
        if (bytes.size > 1024) return@withContext null
        val proof = runCatching { RelayRepairProof.decode(decode(bytes)) }.getOrNull() ?: return@withContext null
        if (!expected(proof)) return@withContext null
        try { e2ee.acceptVerified(opened) { _, _ -> }.isNew() }
        catch (_: PermanentlyRejectedMessage) { return@withContext null }
        proof
    }

    @Volatile var localTransportIntent: (() -> Int)? = null
    private val intents by lazy { TransportIntentStore(sql()) }
    private val relayIntentLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun intentDataset(peer: RelationshipId): String? =
        if (localTransportIntent != null && peer == activeRelationshipOrNull() && dataAllowed(peer) && canSend(peer))
            repository.sync.localState().dataset else null

    private fun currentIntent(peer: RelationshipId, dataset: String): IntentState {
        val saved = intents.read(peer.toHex(), dataset)
        val next = saved.withLocal(requireNotNull(localTransportIntent).invoke())
        if (next != saved) intents.write(peer.toHex(), dataset, next)
        return next
    }

    private suspend fun withIntent(body: JSONObject, peer: RelationshipId): JSONObject {
        val dataset = intentDataset(peer) ?: return body
        val state = room.withTransaction { currentIntent(peer, dataset) }
        return body.put("transportIntent", IntentSignal(state.revision, TRACKING_TRANSPORTS,
            state.enabled, state.peerRevision).json(dataset))
    }

    private suspend fun acceptIntent(message: VerifiedMessage, body: JSONObject): Boolean {
        val peer = message.relationshipId
        val dataset = intentDataset(peer) ?: return false
        val signal = IntentSignal.read(body.optJSONObject("transportIntent"), dataset) ?: return false
        val outcome = e2ee.acceptVerified(message) { _, _ -> savePeerIntent(peer, dataset, signal) }
        // Duplicate requests can need the application acknowledgement again.
        outcome.isNew()
        return true
    }

    private fun savePeerIntent(peer: RelationshipId, dataset: String, signal: IntentSignal) {
        val saved = intents.read(peer.toHex(), dataset)
        val next = saved.withPeer(signal)
        if (next != saved) intents.write(peer.toHex(), dataset, next)
    }

    suspend fun peerAllows(peer: RelationshipId, transport: SyncTransport): Boolean = withContext(Dispatchers.IO) {
        val dataset = intentDataset(peer) ?: return@withContext true
        intents.read(peer.toHex(), dataset).allows(transport)
    }

    suspend fun directIntentPending(peer: RelationshipId): Boolean = withContext(Dispatchers.IO) {
        val dataset = intentDataset(peer) ?: return@withContext false
        room.withTransaction { currentIntent(peer, dataset).pending }
    }

    suspend fun relayIntent(peer: RelationshipId, route: String): Pair<UUID, ByteArray>? = withContext(Dispatchers.IO) {
        val dataset = intentDataset(peer) ?: return@withContext null
        relayIntentLock.withLock {
            val state = room.withTransaction { currentIntent(peer, dataset) }
            if (!state.pending) return@withLock null
            val token = "$route:${state.revision}:${state.peerRevision}"
            val now = wallClock()
            val previous = intents.outbound(peer.toHex(), dataset, token)
            if (previous != null && now - previous.sentAt in 0..<60_000L) return@withLock null
            val attempt = previous?.copy(sentAt = now) ?: run {
                val payload = JSONObject().put("type", TRANSPORT_INTENT)
                    .put("transportIntent", IntentSignal(state.revision, TRACKING_TRANSPORTS,
                        state.enabled, state.peerRevision).json(dataset))
                // The security store owns its transaction; sealing must occur outside Room's transaction.
                TransportIntentStore.Attempt(UUID.randomUUID(),
                    e2ee.seal(peer, payload.toString().encodeToByteArray()).envelopeBytes(), now)
            }
            room.withTransaction { intents.saveOutbound(peer.toHex(), dataset, token, attempt) }
            attempt.packet to attempt.wire
        }
    }

    suspend fun deferApplicationReceipt(peer: RelationshipId, delivery: UUID, wire: ByteArray) {
        val dataset = requireNotNull(intentDataset(peer))
        room.withTransaction { intents.defer(peer.toHex(), dataset, delivery, wire) }
    }

    suspend fun deferredApplicationReceipts(peer: RelationshipId): List<Pair<UUID, ByteArray>> {
        val dataset = intentDataset(peer) ?: return emptyList()
        return room.withTransaction { intents.deferred(peer.toHex(), dataset) }
    }

    suspend fun clearDeferredApplicationReceipt(peer: RelationshipId, packet: UUID) {
        val dataset = intentDataset(peer) ?: return
        room.withTransaction { intents.clearDeferred(peer.toHex(), dataset, packet) }
    }

    private suspend fun acceptProgressMetadata(message: VerifiedMessage, body: JSONObject, dataset: String): Boolean {
        if (lab) return true
        val signal = if (intentDataset(message.relationshipId) == dataset)
            IntentSignal.read(body.optJSONObject("transportIntent"), dataset) else null
        val accepted = e2ee.acceptVerified(message) { _, _ ->
            stageCoverage(message.relationshipId, dataset, body)
            if (signal != null) savePeerIntent(message.relationshipId, dataset, signal)
        }.isNew()
        if (accepted) advanceCoverage(message.relationshipId)
        return accepted
    }

    private suspend fun answerProgress(message: VerifiedMessage, body: JSONObject): ByteArray {
        val peer = message.relationshipId
        val challenge = body.getString("challenge")
        require(UUID.fromString(challenge).toString() == challenge)
        val remote = readProgress(body.getJSONObject("progress"))
        val local = repository.sync.progress()
        require(remote.dataset == local.dataset)
        val fresh = acceptProgressMetadata(message, body, local.dataset)
        if (!lab && fresh && remote.complete && remote == local && canSend(peer)) {
            recordTrackingStatus(peer, mutual = local)
        }
        // A held operation can be durably accepted without entering the applied frontier.
        // Offer unconfirmed local operations, and let freshness still reflect unresolved work.
        val group = if (local.checkpoint == remote.checkpoint) pending(peer, 1).firstOrNull() else null
        val result = group?.let(::groupJson) ?: JSONObject().put("type", "progress-v1")
        result.put("challenge", challenge).put("progress", local.json())
        if (!lab) attachDeviceName(result.put("senderState", signedState()))
        val bytes = withIntent(result, peer).toString().encodeToByteArray()
        require(bytes.size <= PAYLOAD_LIMIT)
        return e2ee.seal(peer, bytes).envelopeBytes()
    }

    /** A relay freshness challenge is short-lived and process-local. A restart creates a fresh challenge. */
    suspend fun relayProgressRequest(peer: RelationshipId): Pair<UUID, ByteArray>? = withContext(Dispatchers.IO) {
        val now = syncClock()
        val part = targetCheckpoint(peer)
        if (part != null) {
            val old = relayProbe.get()
            if (old?.peer == peer && old.checkpoint == part && now - old.started < 8_000L) return@withContext null
            val probe = RelayProbe(peer, UUID.randomUUID(), repository.sync.progress(), now, part)
            val wire = e2ee.seal(peer, JSONObject().put("type", "checkpoint-request-v1")
                .put("challenge", probe.id.toString()).put("request", part.json()).toString().encodeToByteArray()).envelopeBytes()
            return@withContext if (relayProbe.compareAndSet(old, probe)) probe.id to wire else null
        }
        if (mergeReview != null && !canSend(peer)) {
            val previous = relayProbe.get()
            if (previous != null && previous.peer == peer && now - previous.started < 8_000L) return@withContext null
            val challenge = UUID.randomUUID()
            val offer = attachDeviceName(mergeReview.offer(peer, "merge-review-v1", challenge.toString()))
            val probe = RelayProbe(peer, challenge, repository.sync.progress(), now)
            if (!relayProbe.compareAndSet(previous, probe)) return@withContext null
            return@withContext challenge to e2ee.seal(peer, offer.toString().encodeToByteArray()).envelopeBytes()
        }
        if (!dataAllowed(peer)) return@withContext null
        val progress = repository.sync.progress()
        val previous = relayProbe.get()
        if (previous != null && previous.peer == peer &&
            now - previous.started < if (previous.progress == progress || pendingCount(peer) > 0) RELAY_PROBE_MS else 2_000) return@withContext null
        val probe = RelayProbe(peer, UUID.randomUUID(), progress, now)
        val json = attachDeviceName(JSONObject().put("type", "relay-progress-request-v1").put("challenge", probe.id.toString()))
        if (!lab) json.put("senderState", signedState())
        val wire = e2ee.seal(peer, withIntent(json, peer).toString().encodeToByteArray()).envelopeBytes()
        if (!relayProbe.compareAndSet(previous, probe)) return@withContext null
        askedProgress.updateAndGet { old -> (old.filter { now - it.started <= 60_000 } + probe).takeLast(4) }
        probe.id to wire
    }

    private data class ConnectionTest(val peer: RelationshipId, val nonce: UUID, val start: Long)
    private val connectionTest = java.util.concurrent.atomic.AtomicReference<ConnectionTest>()
    private val completedTest = MutableStateFlow<UUID?>(null)
    val relayTestResult = completedTest.asStateFlow()

    fun relayTestRequest(peer: RelationshipId, challenge: UUID): ByteArray {
        connectionTest.set(ConnectionTest(peer, challenge, syncClock()))
        return e2ee.seal(peer, control("relay-test-v1", challenge.toString())).envelopeBytes()
    }

    private suspend fun verifyRelayProgress(verified: VerifiedMessage, body: JSONObject) {
        val probe = askedProgress.get().find { it.id.toString() == body.optString("challenge") }
        if (probe == null || verified.relationshipId != probe.peer || syncClock() - probe.started > 60_000) {
            // A late or superseded response is still the peer's authenticated sender state: coverage only, never mutual.
            if (!lab) acceptProgressMetadata(verified, body, repository.sync.localState().dataset)
            return
        }
        val remote = readProgress(body.getJSONObject("progress"))
        val local = repository.sync.progress()
        if (askedProgress.getAndUpdate { old -> old - probe }.none { it === probe }) return
        val accepted = acceptProgressMetadata(verified, body, local.dataset)
        if (accepted) {
            lastRelayProofAt = syncClock()
            offerCheckpointRecovery(verified.relationshipId, local, remote)
        }
        val same = accepted && local.complete && remote == local && probe.progress == local
        if (same) {
            val time = wallClock()
            lastRelayReconciliation = time
            if (lab) reconciliation.value = time
            else recordTrackingStatus(verified.relationshipId, mutual = local)
            authenticatedSuccess(PathKind.ARQS)
        } else if (accepted) confirmCoverage(verified.relationshipId, remote, probe.asked)
        observe(ObservationEvent(Observation.PREVIEW_RECONCILIATION,
            if (same) ResultCode.SUCCESS else ResultCode.PENDING, PathKind.ARQS,
            durationMs = syncClock() - probe.started))
    }

    /** The caller retains relay custody on any exception, including a failed reply submission. */
    /**
     * Process one relay delivery and say what the mailbox should do with it. [RelayDisposition.REJECTED] removes
     * a delivery that can never succeed so it cannot hold the bounded inbox; it applies nothing, sends no
     * receipt and leaves freshness unchanged. Recoverable failures return [RelayDisposition.RETRY] or throw.
     */
    suspend fun relayReceive(
        peer: RelationshipId, envelope: ByteArray, deferred: Boolean = false,
        controlReply: (suspend (ByteArray) -> Unit)? = null, reply: suspend (ByteArray) -> Unit,
    ): RelayDisposition =
        withContext(Dispatchers.IO) {
            try {
                if (dispatchRelay(peer, envelope, deferred, controlReply ?: reply, reply)) RelayDisposition.CONSUMED else RelayDisposition.RETRY
            } catch (rejected: PermanentlyRejectedMessage) {
                observe(ObservationEvent(Observation.SECURE_ACCEPTANCE, ResultCode.INVALID, PathKind.ARQS))
                RelayDisposition.REJECTED
            }
        }

    private suspend fun dispatchRelay(
        peer: RelationshipId, envelope: ByteArray, deferred: Boolean,
        controlReply: suspend (ByteArray) -> Unit, reply: suspend (ByteArray) -> Unit,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val started = syncClock()
            val open = e2ee.open(envelope)
            when (open.status) {
                OpenResult.Status.PERMANENT_REJECT -> throw PermanentlyRejectedMessage(open.category?.name)
                OpenResult.Status.PAIRING_DEFERRED -> return@withContext !deferred
                OpenResult.Status.TRANSIENT, OpenResult.Status.IDENTITY_UNAVAILABLE -> return@withContext false
                OpenResult.Status.VERIFIED -> Unit
            }
            val verified = requireNotNull(open.verifiedMessage)
            if (verified.relationshipId != peer) throw PermanentlyRejectedMessage("RELATIONSHIP_MISMATCH")
            val body = validatedControl { decode(verified.payload()) } ?: throw PermanentlyRejectedMessage("INVALID_PAYLOAD")
            val type = body.optString("type")
            if (deferred && type in setOf("checkpoint-request-v1", "relay-progress-request-v1", "relay-test-v1", "merge-review-v1")) {
                // These probes contain no journal operations. Their caller can retry after resume.
                return@withContext true
            }
            when (type) {
                TRANSPORT_INTENT -> {
                    if (acceptIntent(verified, body) && !body.optBoolean("reply")) {
                        val answer = withIntent(JSONObject().put("type", TRANSPORT_INTENT).put("reply", true), peer)
                        controlReply(e2ee.seal(peer, answer.toString().encodeToByteArray()).envelopeBytes())
                    }
                }
                "checkpoint-request-v1" -> {
                    if (lab || !dataAllowed(peer)) return@withContext true
                    answerCheckpoint(verified, body)?.let { reply(it) }
                    inboundProgress.tryEmit(Unit)
                }
                "checkpoint-part-v1" -> {
                    val probe = relayProbe.get()
                    if (probe?.peer == peer && probe.checkpoint != null &&
                        body.optString("challenge") == probe.id.toString() && syncClock() - probe.started <= 60_000L) {
                        storeCheckpointPart(verified, probe.checkpoint, body.optJSONObject("page"))
                        relayProbe.compareAndSet(probe, null)
                    }
                }
                "relay-test-v1" -> {
                    val challenge = body.getString("challenge")
                    require(UUID.fromString(challenge).toString() == challenge)
                    e2ee.acceptVerified(verified) { _, _ -> }.isNew()
                    reply(e2ee.seal(peer, control("relay-test-result-v1", challenge)).envelopeBytes())
                }
                "relay-test-result-v1" -> {
                    val test = connectionTest.get()
                    if (test?.peer == peer && body.optString("challenge") == test.nonce.toString() &&
                        syncClock() - test.start <= 45_000L) {
                        val fresh = e2ee.acceptVerified(verified) { _, _ -> }.isNew()
                        if (fresh && connectionTest.compareAndSet(test, null)) {
                            lastRelayProofAt = syncClock()
                            completedTest.value = test.nonce
                        }
                    }
                }
                "merge-review-v1" -> {
                    val review = mergeReview ?: return@withContext true
                    val challenge = controlChallenge(body) ?: return@withContext true
                    if (!acceptMergeOffer(verified, body)) return@withContext true
                    val result = attachDeviceName(review.offer(peer, "merge-review-result-v1", challenge))
                    reply(e2ee.seal(peer, result.toString().encodeToByteArray()).envelopeBytes())
                }
                "merge-review-result-v1" -> {
                    val previous = relayProbe.get()
                    if (mergeReview != null && previous?.peer == peer &&
                        body.optString("challenge") == previous.id.toString() && syncClock() - previous.started <= 60_000L) {
                        acceptMergeOffer(verified, body)
                        relayProbe.compareAndSet(previous, null)
                    }
                }
                "relay-progress-request-v1" -> {
                    if (!dataAllowed(peer)) return@withContext true
                    val challenge = body.optString("challenge")
                    if (runCatching { UUID.fromString(challenge).toString() }.getOrNull() != challenge) return@withContext true
                    val local = repository.sync.progress()
                    acceptProgressMetadata(verified, body, local.dataset)
                    if (!peerAllows(peer, SyncTransport.RELAY)) return@withContext true
                    val response = attachDeviceName(JSONObject().put("type", "relay-progress-response-v1")
                        .put("challenge", challenge).put("progress", local.json()))
                    if (!lab) response.put("senderState", signedState())
                    reply(e2ee.seal(peer, withIntent(response, peer).toString().encodeToByteArray()).envelopeBytes())
                }
                "relay-progress-response-v1" -> if (dataAllowed(peer)) verifyRelayProgress(verified, body)
                "receipt" -> {
                    val group = room.syncDao().group(body.optString("id"))
                    if (group != null && dataAllowed(peer) && group.dataset == repository.sync.localState().dataset &&
                        body.optString("digest") == group.digest) acceptReceipt(verified, group, PathKind.ARQS, started)
                }
                "group" -> {
                    val group = try {
                        decodeGroup(body)
                    } catch (_: org.json.JSONException) {
                        return@withContext true
                    }
                    if (!dataAllowed(peer)) return@withContext true
                    if (group.dataset != repository.sync.localState().dataset || group.kind == "checkpoint") return@withContext true
                    if (mergeReview?.ownsOrigin(peer, group.origin) == false) return@withContext true
                    val appliedBefore = room.syncDao().receipt(group.id) != null
                    val delivery = acceptVerified(verified, group, PathKind.ARQS)
                    // A durable hold can be acknowledged; the applied frontier still tracks whether it was projected.
                    val receipt = try { applyAndReply(delivery) }
                    catch (_: IllegalArgumentException) {
                        clearInboxMessage(peer.toHex(), delivery.message)
                        return@withContext true
                    }
                    advanceCoverage(peer)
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
        val request = withIntent(JSONObject(control("connect", challenge).decodeToString()), peer)
        val wire = e2ee.seal(peer, request.toString().encodeToByteArray()).envelopeBytes()
        val response = requireNotNull(e2ee.open(route.exchange(wire)).verifiedMessage)
        require(response.relationshipId == peer)
        val body = decode(response.payload())
        require(body.optString("type") == "connected" && body.optString("challenge") == challenge)
        acceptIntent(response, body)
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
        if (body.optString("type") == "merge-review-v1") {
            val review = requireNotNull(mergeReview)
            val challenge = body.getString("challenge")
            require(UUID.fromString(challenge).toString() == challenge)
            require(acceptMergeOffer(opened, body))
            val result = attachDeviceName(review.offer(opened.relationshipId, "merge-review-result-v1", challenge))
            e2ee.seal(opened.relationshipId, result.toString().encodeToByteArray()).envelopeBytes()
        } else if (body.optString("type") == "checkpoint-request-v1") {
            requireNotNull(answerCheckpoint(opened, body))
        } else if (body.optString("type") == "relay-route-v1") {
            require(opened.relationshipId == activeRelationshipOrNull())
            val challenge = body.getString("challenge")
            require(UUID.fromString(challenge).toString() == challenge)
            val hint = RelayHint.decode(body.getJSONObject("hint"))
            require(hint.code != null)
            // Consume the authenticated application-level enrollment request before making an external change.
            // An interrupted attempt can use a fresh request and reuse the same active relay link.
            val accepted = e2ee.acceptVerified(opened) { _, _ -> }
            val response = if (accepted.outcome == ReceiveOutcome.ACCEPTED && relay?.enabled() == true) {
                relay.approveTrusted(this@SecurePreview, opened.relationshipId, hint, responding = true)
            } else null
            val result = JSONObject().put("type", "relay-route-result-v1").put("challenge", challenge)
                .put("hint", response?.json() ?: JSONObject.NULL)
            e2ee.seal(opened.relationshipId, result.toString().encodeToByteArray()).envelopeBytes()
        } else if (body.optString("type") == "progress-v1") {
            val peer = opened.relationshipId
            val review = mergeReview
            if (review != null && !canSend(peer) && peer == activeRelationshipOrNull()) {
                val challenge = requireNotNull(controlChallenge(body))
                require(acceptControl(opened) { true })
                val offer = attachDeviceName(review.offer(peer, "merge-review-result-v1", challenge))
                e2ee.seal(peer, offer.toString().encodeToByteArray()).envelopeBytes()
            } else {
                requireAuthorized(peer)
                answerProgress(opened, body)
            }
        } else if (body.optString("type") == "receipt") {
            val group = requireNotNull(room.syncDao().group(body.getString("id")))
            requireAuthorized(opened.relationshipId, group.dataset)
            // The peer took this record out of the exchange that is still open, so it was just sent.
            if (acceptReceipt(opened, group, PathKind.IP, receiving)) { recordsMoved(); inboundProgress.tryEmit(Unit) }
            val result = JSONObject().put("type", "receipt-recorded-v1").put("id", group.id).put("digest", group.digest)
            e2ee.seal(opened.relationshipId, result.toString().encodeToByteArray()).envelopeBytes()
        } else if (body.optString("type") == "connect") {
            val challenge = body.getString("challenge")
            require(UUID.fromString(challenge).toString() == challenge)
            acceptIntent(opened, body)
            val response = withIntent(JSONObject(control("connected", challenge).decodeToString()), opened.relationshipId)
            e2ee.seal(opened.relationshipId, response.toString().encodeToByteArray()).envelopeBytes()
        } else {
            val group = decodeGroup(body)
            require(group.kind != "checkpoint")
            requireAuthorized(opened.relationshipId, group.dataset)
            requirePeerOrigin(opened.relationshipId, group)
            val alreadyApplied = room.syncDao().receipt(group.id)?.outcome == "applied"
            applyAndReply(acceptVerified(opened, group, PathKind.IP)).also {
                advanceCoverage(opened.relationshipId)
                if (!alreadyApplied) {
                    authenticatedSuccess(PathKind.IP)
                    inboundProgress.tryEmit(Unit)
                }
            }
        }
    }

    private suspend fun applyAndReply(delivery: AcceptedDelivery): ByteArray {
        val before = room.syncDao().receipt(delivery.operation.id)
        val outcome = if (before == null) transferringRecords {
            apply(delivery.relationship.toHex(), delivery.message, delivery.operation).also { recordsMoved() }
        } else apply(delivery.relationship.toHex(), delivery.message, delivery.operation)
        val group = delivery.operation
        return e2ee.seal(delivery.relationship, JSONObject().put("type", "receipt").put("id", group.id)
            .put("digest", group.digest).put("outcome", outcome).toString().encodeToByteArray()).envelopeBytes()
    }

    internal suspend fun accept(envelope: ByteArray): AcceptedDelivery = withContext(Dispatchers.IO) {
        requireLab()
        val opened = e2ee.open(envelope).verifiedMessage ?: error("Unverified preview message")
        val group = decodeGroup(decode(opened.payload()))
        require(group.kind != "checkpoint")
        acceptVerified(opened, group)
    }

    private fun acceptVerified(opened: VerifiedMessage, group: SyncGroup, path: PathKind? = null): AcceptedDelivery {
        val message = opened.messageId.toHex()
        val peer = opened.relationshipId.toHex()
        val accepted = e2ee.acceptVerified(opened) { _, _ ->
            require(queueSize("preview_inbox") < 64)
            val payload = opened.payload()
            sql().execSQL("INSERT INTO preview_inbox VALUES (?, ?, ?)", arrayOf(peer, message, payload))
            if (!lab) {
                val body = decode(payload)
                stageCoverage(opened.relationshipId, group.dataset, body)
                if (localTransportIntent != null) IntentSignal.read(body.optJSONObject("transportIntent"), group.dataset)
                    ?.let { savePeerIntent(opened.relationshipId, group.dataset, it) }
            }
        }
        val result = when (accepted.outcome) {
            ReceiveOutcome.ACCEPTED -> ResultCode.SUCCESS
            ReceiveOutcome.DUPLICATE -> ResultCode.DUPLICATE
            ReceiveOutcome.PERMANENT_REJECT -> ResultCode.INVALID
            else -> ResultCode.FAILURE
        }
        observe(ObservationEvent(Observation.SECURE_ACCEPTANCE, result, path))
        accepted.isNew()
        return AcceptedDelivery(opened.relationshipId, message, group, accepted.outcome)
    }

    suspend fun recoverInbox() = withContext(Dispatchers.IO) {
        val pending = sql().query("SELECT peer,message,payload FROM preview_inbox ORDER BY rowid LIMIT 64").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Triple(cursor.getString(0), cursor.getString(1), cursor.getBlob(2)))
            }
        }
        pending.forEach { (peer, message, bytes) ->
            val body = decode(bytes)
            val group = decodeGroup(body)
            val relationship = RelationshipId.fromHex(peer)
            if (lab || relationship == activeRelationshipOrNull() && hasDatasetGrant(relationship, group.dataset)) {
                try { apply(peer, message, group) }
                catch (_: IllegalArgumentException) { clearInboxMessage(peer, message) }
            }
        }
        if (!lab) activeRelationshipOrNull()?.let {
            recoverTransferredCheckpoint(it)
            advanceCoverage(it)
        }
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

    suspend fun discardRelayRoute(peer: RelationshipId, local: UUID, remote: UUID, generation: String) =
        withContext(Dispatchers.IO) {
            val operation = "operation:${peer.toHex()}:$local:$remote:$generation"
            val reply = "receipt:$local:$remote:$generation"
            room.runInTransaction {
                sql().execSQL("DELETE FROM preview_submissions WHERE id LIKE ? OR id LIKE ? OR id LIKE ?",
                    arrayOf("$operation%", "$reply%", "intent-ack:$local:$remote:$generation%"))
                sql().execSQL("DELETE FROM preview_relay_custody WHERE id LIKE ?", arrayOf("$operation%"))
                if (tableExists(sql(), "transport_intent_attempt")) {
                    sql().execSQL("DELETE FROM transport_intent_attempt WHERE peer=? AND token LIKE ?",
                        arrayOf(peer.toHex(), "$local:$remote:$generation%"))
                }
            }
        }

    suspend fun relayRetryDue(key: String, now: Long): Boolean = withContext(Dispatchers.IO) {
        sql().query("SELECT queued_at FROM preview_relay_custody WHERE id=?", arrayOf(key)).use {
            // Keep ambiguous retries on the original packet ID. After confirmed custody,
            // wait before submitting a replacement packet in case an acknowledgement was lost.
            !it.moveToFirst() || now - it.getLong(0) >= 6 * 60 * 60_000L
        }
    }

    suspend fun relayCustodyCount(peer: RelationshipId, route: String = ""): Int = withContext(Dispatchers.IO) {
        val prefix = "operation:${peer.toHex()}:$route"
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

    private suspend fun apply(peer: String, message: String, group: SyncGroup): String {
        val applying = syncClock()
        val applied = repository.sync.receive(group)
        observe.timing(Observation.PREVIEW_APPLY, applying,
            if (applied.outcome == "applied") ResultCode.SUCCESS else ResultCode.PENDING)
        // The journal now holds the operation even when a dependency or a conflict delays projection.
        clearInboxMessage(peer, message)
        return applied.outcome
    }

    private suspend fun clearInboxMessage(peer: String, message: String) = withContext(Dispatchers.IO) {
        sql().execSQL("DELETE FROM preview_inbox WHERE peer=? AND message=?", arrayOf(peer, message))
    }

    private fun storedEnvelope(peer: String, operation: String): ByteArray? =
        sql().query("SELECT wire FROM preview_outbox WHERE peer=? AND operation=?", arrayOf(peer, operation))
            .use { if (it.moveToFirst()) it.getBlob(0) else null }

    override fun close() { if (lab) room.close() }

    companion object {
        suspend fun discardRelayAttempts(app: PumpingApp, local: UUID) = withContext(Dispatchers.IO) {
            val db = app.db.openHelper.writableDatabase
            app.db.runInTransaction {
                if (tableExists(db, "preview_submissions")) {
                    db.execSQL("DELETE FROM preview_submissions WHERE id LIKE ? OR id LIKE ? OR id LIKE ?",
                        arrayOf("operation:%:$local:%", "receipt:$local:%", "intent-ack:$local:%"))
                }
                if (tableExists(db, "preview_relay_custody")) {
                    db.execSQL("DELETE FROM preview_relay_custody WHERE id LIKE ?", arrayOf("operation:%:$local:%"))
                }
                if (tableExists(db, "transport_intent_attempt")) {
                    db.execSQL("DELETE FROM transport_intent_attempt WHERE token LIKE ?", arrayOf("$local:%"))
                }
            }
        }

        private const val PENDING_GROUPS = """FROM sync_groups g WHERE g.dataset=? AND (g.origin=? OR g.origin LIKE (? || '/import/%')) AND g.sequence>0
            AND NOT EXISTS (SELECT 1 FROM preview_confirmed c WHERE c.peer=? AND c.operation=g.id)"""
        private const val PAYLOAD_LIMIT = 128 * 1024
        private val SECURITY_CONFIG = E2eeConfig.builder().maxPayloadBytes(PAYLOAD_LIMIT)
            .maxPendingInvitations(4).maxRelationships(4).maxDeferredEntries(0).build()

        private const val TRACKING_NAMESPACE = "pumping-tracking-sync"
        private val TRACKING_CONTEXT = ApplicationContext.of("dev.killermelon1458.pumping.sync-v1")

        private fun recoveryFence(database: SupportSQLiteDatabase): Boolean {
            database.execSQL("CREATE TABLE IF NOT EXISTS tracking_identity_recovery (id INTEGER PRIMARY KEY NOT NULL)")
            return database.query("SELECT 1 FROM tracking_identity_recovery WHERE id=1").use { it.moveToFirst() }
        }

        suspend fun fenceTrackingIdentity(app: PumpingApp) = withContext(Dispatchers.IO) {
            val repository = app.repository
            repository.db.withTransaction {
                val database = repository.db.openHelper.writableDatabase
                recoveryFence(database)
                database.execSQL("INSERT OR IGNORE INTO tracking_identity_recovery VALUES (1)")
                for (table in listOf("sync_interface_grants", "sync_interface_approvals", "sync_interface_offers",
                    "sync_interface_revision", "sync_interface_status", "sync_interface_coverage",
                    "sync_interface_revocations", "tracking_join_choice", "tracking_peer_manifest",
                    "tracking_checkpoint_transfer", "tracking_checkpoint_parts", "tracking_checkpoint_rejections",
                    "tracking_pending_review", "tracking_peer_name",
                    "tracking_mutual_cut", "preview_inbox", "preview_outbox", "preview_confirmed",
                    "preview_peer_route", "preview_submissions", "preview_relay_custody", "transport_intent",
                    "transport_intent_attempt", "transport_deferred_receipt")) {
                    val present = database.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                        arrayOf(table)).use { it.moveToFirst() }
                    if (present) database.execSQL("DELETE FROM $table")
                }
                if (repository.sync.localState().linked) repository.sync.separateDataset(preserveReviews = true)
            }
        }

        private fun tableExists(database: SupportSQLiteDatabase, table: String): Boolean =
            database.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { it.moveToFirst() }

        /** Whether tracking synchronization storage was ever attached. Reads the schema only; creates nothing. */
        suspend fun trackingStorePresent(app: PumpingApp): Boolean = withContext(Dispatchers.IO) {
            tableExists(app.db.openHelper.writableDatabase, "preview_inbox")
        }

        /** Whether the recovery fence requires an identity reset. Read-only, unlike [recoveryFence]. */
        suspend fun trackingIdentityFenced(app: PumpingApp): Boolean = withContext(Dispatchers.IO) {
            val database = app.db.openHelper.writableDatabase
            tableExists(database, "tracking_identity_recovery") &&
                database.query("SELECT 1 FROM tracking_identity_recovery WHERE id=1").use { it.moveToFirst() }
        }

        suspend fun openTracking(app: PumpingApp, observe: (ObservationEvent) -> Unit): SecurePreview =
            withContext(Dispatchers.IO) {
                check(BuildConfig.TRACKING_SYNC)
                check(!recoveryFence(app.db.openHelper.writableDatabase)) { "Reset synchronization identity before pairing again." }
                attach(app, app.repository, TRACKING_NAMESPACE, TRACKING_CONTEXT, observe, lab = false)
                    .also { it.finishTrackingRevocations() }
            }

        suspend fun resetTrackingIdentity(app: PumpingApp, observe: (ObservationEvent) -> Unit): SecurePreview =
            withContext(Dispatchers.IO) {
                check(BuildConfig.TRACKING_SYNC)
                fenceTrackingIdentity(app)
                attach(app, app.repository, TRACKING_NAMESPACE, TRACKING_CONTEXT, observe, lab = false, reset = true)
                    .also { app.db.openHelper.writableDatabase.execSQL("DELETE FROM tracking_identity_recovery WHERE id=1") }
            }

        internal fun attach(
            context: Context,
            repository: Repository,
            namespace: String,
            applicationContext: ApplicationContext,
            observe: (ObservationEvent) -> Unit,
            lab: Boolean,
            reset: Boolean = false,
        ): SecurePreview {
            val room = repository.db
            val database = room.openHelper.writableDatabase
            if (lab) database.execSQL("PRAGMA synchronous=FULL")
            database.execSQL("CREATE TABLE IF NOT EXISTS preview_inbox (peer TEXT NOT NULL, message TEXT NOT NULL, payload BLOB NOT NULL, PRIMARY KEY(peer,message))")
            database.execSQL("CREATE TABLE IF NOT EXISTS preview_outbox (peer TEXT NOT NULL, operation TEXT NOT NULL, wire BLOB NOT NULL, PRIMARY KEY(peer,operation))")
            if (!lab) {
                TrackingCheckpointTransfer.installTables(database)
                TrackingMergeReview.installTables(database)
                database.execSQL("CREATE TABLE IF NOT EXISTS tracking_device_name (id INTEGER NOT NULL PRIMARY KEY, name TEXT NOT NULL, revision INTEGER NOT NULL)")
                database.execSQL("CREATE TABLE IF NOT EXISTS tracking_peer_name (peer TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, revision INTEGER NOT NULL)")
                database.execSQL("CREATE TABLE IF NOT EXISTS tracking_mutual_cut (peer TEXT NOT NULL, dataset TEXT NOT NULL, cut TEXT NOT NULL, PRIMARY KEY(peer,dataset))")
                TrackingFreshnessLedger.installTables(database)
            }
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
            val protector = AndroidKeystoreKeyProtector.create(context, namespace = namespace)
            val clock = AndroidE2eeClock.create(context)
            val engine = when {
                reset -> AndroidE2ee.reset(store, protector, applicationContext, {}, SECURITY_CONFIG, clock)
                E2ee.probe(store) == E2ee.IdentityStatus.ABSENT ->
                    AndroidE2ee.initialize(store, protector, applicationContext, SECURITY_CONFIG, clock)
                else -> AndroidE2ee.load(store, protector, SECURITY_CONFIG, clock)
            }
            return SecurePreview(room, engine, observe, repository, lab)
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

/** What a relay mailbox does with one delivery. A queue acknowledgment is never an application receipt. */
internal enum class RelayDisposition {
    /** Durably handled, already held, deferred by pairing or deliberately ignored: acknowledge as received. */
    CONSUMED,
    /** Permanently refused (GIR-01): remove it from the queue. Nothing was applied, receipted or made fresh. */
    REJECTED,
    /** Recoverable, such as storage or identity unavailability: keep custody for a later poll. */
    RETRY,
}

/**
 * The E2EE layer permanently refused an authenticated delivery, for example a reused message ID with different
 * content. An [IllegalArgumentException] so existing deterministic-input handling on the IP path is unchanged.
 */
internal class PermanentlyRejectedMessage(reason: String?) : IllegalArgumentException("Permanently rejected: $reason")

/** Acceptance did not complete and may succeed later. The delivery must stay eligible for retry. */
internal class RetryableAcceptance(outcome: String, cause: Throwable?) : IllegalStateException("Retryable: $outcome", cause)

internal data class PairingResult(val relationship: RelationshipId, val response: String?)

internal data class AcceptedDelivery(
    val relationship: RelationshipId,
    val message: String,
    val operation: SyncGroup,
    val outcome: ReceiveOutcome,
)
