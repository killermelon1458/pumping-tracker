package app.pumping.sync.preview

import android.content.Context
import android.util.AtomicFile
import app.pumping.observability.ObservationEvent
import app.pumping.sync.transport.ArqsCarrier
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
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

    override fun enabled(): Boolean = preferences.getBoolean("enabled", false)

    override suspend fun configuredOrigin(): String? = withContext(Dispatchers.IO) {
        preferences.getString("configuredOrigin", null) ?: load()?.first
    }

    override suspend fun enable(server: String, retryUnconfirmed: Boolean) = withContext(Dispatchers.IO) {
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
                client(origin, null).use { it.register("Pumping Tracker synthetic test $slot") }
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

    override suspend fun approve(peer: RelationshipId, hint: RelayHint?, responding: Boolean): RelayHint? = withContext(Dispatchers.IO) {
        if (!enabled() || hint == null) return@withContext null
        val (server, identity) = requireNotNull(load())
        require(server == hint.server && identity.defaultEndpointId != hint.endpoint)
        val local = identity.defaultEndpointId
        client(server, identity.apiKey).use { arqs ->
            val alreadyLinked = arqs.listLinks().any { it.binding(local, hint.endpoint) }
            val linked = if (alreadyLinked) true else if (responding && hint.code != null) {
                arqs.redeemLinkCode(hint.code, local).binding(local, hint.endpoint)
            } else false
            require(linked) { "The relay link is unavailable" }
        }
        check(preferences.edit().putString("peer:${peer.toHex()}", hint.endpoint.toString()).commit())
        if (responding) RelayHint(server, local, null) else null
    }

    override suspend fun cycle(replica: SecurePreview, submitPending: Boolean, pollInbox: Boolean, checkProgress: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!enabled()) return@withContext false
        val peer = replica.activeRelationshipOrNull() ?: return@withContext false
        val remote = preferences.getString("peer:${peer.toHex()}", null)?.let(UUID::fromString)
            ?: return@withContext false
        val (server, identity) = requireNotNull(load())
        ArqsCarrier(server, identity.apiKey, observe = observe).use {
            SecureRelay(replica, it, identity.defaultEndpointId, remote, peer, observe, afterCustody).cycle(submitPending, pollInbox, checkProgress)
        }
        true
    }

    /** Test routes are removed from the dedicated node after verification. */
    internal suspend fun revokeRoute(peer: RelationshipId) = withContext(Dispatchers.IO) {
        val (server, identity) = requireNotNull(load())
        val key = "peer:${peer.toHex()}"
        val remote = UUID.fromString(requireNotNull(preferences.getString(key, null)))
        client(server, identity.apiKey).use { arqs ->
            arqs.listLinks().filter { it.binding(identity.defaultEndpointId, remote) }
                .forEach { arqs.revokeLink(it.linkId) }
        }
        check(preferences.edit().remove(key).commit())
    }

    internal suspend fun removeTestIdentity() = withContext(Dispatchers.IO) {
        require(slot.startsWith("arqs"))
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
