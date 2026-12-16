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
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import us.voidpoint.arqs.ARQSClient
import us.voidpoint.arqs.ARQSHTTPError
import us.voidpoint.arqs.Link
import us.voidpoint.arqs.NodeIdentity
import us.voidpoint.arqs.TransportPolicy
import us.voidpoint.arqs.e2ee.RelationshipId
import us.voidpoint.arqs.e2ee.android.AndroidKeystoreKeyProtector

internal fun previewRelay(context: Context, observe: (ObservationEvent) -> Unit, slot: String): PreviewRelayPort? =
    OperationalPreviewRelay(context.applicationContext, observe, slot)

internal class OperationalPreviewRelay(
    context: Context,
    private val observe: (ObservationEvent) -> Unit,
    private val slot: String,
    private val afterCustody: () -> Unit = {},
) : PreviewRelayPort {
    init { require(slot.matches(Regex("[a-z0-9]{1,20}"))) }
    private val preferences = context.getSharedPreferences("synthetic-arqs-route-$slot", Context.MODE_PRIVATE)
    private val vault = AtomicFile(File(context.noBackupFilesDir, "synthetic-arqs-identity-$slot.bin"))
    private val protector by lazy { AndroidKeystoreKeyProtector.create(context, namespace = "pmp-arqs-$slot") }
    private val binding = "pumping.synthetic.arqs.v1".encodeToByteArray()
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val routeChanges = changes.asSharedFlow()
    private val enrollment = Mutex()
    private var nextCleanup = 0L

    private fun peerKey(peer: RelationshipId) = "peer:${peer.toHex()}"
    private fun repairKey(peer: RelationshipId) = "repair:${peer.toHex()}"
    override fun hasRoute(peer: RelationshipId): Boolean =
        deletion.status == RelayDeletion.NONE && preferences.contains(peerKey(peer)) && !preferences.getBoolean(repairKey(peer), false)
    private fun metric(operation: Observation, result: ResultCode) =
        observe(ObservationEvent(operation, result, PathKind.ARQS))

    private val deletion = RelayDeletionState(preferences)

    override fun deletion() = deletion.status
    override fun hasRegistration() = vault.baseFile.exists() ||
        File(vault.baseFile.path + ".bak").exists()
    override fun enabled(): Boolean =
        deletion.status == RelayDeletion.NONE && preferences.getBoolean("enabled", false)

    override suspend fun beginDeletion(origin: String) = withContext(Dispatchers.IO) {
        val (server, identity) = requireNotNull(load())
        require(server == relayOrigin(origin))
        deletion.begin(server, identity.nodeId, identity.defaultEndpointId)
    }

    override suspend fun confirmDeletion(origin: String): Boolean = withContext(Dispatchers.IO) {
        val (server, identity) = requireNotNull(load())
        require(server == relayOrigin(origin))
        deletion.confirm(server, identity.nodeId, identity.defaultEndpointId) {
            client(server, identity.apiKey).use { it.deleteIdentity() }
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
            replica.relayCustodyCount(peer, "$local:$remote:")
        }

    override suspend fun configuredOrigin(): String? = withContext(Dispatchers.IO) {
        preferences.getString("configuredOrigin", null) ?: load()?.first
    }

    override suspend fun enable(server: String, retryUnconfirmed: Boolean) = withContext(Dispatchers.IO) {
        check(deletion.status == RelayDeletion.NONE)
        val origin = relayOrigin(server)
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
                    check(preferences.edit().remove("registrationInProgress").commit())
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
                    if (runCatching { client(origin, identity.apiKey).use { it.deleteIdentity() } }.isSuccess) {
                        preferences.edit().remove("registrationInProgress").commit()
                    }
                }
                throw failure
            }
        } else require(existing.first == origin) { "This preview already has an identity on a different relay" }
        check(preferences.edit().putBoolean("enabled", true).putString("configuredOrigin", origin)
            .remove("registrationInProgress").commit())
    }

    override suspend fun disable() = withContext(Dispatchers.IO) {
        check(preferences.edit().putBoolean("enabled", false).commit())
    }

    override suspend fun invite(): RelayHint? = withContext(Dispatchers.IO) {
        if (!enabled()) return@withContext null
        val (server, identity) = requireNotNull(load())
        client(server, identity.apiKey).use {
            val code = it.requestLinkCode(identity.defaultEndpointId)
            RelayHint(server, identity.defaultEndpointId, code.code)
        }
    }

    override suspend fun approve(peer: RelationshipId, hint: RelayHint?, responding: Boolean): RelayHint? =
        withContext(Dispatchers.IO) {
            enrollment.withLock {
                if (!enabled() || hint == null) return@withLock null
                val (server, identity) = requireNotNull(load())
                val pinned = preferences.getString(peerKey(peer), null)
                if (server != hint.server || identity.defaultEndpointId == hint.endpoint ||
                    pinned != null && pinned != hint.endpoint.toString()) {
                    metric(Observation.RELAY_PEER_ROUTE, ResultCode.INVALID)
                    return@withLock null
                }
                val local = identity.defaultEndpointId
                try {
                    client(server, identity.apiKey).use { arqs ->
                        fun linked(links: List<Link>) = links.any { it.binding(local, hint.endpoint) }
                        if (!linked(arqs.listLinks())) {
                            if (!responding || hint.code == null) {
                                metric(Observation.RELAY_PEER_ROUTE, ResultCode.UNAVAILABLE)
                                return@withLock null
                            }
                            val active = try {
                                val created = arqs.redeemLinkCode(hint.code, local)
                                val matches = created.binding(local, hint.endpoint)
                                if (!matches) arqs.revokeLink(created.linkId)
                                matches
                            } catch (failure: ARQSHTTPError) {
                                // A simultaneous enrollment may have installed the same bidirectional link.
                                if (failure.statusCode != 409) throw failure
                                linked(arqs.listLinks())
                            }
                            if (!active) {
                                metric(Observation.RELAY_PEER_ROUTE, ResultCode.UNAVAILABLE)
                                return@withLock null
                            }
                        }
                    }
                    if (!enabled()) return@withLock null
                    if (!hasRoute(peer)) {
                        check(preferences.edit().putString(peerKey(peer), hint.endpoint.toString())
                            .remove(repairKey(peer)).commit())
                        changes.tryEmit(Unit)
                    }
                    metric(Observation.RELAY_PEER_ROUTE, ResultCode.SUCCESS)
                    if (responding) RelayHint(server, local, null) else null
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    metric(Observation.RELAY_PEER_ROUTE, failure.arqsMetricResult())
                    throw failure
                }
            }
        }

    override suspend fun cycle(replica: SecurePreview, submitPending: Boolean, pollInbox: Boolean, checkProgress: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!enabled()) return@withContext false
        val peer = replica.activeRelationshipOrNull() ?: return@withContext false
        try { kotlinx.coroutines.withTimeoutOrNull(2_000L) { retryRouteCleanup(peer) } }
        catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (_: Exception) { metric(Observation.RELAY_PEER_ROUTE, ResultCode.PENDING) }
        val remote = if (hasRoute(peer)) preferences.getString(peerKey(peer), null)?.let(UUID::fromString) else null
        if (remote == null) {
            metric(Observation.RELAY_ELIGIBILITY, ResultCode.UNAVAILABLE)
            return@withContext false
        }
        val (server, identity) = try {
            requireNotNull(load())
        } catch (failure: Exception) {
            metric(Observation.RELAY_IDENTITY, ResultCode.FAILURE)
            throw failure
        }
        try {
            ArqsCarrier(server, identity.apiKey, observe = observe).use {
                SecureRelay(replica, it, identity.defaultEndpointId, remote, peer, observe, afterCustody)
                    .cycle(submitPending, pollInbox, checkProgress)
            }
        } catch (failure: Exception) {
            if (!failure.arqsRouteMissing()) throw failure
            if (hasRoute(peer)) {
                check(preferences.edit().putBoolean(repairKey(peer), true).commit())
                changes.tryEmit(Unit)
            }
            metric(Observation.RELAY_PEER_ROUTE, ResultCode.UNAVAILABLE)
            return@withContext false
        }
        true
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
        ArqsCarrier(server, identity.apiKey, observe = observe).use {
            val queued = it.send(identity.defaultEndpointId, remote, challenge, replica.relayTestRequest(peer, challenge))
            require(queued.packetId == challenge && queued.result in setOf("accepted", "duplicate"))
        }
        true
    }

    override suspend fun queueRouteRevocation(peer: RelationshipId?) = withContext(Dispatchers.IO) {
        enrollment.withLock {
            val entries = preferences.all.filterKeys { key ->
                if (peer == null) key.startsWith("peer:") else key == peerKey(peer)
            }
            val edit = preferences.edit()
            entries.forEach { (key, value) ->
                (value as? String)?.let { edit.putBoolean("revoke:$it", true) }
                edit.remove(key).remove("repair:" + key.substringAfter(':'))
            }
            check(edit.commit())
        }
    }

    override suspend fun retryRouteCleanup(peer: RelationshipId?, force: Boolean) = withContext(Dispatchers.IO) {
        enrollment.withLock {
            if (!enabled()) return@withLock
            val now = syncClock()
            if (!force && now < nextCleanup) return@withLock
            val known = peer?.let { preferences.getString(peerKey(it), null) }
            val queued = preferences.all.keys.filter { it.startsWith("revoke:") }
            if (queued.isEmpty() && known == null) return@withLock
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
                    if (other != known && ("revoke:$other" in queued || known != null)) {
                        arqs.revokeLink(link.linkId)
                    }
                }
            }
            val edit = preferences.edit()
            queued.forEach(edit::remove)
            check(edit.commit())
        }
    }

    override suspend fun removeTestIdentity() = withContext(Dispatchers.IO) {
        require(slot.startsWith("arqs") || BuildConfig.DEBUG && slot.startsWith("track"))
        val (server, identity) = load() ?: return@withContext
        client(server, identity.apiKey).use { it.deleteIdentity() }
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

    private fun client(server: String, key: String?) =
        ARQSClient(server, key, timeout = 10.0, transportPolicy = TransportPolicy.REQUIRE_HTTPS,
            allowLocalHttpAuth = false).apply {
            maxResponseBytes = 128L * 1024
            maxWireResponseBytes = 128L * 1024
        }
}
