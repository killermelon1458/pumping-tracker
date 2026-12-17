package app.pumping.sync.preview

import android.content.Context
import android.util.AtomicFile
import app.pumping.BuildConfig
import app.pumping.observability.ObservationEvent
import app.pumping.observability.Observation
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.transport.ArqsCarrier
import app.pumping.sync.transport.arqsMetricResult
import app.pumping.sync.transport.arqsRouteMissing
import app.pumping.sync.transport.arqsRegistrationDenied
import app.pumping.sync.syncHash
import java.io.File
import java.io.FileNotFoundException
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import us.voidpoint.arqs.ARQSClient
import us.voidpoint.arqs.ARQSHTTPError
import us.voidpoint.arqs.AckStatus
import us.voidpoint.arqs.Delivery
import us.voidpoint.arqs.Link
import us.voidpoint.arqs.NodeIdentity
import us.voidpoint.arqs.TransportPolicy
import us.voidpoint.arqs.e2ee.RelationshipId
import us.voidpoint.arqs.e2ee.android.AndroidKeystoreKeyProtector
import us.voidpoint.arqs.e2ee.store.KeyProtector

internal fun previewRelay(context: Context, observe: (ObservationEvent) -> Unit, slot: String): PreviewRelayPort? =
    OperationalPreviewRelay(context.applicationContext, observe, slot)

