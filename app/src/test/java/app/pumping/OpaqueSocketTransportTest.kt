package app.pumping

import app.pumping.sync.transport.*
import app.pumping.observability.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread

class OpaqueSocketTransportTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val sample = byteArrayOf(0, 14, -1)

    @Test fun ipv4AndIpv6ExchangeOpaqueBytes() = runBlocking {
        // Explicit listeners make this exercise both stacks rather than default address selection.
        for (literal in listOf("127.0.0.1", "::1")) {
            OpaqueSocketTransport().use { transport ->
                transport.listen(InetAddress.getByName(literal), 0) { it.reversedArray() }.use { server ->
                    assertArrayEquals(sample.reversedArray(),
                        transport.route(RouteKind.IP, literal, server.port).exchange(sample))
                }
            }
        }
    }

    @Test fun frameLimitsAndTruncationAreEnforcedBeforeAllocation() {
        val out = ByteArrayOutputStream()
        val writer = DataOutputStream(out)
        OpaqueFrame.write(writer, sample)
        val valid = out.toByteArray()
        assertArrayEquals(sample, OpaqueFrame.read(DataInputStream(ByteArrayInputStream(valid))))
        for (badLength in listOf(-1, 0, OpaqueFrame.MAX_BYTES + 1, Int.MAX_VALUE)) {
            val bad = valid.copyOf(8)
            java.nio.ByteBuffer.wrap(bad).putInt(4, badLength)
            val failure = assertThrows(TransportException::class.java) {
                OpaqueFrame.read(DataInputStream(ByteArrayInputStream(bad)))
            }
            assertEquals(TransportFailure.INVALID_FRAME, failure.reason)
        }
        assertThrows(java.io.EOFException::class.java) {
            OpaqueFrame.read(DataInputStream(ByteArrayInputStream(valid.copyOf(9))))
        }
    }

    @Test fun listenerCanRestartOnTheSamePortAfterAnExchange() = runBlocking {
        val port = OpaqueSocketTransport().use { transport ->
            transport.listen(loopback, 0) { it }.use { listener ->
                assertArrayEquals(sample, transport.route(RouteKind.IP, "127.0.0.1", listener.port).exchange(sample))
                listener.port
            }
        }
        OpaqueSocketTransport().use { transport ->
            transport.listen(loopback, port) { it }.use {
                assertArrayEquals(sample, transport.route(RouteKind.IP, "127.0.0.1", port).exchange(sample))
            }
        }
    }

    @Test fun timeoutAndConcurrentCancellationCloseTheConnection() = runBlocking {
        ServerSocket().use { server ->
            server.bind(InetSocketAddress(loopback, 0))
            val gotEof = java.util.concurrent.CountDownLatch(2)
            val connections = kotlinx.coroutines.channels.Channel<Unit>(ChannelCapacity)
            val reader = thread(isDaemon = true) {
                repeat(2) {
                    server.accept().use { socket ->
                        val input = DataInputStream(socket.getInputStream())
                        OpaqueFrame.read(input)
                        connections.trySend(Unit)
                        if (input.read() == -1) gotEof.countDown()
                    }
                }
            }
            OpaqueSocketTransport(deadlineMillis = 400).use { transport ->
                val route = transport.route(RouteKind.IP, "127.0.0.1", server.localPort)
                val error = runCatching { route.exchange(sample) }.exceptionOrNull() as TransportException
                assertEquals(TransportFailure.TIMEOUT, error.reason)
                connections.receive()
                val pending = async { route.exchange(sample) }
                connections.receive()
                pending.cancelAndJoin()
                assertTrue(gotEof.await(3, java.util.concurrent.TimeUnit.SECONDS))
            }
            reader.join(3_000)
        }
    }

    @Test fun occupiedInboundWorkersLeaveOutboundConnectionAvailable() = runBlocking {
        val entered = java.util.concurrent.CountDownLatch(4)
        val release = java.util.concurrent.CountDownLatch(1)
        OpaqueSocketTransport(deadlineMillis = 4_000).use { local ->
            OpaqueSocketTransport().use { remote ->
                local.listen(loopback, 0) {
                    entered.countDown()
                    release.await(3, java.util.concurrent.TimeUnit.SECONDS)
                    it
                }.use { localListener ->
                    remote.listen(loopback, 0) { it }.use { remoteListener ->
                        val sockets = List(4) { java.net.Socket(loopback, localListener.port) }
                        try {
                            sockets.forEach { socket ->
                                OpaqueFrame.write(java.io.DataOutputStream(socket.getOutputStream()), sample)
                            }
                            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
                            assertArrayEquals(sample, local.route(RouteKind.IP, "127.0.0.1", remoteListener.port).exchange(sample))
                        } finally {
                            release.countDown()
                            sockets.forEach(java.net.Socket::close)
                        }
                    }
                }
            }
        }
    }

    @Test fun lostReplyRetriesTheSameMessageThroughAnotherRoute() = runBlocking {
        val received = mutableListOf<ByteArray>()
        val metrics = mutableListOf<ObservationEvent>()
        OpaqueSocketTransport(observe = { metrics.add(it) }).use { transport ->
            transport.listen(loopback, 0) { bytes ->
                synchronized(received) { received.add(bytes) }
                throw java.io.IOException("synthetic loss")
            }.use { first ->
                transport.listen(loopback, 0) { bytes ->
                    synchronized(received) { received.add(bytes) }
                    bytes
                }.use { second ->
                    val candidates = listOf(
                        RouteCandidate(transport.route(RouteKind.IP, "localhost", first.port)) { true },
                        RouteCandidate(transport.route(RouteKind.WIFI_DIRECT, "127.0.0.1", second.port)) { true },
                    )
                    assertArrayEquals(sample, RouteSelection(observe = { metrics.add(it) }).exchange(sample, candidates,
                        enabled = { setOf(RouteKind.IP, RouteKind.WIFI_DIRECT) }))
                    assertTrue(metrics.any { it.operation == Observation.IP_EXCHANGE && it.result == ResultCode.DISCONNECTED })
                    assertTrue(metrics.any { it.operation == Observation.ROUTE_FALLBACK && it.result == ResultCode.SUCCESS &&
                        it.fromPath == PathKind.IP && it.path == PathKind.WIFI_DIRECT })
                    assertEquals(1, metrics.count { it.operation == Observation.LOGICAL_EXCHANGE && it.result == ResultCode.SUCCESS })
                    synchronized(received) {
                        assertEquals(2, received.size)
                        received.forEach { assertArrayEquals(sample, it) }
                    }
                }
            }
        }
    }

    @Test fun disabledTransportAndInvalidFrameNeverFallThrough() = runBlocking {
        val attempted = mutableListOf<RouteKind>()
        fun route(kind: RouteKind) = RouteCandidate(object : OpaqueRoute {
            override val kind = kind
            override suspend fun exchange(message: ByteArray): ByteArray {
                attempted += kind
                throw TransportException(TransportFailure.INVALID_FRAME)
            }
        }) { true }
        val routes = listOf(route(RouteKind.IP), route(RouteKind.WIFI_DIRECT), route(RouteKind.ARQS))
        val error = runCatching {
            RouteSelection().exchange(sample, routes, enabled = { setOf(RouteKind.WIFI_DIRECT, RouteKind.ARQS) })
        }.exceptionOrNull() as TransportException
        assertEquals(TransportFailure.INVALID_FRAME, error.reason)
        assertEquals(listOf(RouteKind.WIFI_DIRECT), attempted)
    }

    private companion object { const val ChannelCapacity = 2 }
}
