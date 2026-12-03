package app.pumping.sync.preview

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.InetAddress
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.transport.AndroidIpDiscovery
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.OpaqueSocketTransport
import app.pumping.sync.transport.RouteKind
import app.pumping.sync.transport.TransportException
import app.pumping.sync.transport.TransportFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import us.voidpoint.arqs.e2ee.RelationshipId

internal class PreviewLan(
    private val discovery: AndroidIpDiscovery,
    context: Context? = null,
    private val observe: (ObservationEvent) -> Unit = {},
) {
    private val manager = context?.getSystemService(ConnectivityManager::class.java)

    @Suppress("DEPRECATION")
    private fun wifiGatewayHints(): List<String> = manager?.let { connectivity ->
        connectivity.allNetworks.asSequence().filter { network ->
            connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }.flatMap { connectivity.getLinkProperties(it)?.routes.orEmpty().asSequence() }
            .filter { it.isDefaultRoute }
            .mapNotNull { it.gateway }
            .filter { it.address.size == 4 && it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }.distinct().take(1).toList()
    }.orEmpty()

    // Compare the on-link gateway through the API 26 RouteInfo accessors.
    @Suppress("DEPRECATION") // Include secondary and unvalidated Wi-Fi network routes for this one-shot lookup.
    private fun localWifi(host: String) = manager?.let { connectivity ->
        if (!host.all { it in "0123456789abcdefABCDEF.:" }) return@let null
        val destination = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return@let null
        connectivity.allNetworks.firstOrNull { network ->
            connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                connectivity.getLinkProperties(network)?.routes.orEmpty().any {
                    it.gateway?.isAnyLocalAddress != false && it.destination.prefixLength > 0 &&
                        it.destination.contains(destination)
                }
        }
    }

    suspend fun connect(
        replica: SecurePreview, peer: RelationshipId, card: PairingCard?, fallback: String?,
        socket: OpaqueSocketTransport, allowDiscovery: Boolean = true, discovering: () -> Unit,
    ): OpaqueRoute? = coroutineScope {
        suspend fun authenticate(host: String, port: Int): OpaqueRoute? {
            val network = localWifi(host)
            val route = socket.route(RouteKind.IP, host, port, bind = network?.let { selected ->
                { stream -> selected.bindSocket(stream) }
            })
            return try {
                withTimeoutOrNull(1_100) {
                    replica.probe(peer, route)
                    route
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
        }

        suspend fun hints(): OpaqueRoute? {
            if (fallback != null) authenticate(fallback, PREVIEW_PORT)?.let { return it }
            if (card == null || card.port == 0) return null
            // The gateway can be the paired phone when it hosts the current hotspot.
            // This is one concrete route hint, never a network scan or a trust decision.
            val addresses = (card.addresses.take(1) + wifiGatewayHints() + card.addresses.drop(1)).distinct()
            for (address in addresses) authenticate(address, card.port)?.let { return it }
            return null
        }

        if (!allowDiscovery || card == null || card.port == 0) return@coroutineScope hints()
        val hinted = async { hints() }
        val refreshed = async {
            // Prefer a usable exchanged endpoint without letting stale endpoints serially exhaust the LAN slice.
            delay(250)
            discovering()
            val started = syncClock()
            var outcome = ResultCode.SUCCESS
            try {
                val service = withTimeoutOrNull(4_000) {
                    discovery.discover().first { services -> services.count { it.serviceName == card.service } == 1 }
                        .single { it.serviceName == card.service }
                }
                if (service == null) {
                    outcome = ResultCode.TIMEOUT
                    return@async null
                }
                val resolved = discovery.resolve(service)
                for (address in resolved.addresses.mapNotNull { it.hostAddress }.take(4)) {
                    authenticate(address, resolved.port)?.let { return@async it }
                }
                outcome = ResultCode.UNAVAILABLE
                null
            } catch (cancel: CancellationException) {
                outcome = ResultCode.CANCELLED
                throw cancel
            } catch (failure: TransportException) {
                outcome = when (failure.reason) {
                    TransportFailure.PERMISSION -> ResultCode.PERMISSION
                    TransportFailure.TIMEOUT -> ResultCode.TIMEOUT
                    else -> ResultCode.FAILURE
                }
                null
            } catch (_: Exception) {
                outcome = ResultCode.FAILURE
                null
            } finally {
                observe(ObservationEvent(Observation.NSD_DISCOVERY, outcome, PathKind.IP, durationMs = syncClock() - started))
            }
        }
        try {
            select {
                hinted.onAwait { it ?: refreshed.await() }
                refreshed.onAwait { it ?: hinted.await() }
            }
        } finally {
            hinted.cancel()
            refreshed.cancel()
        }
    }
}

internal const val PREVIEW_PORT = 38493