internal class OperationalPreviewRelay(
    context: Context,
    private val observe: (ObservationEvent) -> Unit,
    private val slot: String,
    testProtector: KeyProtector? = null,
    private val afterCustody: () -> Unit = {},
) : PreviewRelayPort {
    init { require(slot.matches(Regex("[a-z0-9]{1,20}"))) }
    private val preferences = context.getSharedPreferences("synthetic-arqs-route-$slot", Context.MODE_PRIVATE)
    private val authorization = app.pumping.legal.RemoteAuthorizationStore(context)
    private val vault = AtomicFile(File(context.noBackupFilesDir, "synthetic-arqs-identity-$slot.bin"))
    private val protector by lazy { testProtector ?: AndroidKeystoreKeyProtector.create(context, namespace = "pmp-arqs-$slot") }
    private val binding = "pumping.synthetic.arqs.v1".encodeToByteArray()
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val routeChanges = changes.asSharedFlow()
    private val enrollment = Mutex()
    private val cycleLock = Mutex()
    private val mutedSliceInFlight = java.util.concurrent.atomic.AtomicBoolean()
    private val repair = RelayRepairStore(preferences)
    private var nextProofSend = 0L
    private var nextCleanup = 0L

    private fun peerKey(peer: RelationshipId) = "peer:${peer.toHex()}"
    private fun repairKey(peer: RelationshipId) = "repair:${peer.toHex()}"
    private fun generationKey(peer: RelationshipId) = "generation:${peer.toHex()}"
    private fun generation(peer: RelationshipId) =
        preferences.getString(generationKey(peer), null)?.let { "$it:" }.orEmpty()
    private fun pinned(peer: RelationshipId) = preferences.getString(peerKey(peer), null)?.let(UUID::fromString)

    override fun registration(): RelayRegistration = when (deletion.status) {
        RelayDeletion.PENDING -> RelayRegistration.DELETION_PENDING
        RelayDeletion.CONFIRMED -> RelayRegistration.DELETION_CONFIRMED
        RelayDeletion.DELETED -> RelayRegistration.DELETED
        RelayDeletion.NONE -> when {
            preferences.getBoolean("registrationDenied", false) -> RelayRegistration.DENIED
            hasRegistration() -> if (enabled()) RelayRegistration.ACTIVE else RelayRegistration.RETAINED
            preferences.contains("registrationInProgress") -> RelayRegistration.ENROLLING
            preferences.contains("configuredOrigin") || preferences.getBoolean("enabled", false) ||
                preferences.all.keys.any { it.startsWith("peer:") } ->
                RelayRegistration.UNREADABLE
            else -> RelayRegistration.NEVER
        }
    }

    override fun repairStatus(peer: RelationshipId?): RelayRepairStatus = when {
        repair.cleanup != null -> RelayRepairStatus.CLEANUP_PENDING
        repair.attempt != null -> RelayRepairStatus.WAITING
        repair.expired -> RelayRepairStatus.EXPIRED
        peer != null && preferences.getBoolean(repairKey(peer), false) -> RelayRepairStatus.ROUTE_UNAVAILABLE
        peer != null && hasRoute(peer) -> RelayRepairStatus.RECONNECTED
        else -> RelayRepairStatus.IDLE
    }
    override fun hasRoute(peer: RelationshipId): Boolean =
        deletion.status == RelayDeletion.NONE && preferences.contains(peerKey(peer)) && !preferences.getBoolean(repairKey(peer), false)
    private fun metric(operation: Observation, result: ResultCode) =
        observe(ObservationEvent(operation, result, PathKind.ARQS))

    private val deletion = RelayDeletionState(preferences)

    override fun deletion() = deletion.status
    override fun hasRegistration() = vault.baseFile.exists() ||
        File(vault.baseFile.path + ".bak").exists()
    override fun enabled(): Boolean =
        deletion.status == RelayDeletion.NONE && !preferences.getBoolean("registrationDenied", false) &&
            preferences.getBoolean("enabled", false) &&
            preferences.getString("configuredOrigin", null)?.let(::ordinaryAuthorized) == true

    override suspend fun beginDeletion(origin: String) = withContext(Dispatchers.IO) {
        val (server, identity) = requireNotNull(load())
        require(server == relayOrigin(origin))
        deletion.begin(server, identity.nodeId, identity.defaultEndpointId)
    }

    override suspend fun confirmDeletion(origin: String): Boolean = withContext(Dispatchers.IO) {
        val (server, identity) = requireNotNull(load())
        require(server == relayOrigin(origin))
        deletion.confirm(server, identity.nodeId, identity.defaultEndpointId) {
            transportClient(server, identity.apiKey).use { it.deleteIdentity() }
        }
    }

    override suspend fun finishDeletion(discardAttempts: suspend (UUID) -> Unit) = withContext(Dispatchers.IO) {
        deletion.finish {
            discardAttempts(it)
            vault.delete()
            check(!hasRegistration()) { "Could not remove the deleted registration" }
        }
    }

    override suspend fun allowRegistrationAfterDeletion() = withContext(Dispatchers.IO) {
        deletion.allowRegistration()
    }

    override suspend fun custodyCount(replica: SecurePreview, peer: RelationshipId): Int =
        withContext(Dispatchers.IO) {
            if (!enabled() || !hasRoute(peer)) return@withContext 0
            val remote = preferences.getString(peerKey(peer), null) ?: return@withContext 0
            val local = load()?.second?.defaultEndpointId ?: return@withContext 0
            replica.relayCustodyCount(peer, "$local:$remote:${generation(peer)}")
        }

    override suspend fun configuredOrigin(): String? = withContext(Dispatchers.IO) {
        preferences.getString("configuredOrigin", null) ?: preferences.getString("catalogOrigin", null)
            ?: preferences.getString("deletionOrigin", null) ?: load()?.first
    }

    override suspend fun enable(server: String, retryUnconfirmed: Boolean) = withContext(Dispatchers.IO) {
        check(deletion.status == RelayDeletion.NONE && registration() != RelayRegistration.UNREADABLE &&
            registration() != RelayRegistration.DENIED)
        val origin = relayOrigin(server)
        check(ordinaryAuthorized(origin)) { "Remote service authorization is required." }
        val existing = load()
        if (existing == null) {
            val keyProtector = protector
            if (preferences.getString("registrationInProgress", null) == origin && !retryUnconfirmed) {
                throw UnconfirmedRelayRegistration()
            }
            check(preferences.edit().putString("configuredOrigin", origin)
                .putString("registrationInProgress", origin).commit())
            val identity = try {
                client(origin, null).use { it.register(if (slot.startsWith("track")) "Pumping Tracker" else "Pumping Tracker synthetic test $slot") }
            } catch (failure: ARQSHTTPError) {
                if (failure.statusCode in 400..499 && failure.statusCode !in setOf(408, 409)) {
                    check(preferences.edit().remove("registrationInProgress").remove("configuredOrigin").commit())
                    throw failure
                }
                throw UnconfirmedRelayRegistration()
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                throw UnconfirmedRelayRegistration()
            }
            try {
                val bytes = JSONObject().put("server", origin).put("identity", identity.toJson()).toString().encodeToByteArray()
                val wrapped = try { keyProtector.wrap(bytes, binding) } finally { bytes.fill(0) }
                val target = vault.startWrite()
                try {
                    target.write(wrapped)
                    vault.finishWrite(target)
                } catch (failure: Exception) {
                    vault.failWrite(target)
                    throw failure
                }
            } catch (failure: Exception) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    if (runCatching { transportClient(origin, identity.apiKey).use { it.deleteIdentity() } }.isSuccess) {
                        preferences.edit().remove("registrationInProgress").remove("configuredOrigin").commit()
                    }
                }
                throw failure
            }
        } else {
            require(existing.first == origin)
            if (!enabled()) {
                try {
                    check(client(origin, existing.second.apiKey).use { arqs ->
                        arqs.listEndpoints().any { it.endpointId == existing.second.defaultEndpointId && it.status == "active" }
                    })
                } catch (failure: Exception) {
                    noticeRegistrationDenial(failure)
                    throw failure
                }
            }
        }
        check(preferences.edit().putBoolean("enabled", true).putString("configuredOrigin", origin).putString("catalogOrigin", origin)
            .remove("registrationInProgress").commit())
    }

    override suspend fun disable() = withContext(Dispatchers.IO) {
        check(preferences.edit().putBoolean("enabled", false).commit())
    }

    override suspend fun invite(): RelayHint? = withContext(Dispatchers.IO) {
        if (!enabled() || repair.attempt != null) return@withContext null
        val (server, identity) = requireNotNull(load())
        client(server, identity.apiKey).use {
            val code = it.requestLinkCode(identity.defaultEndpointId)
            RelayHint(server, identity.defaultEndpointId, code.code)
        }
    }

    override suspend fun approve(peer: RelationshipId, hint: RelayHint?, responding: Boolean): RelayHint? =
        approveRoute(null, peer, hint, responding)

    override suspend fun approveTrusted(
        replica: SecurePreview, peer: RelationshipId, hint: RelayHint?, responding: Boolean,
    ): RelayHint? = approveRoute(replica.takeIf { it.isAuthorized(peer) }, peer, hint, responding)

    private suspend fun approveRoute(
        replica: SecurePreview?, peer: RelationshipId, hint: RelayHint?, responding: Boolean,
    ): RelayHint? = withContext(Dispatchers.IO) {
        enrollment.withLock {
            if (!enabled() || hint == null || repair.attempt != null) return@withLock null
            val (server, identity) = requireNotNull(load())
            val local = identity.defaultEndpointId
            val previous = pinned(peer)
            if (server != hint.server || local == hint.endpoint ||
                previous != null && previous != hint.endpoint && replica == null) return@withLock null
            try {
                val link = client(server, identity.apiKey).use { arqs ->
                    suspend fun current() = arqs.listLinks().singleOrNull { it.binding(local, hint.endpoint) }
                        ?.takeUnless { it.linkId == repair.cleanup }
                    current() ?: if (!responding || hint.code == null) null else try {
                        val created = arqs.redeemLinkCode(hint.code, local)
                        if (created.binding(local, hint.endpoint)) created else {
                            queueFailedLink(created.linkId)
                            null
                        }
                    } catch (failure: ARQSHTTPError) {
                        // Another authenticated direct enrollment may have completed the same link.
                        if (failure.statusCode != 409) throw failure
                        current()
                    }
                } ?: return@withLock null
                if (!enabled() || preferences.getString("failed:${peer.toHex()}", null) == link.linkId.toString()) {
                    return@withLock null
                }
                if (!hasRoute(peer) || previous != hint.endpoint ||
                    generation(peer) != "${link.linkId}:") {
                    saveRoute(replica, peer, local, hint.endpoint, link.linkId, provisional = false)
                }
                metric(Observation.RELAY_PEER_ROUTE, ResultCode.SUCCESS)
                if (responding) RelayHint(server, local, null) else null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                noticeRegistrationDenial(failure)
                metric(Observation.RELAY_PEER_ROUTE, failure.arqsMetricResult())
                throw failure
            }
        }
    }

    private suspend fun saveRoute(
        replica: SecurePreview?, peer: RelationshipId, local: UUID, remote: UUID, link: UUID, provisional: Boolean,
    ) {
        val previous = pinned(peer)
        val oldGeneration = generation(peer)
        // Discard only the retired relay attempt keys. Application receipts and the durable journal stay shared.
        if (previous != null && (previous != remote || oldGeneration != "$link:")) {
            replica?.discardRelayRoute(peer, local, previous, oldGeneration)
        }
        val edit = preferences.edit().putString(peerKey(peer), remote.toString())
            .putString(generationKey(peer), link.toString()).remove(repairKey(peer)).remove("failed:${peer.toHex()}")
        if (provisional) repair.promote(edit) else check(edit.commit())
        changes.tryEmit(Unit)
    }

    override suspend fun issueRepair(replica: SecurePreview, peer: RelationshipId): RelayRepairCode =
        withContext(Dispatchers.IO) {
            enrollment.withLock {
                check(enabled() && replica.isAuthorized(peer) && replica.activeRelationshipOrNull() == peer)
                check(repair.attempt == null && repair.cleanup == null)
                val (server, identity) = requireNotNull(load())
                val code = try { client(server, identity.apiKey).use { it.requestLinkCode(identity.defaultEndpointId) } }
                    catch (failure: Exception) { noticeRegistrationDenial(failure); throw failure }
                val value = RelayRepairCode.manual(code.code)
                require(code.sourceEndpointId == identity.defaultEndpointId)
                val life = (code.expiresAt.toEpochMilli() - code.createdAt.toEpochMilli()).coerceIn(1L, REPAIR_LIFETIME)
                repair.save(RelayRepairSession(peer.toHex(), System.currentTimeMillis() + life, syncHash(value),
                    code.createdAt.toEpochMilli(), code.expiresAt.toEpochMilli()))
                nextProofSend = 0
                changes.tryEmit(Unit)
                RelayRepairCode(server, value)
            }
        }

    override suspend fun redeemRepair(replica: SecurePreview, peer: RelationshipId, code: String): Unit =
        withContext(Dispatchers.IO) {
            enrollment.withLock {
                check(enabled() && replica.isAuthorized(peer) && replica.activeRelationshipOrNull() == peer)
                check(repair.attempt == null && repair.cleanup == null)
                val (server, identity) = requireNotNull(load())
                val normalized = RelayRepairCode.manual(code)
                val local = identity.defaultEndpointId
                val link = try { client(server, identity.apiKey).use { it.redeemLinkCode(normalized, local) } }
                    catch (failure: Exception) { noticeRegistrationDenial(failure); throw failure }
                withContext(NonCancellable) {
                    if (link.endpointBId != local || !link.binding(local, link.endpointAId)) {
                        queueFailedLink(link.linkId)
                        error("Relay returned an incompatible link")
                    }
                    val binding = RelayProofBinding(server, link.linkId, link.endpointAId, local,
                        UUID.randomUUID(), syncHash(normalized))
                    repair.save(RelayRepairSession(peer.toHex(), System.currentTimeMillis() + REPAIR_LIFETIME,
                        binding.codeDigest, outgoing = RelayRepairProof(RelayProofStep.HELLO, binding, null)))
                    nextProofSend = 0
                    changes.tryEmit(Unit)
                }
            }
        }

    override suspend fun cancelRepair(): Unit = withContext(Dispatchers.IO) {
        enrollment.withLock {
            if (repair.attempt != null) repair.cancel(expired = false)
            changes.tryEmit(Unit)
        }
    }

    private fun queueFailedLink(link: UUID) {
        check(repair.cleanup == null || repair.cleanup == link)
        check(preferences.edit().putString("repair-cleanup", link.toString()).commit())
        changes.tryEmit(Unit)
    }

    private suspend fun sendRepairProof(
        replica: SecurePreview, peer: RelationshipId, carrier: ArqsCarrier, attempt: RelayRepairSession,
    ) {
        val proof = attempt.outgoing ?: return
        if (attempt.promote || attempt.sent || syncClock() < nextProofSend) return
        var durable = attempt
        if (durable.sealed == null) {
            val wire = replica.sealRelayRepair(peer, proof)
            durable = attempt.copy(sealed = Base64.getEncoder().encodeToString(wire))
            repair.save(durable)
        }
        nextProofSend = syncClock() + 5_000
        val packet = UUID.nameUUIDFromBytes("pumping-relay-repair:${proof.binding.attempt}:${proof.step}".encodeToByteArray())
        val queued = carrier.sendRepair(proof.fromEndpoint(), proof.toEndpoint(), packet,
            Base64.getDecoder().decode(requireNotNull(durable.sealed)))
        require(queued.packetId == packet && queued.result in setOf("accepted", "duplicate"))
        repair.save(durable.copy(sent = true, promote = proof.step == RelayProofStep.FINISH))
    }

    private suspend fun receiveRepairProof(
        replica: SecurePreview, peer: RelationshipId, carrier: ArqsCarrier, delivery: Delivery,
        server: String, identity: NodeIdentity,
    ): Boolean {
        val attempt = repair.attempt
        if (!carrier.isRepair(delivery)) {
            // A finish proof and the issuer's first record can be in the same oldest-first batch.
            // Leave that record in custody until the promoted route is used by the next pass.
            return attempt?.takeIf { it.promote }?.outgoing?.binding?.let {
                delivery.packet.fromEndpointId == it.issuer && delivery.destinationEndpointId == it.redeemer
            } == true
        }
        val proof = if (attempt == null || attempt.peer != peer.toHex() || attempt.promote) null else {
            val envelope = runCatching { carrier.envelope(delivery, repair = true) }.getOrNull()
            val local = identity.defaultEndpointId
            envelope?.let {
                replica.readRelayRepair(peer, it) { proof ->
                    proof.binding.origin == server && attempt.expects(proof) &&
                        proof.toEndpoint() == local && delivery.destinationEndpointId == local &&
                        proof.fromEndpoint() == delivery.packet.fromEndpointId &&
                        (proof.step != RelayProofStep.HELLO || client(server, identity.apiKey).use { arqs ->
                            arqs.listLinks().count { link -> attempt.matchesIssuedLink(proof.binding, link) } == 1
                        })
                }
            }
        }
        if (proof != null) {
            repair.save(requireNotNull(attempt).advance(proof))
            nextProofSend = 0
            changes.tryEmit(Unit)
        }
        carrier.acknowledge(delivery.deliveryId, if (proof == null) AckStatus.REJECTED else AckStatus.RECEIVED)
        return true
    }

    private suspend fun finishRepairIfReady(replica: SecurePreview, peer: RelationshipId, local: UUID) {
        val attempt = repair.attempt ?: return
        if (!attempt.promote || attempt.peer != peer.toHex() || !enabled() ||
            peer != replica.activeRelationshipOrNull() || !replica.isAuthorized(peer)) return
        val binding = requireNotNull(attempt.outgoing).binding
        val remote = if (binding.issuer == local) binding.redeemer else binding.issuer
        saveRoute(replica, peer, local, remote, binding.link, provisional = true)
    }

    override fun mutedRouteGeneration(peer: RelationshipId): String? =
        generation(peer).takeIf { enabled() && hasRoute(peer) }

    override suspend fun mutedInboxSlice(replica: SecurePreview, peer: RelationshipId, generation: String): RelayInboxSlice {
        if (!mutedSliceInFlight.compareAndSet(false, true)) return RelayInboxSlice.RETRY
        return try { runCycle(replica, false, true, false, muted = peer to generation).inbox }
        finally { mutedSliceInFlight.set(false) }
    }

    override suspend fun cycle(replica: SecurePreview, submitPending: Boolean, pollInbox: Boolean, checkProgress: Boolean): Boolean =
        if (mutedSliceInFlight.get()) true else runCycle(replica, submitPending, pollInbox, checkProgress).routeAvailable

    private data class CycleResult(val routeAvailable: Boolean, val inbox: RelayInboxSlice = RelayInboxSlice.STOPPED)

    private suspend fun runCycle(
        replica: SecurePreview, submitPending: Boolean, pollInbox: Boolean, checkProgress: Boolean,
        muted: Pair<RelationshipId, String>? = null,
    ): CycleResult = withContext(Dispatchers.IO) {
            cycleLock.withLock {
                if (!enabled()) return@withLock CycleResult(false)
                val peer = replica.activeRelationshipOrNull() ?: return@withLock CycleResult(false)
                val currentGeneration = generation(peer)
                val remote = pinned(peer).takeIf { hasRoute(peer) }
                if (muted != null && (remote == null || muted != (peer to currentGeneration) ||
                            replica.peerAllows(peer, SyncTransport.RELAY))) return@withLock CycleResult(remote != null)
                val (server, identity) = requireNotNull(load())
                val local = identity.defaultEndpointId
                var inbox = RelayInboxSlice.STOPPED
                try {
                    carrier(server, identity.apiKey).use { carrier ->
                        if (muted == null) enrollment.withLock {
                            // A proven session interrupted just before local promotion is recoverable
                            // even if the code expired while this process was stopped.
                            finishRepairIfReady(replica, peer, local)
                            val attempt = repair.attempt
                            if (attempt != null && (attempt.peer != peer.toHex() ||
                                    attempt.expires - System.currentTimeMillis() !in 1..REPAIR_LIFETIME ||
                                    !replica.isAuthorized(peer))) {
                                repair.cancel(expired = true)
                                changes.tryEmit(Unit)
                            }
                            repair.attempt?.let { active ->
                                try { sendRepairProof(replica, peer, carrier, active) }
                                catch (failure: Exception) {
                                    if (!failure.arqsRouteMissing()) throw failure
                                    repair.cancel(expired = true)
                                    changes.tryEmit(Unit)
                                }
                            }
                            finishRepairIfReady(replica, peer, local)
                        }
                        if (remote == null && repair.attempt == null) return@use
                        val session = SecureRelay(replica, carrier, local, remote, peer, observe, afterCustody,
                            generation = currentGeneration,
                            routeCurrent = { enabled() && hasRoute(peer) && pinned(peer) == remote &&
                                generation(peer) == currentGeneration },
                            handleRepair = { delivery ->
                                enrollment.withLock { receiveRepairProof(replica, peer, carrier, delivery, server, identity) }
                            })
                        inbox = session.cycle(submitPending, pollInbox, checkProgress,
                            mutedDrain = muted != null, explicitRepair = muted == null && repair.attempt != null)
                        enrollment.withLock { finishRepairIfReady(replica, peer, local) }
                    }
                } catch (failure: Exception) {
                    noticeRegistrationDenial(failure)
                    if (!failure.arqsRouteMissing() || remote == null) throw failure
                    markRouteUnavailable(peer, remote, currentGeneration)
                }
                CycleResult(hasRoute(peer), inbox)
            }
        }

    private suspend fun markRouteUnavailable(peer: RelationshipId, remote: UUID, previousGeneration: String) {
        enrollment.withLock {
            if (pinned(peer) == remote && generation(peer) == previousGeneration && hasRoute(peer)) {
                val edit = preferences.edit().putBoolean(repairKey(peer), true)
                preferences.getString(generationKey(peer), null)?.let { edit.putString("failed:${peer.toHex()}", it) }
                check(edit.commit())
                changes.tryEmit(Unit)
            }
        }
    }

    private fun noticeRegistrationDenial(failure: Exception) {
        if (failure.arqsRegistrationDenied()) {
            check(preferences.edit().putBoolean("registrationDenied", true).commit())
            changes.tryEmit(Unit)
        }
    }

    override suspend fun confirmRelay(): Boolean = withContext(Dispatchers.IO) {
        if (!enabled()) return@withContext false
        val (server, identity) = load() ?: return@withContext false
        client(server, identity.apiKey).use { it.listEndpoints() }
        true
    }

    override suspend fun checkServer(server: String): Boolean = withContext(Dispatchers.IO) {
        client(relayOrigin(server), null).use { it.health().status.equals("ok", ignoreCase = true) }
    }

    override suspend fun sendConnectionTest(
        replica: SecurePreview, peer: RelationshipId, challenge: UUID,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!enabled() || !hasRoute(peer)) return@withContext false
        val remote = preferences.getString(peerKey(peer), null)?.let(UUID::fromString) ?: return@withContext false
        val (server, identity) = load() ?: return@withContext false
        carrier(server, identity.apiKey).use {
            try {
                val queued = it.send(identity.defaultEndpointId, remote, challenge, replica.relayTestRequest(peer, challenge))
                require(queued.packetId == challenge && queued.result in setOf("accepted", "duplicate"))
            } catch (failure: Exception) {
                noticeRegistrationDenial(failure)
                if (!failure.arqsRouteMissing()) throw failure
                markRouteUnavailable(peer, remote, generation(peer))
                return@withContext false
            }
        }
        true
    }

    override suspend fun queueRouteRevocation(peer: RelationshipId?) = withContext(Dispatchers.IO) {
        enrollment.withLock {
            val entries = preferences.all.filterKeys { key ->
                if (peer == null) key.startsWith("peer:") else key == peerKey(peer)
            }
            if (repair.attempt != null) repair.cancel(expired = false)
            val edit = preferences.edit()
            entries.forEach { (key, value) ->
                val id = key.substringAfter(':')
                val generation = preferences.getString("generation:$id", null)
                if (generation != null) edit.putBoolean("revoke-link:$generation", true)
                else (value as? String)?.let { edit.putBoolean("revoke:$it", true) }
                edit.remove(key).remove("repair:$id").remove("generation:$id").remove("failed:$id")
            }
            check(edit.commit())
        }
    }

    override suspend fun retryRouteCleanup(peer: RelationshipId?, force: Boolean) = withContext(Dispatchers.IO) {
        enrollment.withLock {
            if (!enabled()) return@withLock
            val now = syncClock()
            if (!force && now < nextCleanup) return@withLock
            val pins = preferences.all.filterKeys { it.startsWith("peer:") }.values.toSet()
            val generations = preferences.all.filterKeys { it.startsWith("generation:") }.values.toSet()
            val queued = preferences.all.keys.filter { it.startsWith("revoke:") || it.startsWith("revoke-link:") }
            val failedRepair = repair.cleanup
            if (queued.isEmpty() && failedRepair == null) return@withLock
            nextCleanup = now + 60_000L
            val (server, identity) = load() ?: return@withLock
            val local = identity.defaultEndpointId
            client(server, identity.apiKey).use { arqs ->
                arqs.listLinks().forEach { link ->
                    if (!link.status.equals("active", true)) return@forEach
                    val other = when (local) {
                        link.endpointAId -> link.endpointBId
                        link.endpointBId -> link.endpointAId
                        else -> return@forEach
                    }.toString()
                    if (link.linkId.toString() !in generations &&
                        (link.linkId == failedRepair || "revoke-link:${link.linkId}" in queued ||
                            other !in pins && "revoke:$other" in queued)) {
                        arqs.revokeLink(link.linkId)
                    }
                }
            }
            val edit = preferences.edit()
            queued.forEach(edit::remove)
            check(edit.commit())
            if (failedRepair != null) repair.clearCleanup()
            changes.tryEmit(Unit)
        }
    }

    override suspend fun removeTestIdentity() = withContext(Dispatchers.IO) {
        require(slot.startsWith("arqs") || BuildConfig.DEBUG && slot.startsWith("track"))
        val (server, identity) = load() ?: return@withContext
        transportClient(server, identity.apiKey).use {
            val receipt = it.deleteIdentity(clearClientIdentity = false)
            check(receipt.deleted && receipt.nodeId == identity.nodeId) { "Test identity deletion was not confirmed" }
            val denial = try { it.listEndpoints(); null }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { failure }
            check(denial?.arqsRegistrationDenied() == true) { "Could not verify test identity credential denial" }
        }
        vault.delete()
        check(preferences.edit().clear().commit())
    }

    private fun Link.binding(local: UUID, remote: UUID): Boolean =
        setOf(endpointAId, endpointBId) == setOf(local, remote) &&
            status.equals("active", true) && mode.equals("bidirectional", true)

    private fun load(): Pair<String, NodeIdentity>? {
        val wrapped = try { vault.readFully() } catch (_: FileNotFoundException) { return null }
        val clear = protector.unwrap(wrapped, binding)
        return try {
            val obj = JSONObject(clear.decodeToString())
            relayOrigin(obj.getString("server")) to NodeIdentity.fromJson(obj.getString("identity"))
        } finally {
            clear.fill(0)
        }
    }

    private companion object {
        const val REPAIR_LIFETIME = 10 * 60_000L
    }

    private fun ordinaryAuthorized(server: String) = !slot.startsWith("track") || authorization.allows(server)

    private fun client(server: String, key: String?): ARQSClient {
        check(ordinaryAuthorized(server)) { "Remote service authorization is required." }
        return transportClient(server, key)
    }

    private fun carrier(server: String, key: String): ArqsCarrier {
        check(ordinaryAuthorized(server)) { "Remote service authorization is required." }
        return ArqsCarrier(server, key, observe = observe)
    }

    private fun transportClient(server: String, key: String?) =
        ARQSClient(server, key, timeout = 10.0, transportPolicy = TransportPolicy.REQUIRE_HTTPS,
            allowLocalHttpAuth = false).apply {
            maxResponseBytes = 128L * 1024
            maxWireResponseBytes = 128L * 1024
        }
}
