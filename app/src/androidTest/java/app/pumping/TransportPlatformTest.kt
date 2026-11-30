package app.pumping

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.transport.AndroidIpDiscovery
import app.pumping.sync.transport.AndroidWifiDirect
import app.pumping.sync.transport.OpaqueSocketTransport
import app.pumping.sync.transport.RouteKind
import java.net.InetAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransportPlatformTest {
    private val payload = byteArrayOf(19, -24, 0, 36)

    @Test fun syntheticExchange() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val port = args.getString("transport-port")?.toInt() ?: 38491
        val ip = AndroidIpDiscovery(context)
        OpaqueSocketTransport().use { transport ->
            suspend fun send(kind: RouteKind, host: String, destination: Int = port) {
                val route = transport.route(kind, host, destination)
                val response = route.exchange(payload)
                assertArrayEquals(payload.reversedArray(), response)
            }
            suspend fun serve(address: InetAddress?, advertise: Boolean) {
                val received = CompletableDeferred<Unit>()
                transport.listen(address, port) { request ->
                    assertArrayEquals(payload, request)
                    received.complete(Unit)
                    request.reversedArray()
                }.use { listener ->
                    val announcement = if (advertise) launch { ip.advertise(listener.port).collect() } else null
                    try {
                        withTimeout(90_000) { received.await() }
                        // Keep this test listener alive while the worker writes its small response.
                        delay(500)
                    } finally {
                        announcement?.cancelAndJoin()
                    }
                }
            }
            when (args.getString("transport-mode")) {
                "ip-server" -> serve(address = null, advertise = true)
                "ip-client" -> send(RouteKind.IP, requireNotNull(args.getString("transport-host")))
                "nsd-client" -> {
                    val service = withTimeout(30_000) {
                        ip.discover().first { found -> found.any { it.serviceName.startsWith("Pumping sync") } }
                            .first { it.serviceName.startsWith("Pumping sync") }
                    }
                    val hint = ip.resolve(service)
                    var failure: Exception? = null
                    for (address in hint.addresses) {
                        try {
                            send(RouteKind.IP, requireNotNull(address.hostAddress), hint.port)
                            return@runBlocking
                        } catch (error: app.pumping.sync.transport.TransportException) {
                            failure = error
                        }
                    }
                    throw requireNotNull(failure)
                }
                "direct-server" -> AndroidWifiDirect(context).use { direct ->
                    val group = direct.host()
                    serve(group.ownerAddress, advertise = false)
                }
                "direct-client" -> AndroidWifiDirect(context).use { direct ->
                    val name = requireNotNull(args.getString("transport-peer-name"))
                    val peer = withTimeout(30_000) {
                        direct.discover().first { peers -> peers.count { it.name == name } == 1 }
                            .single { it.name == name }
                    }
                    val group = direct.connect(peer)
                    send(RouteKind.WIFI_DIRECT, requireNotNull(group.ownerAddress.hostAddress))
                }
                null -> {
                    transport.listen(InetAddress.getByName("127.0.0.1"), 0) { it.reversedArray() }.use { listener ->
                        val registered = CompletableDeferred<Unit>()
                        val advertisement = launch {
                            ip.advertise(listener.port).collect { registered.complete(Unit) }
                        }
                        try {
                            withTimeout(10_000) { registered.await() }
                            send(RouteKind.IP, "127.0.0.1", listener.port)
                        } finally {
                            advertisement.cancelAndJoin()
                        }
                    }
                }
                else -> error("Unknown synthetic transport mode")
            }
        }
    }
}
