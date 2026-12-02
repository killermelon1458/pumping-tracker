package app.pumping.sync.preview

import app.pumping.sync.transport.AndroidIpDiscovery
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.OpaqueSocketTransport
import app.pumping.sync.transport.RouteKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import us.voidpoint.arqs.e2ee.RelationshipId

internal class PreviewLan(private val discovery: AndroidIpDiscovery) {
    suspend fun connect(
        replica: SecurePreview, peer: RelationshipId, card: PairingCard?, fallback: String?,
        socket: OpaqueSocketTransport, allowDiscovery: Boolean = true, discovering: () -> Unit,
    ): OpaqueRoute? {
        suspend fun authenticate(host: String, port: Int): OpaqueRoute? {
            val route = socket.route(RouteKind.IP, host, port)
            return try {
                replica.probe(peer, route)
                route
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
        }

        if (fallback != null) authenticate(fallback, PREVIEW_PORT)?.let { return it }
        if (card == null || card.port == 0) return null
        for (address in card.addresses.take(4)) authenticate(address, card.port)?.let { return it }
        if (!allowDiscovery) return null
        discovering()
        val service = try {
            withTimeoutOrNull(4_000) {
                discovery.discover().first { services -> services.count { it.serviceName == card.service } == 1 }
                    .single { it.serviceName == card.service }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        } ?: return null
        val refreshed = try {
            discovery.resolve(service)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return null
        }
        for (address in refreshed.addresses.mapNotNull { it.hostAddress }.take(4)) {
            authenticate(address, refreshed.port)?.let { return it }
        }
        return null
    }
}

internal const val PREVIEW_PORT = 38493
