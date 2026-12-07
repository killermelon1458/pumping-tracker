package app.pumping.sync.transport

import app.pumping.observability.*
import java.net.Inet6Address

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal enum class RouteKind { IP, WIFI_DIRECT, ARQS }
internal enum class TransportFailure { UNAVAILABLE, PERMISSION, BUSY, TIMEOUT, DISCONNECTED, INVALID_FRAME }

internal class TransportException(val reason: TransportFailure, cause: Throwable? = null) :
    IOException(reason.name, cause)

internal interface OpaqueRoute {
    val kind: RouteKind
    suspend fun exchange(message: ByteArray): ByteArray
}

/** Local TCP framing. The body belongs to the caller and carries no transport identity or approval. */
internal object OpaqueFrame {
    const val MAX_BYTES = 1_048_576 + 1_024
    private const val MAGIC = 0x50544B01 // PTK, transport framing version 1

    fun write(output: DataOutputStream, bytes: ByteArray) {
        validateLength(bytes.size)
        output.writeInt(MAGIC)
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    fun read(input: DataInputStream, onValidHeader: () -> Unit = {}): ByteArray {
        if (input.readInt() != MAGIC) throw TransportException(TransportFailure.INVALID_FRAME)
        val size = input.readInt()
        validateLength(size)
        onValidHeader()
        return ByteArray(size).also(input::readFully)
    }

    fun validateLength(size: Int) {
        if (size !in 1..MAX_BYTES) throw TransportException(TransportFailure.INVALID_FRAME)
    }
}

internal class OpaqueSocketTransport(
    private val deadlineMillis: Int = 5_000,
    private val observe: (ObservationEvent) -> Unit = {},
) : Closeable {
    init { require(deadlineMillis > 0) }
    private val outgoing = mutableSetOf<Socket>()
    private val incoming = mutableSetOf<Socket>()
    private val listeners = mutableSetOf<ServerSocket>()
    private val deadlines = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val transfers = ThreadPoolExecutor(4, 4, 0, MILLISECONDS, ArrayBlockingQueue(4))
    private val incomingTransfers = ThreadPoolExecutor(4, 4, 0, MILLISECONDS, ArrayBlockingQueue(4))
    private var closed = false

    fun route(kind: RouteKind, host: String, port: Int, connected: (InetAddress) -> Unit = {}, bind: ((Socket) -> Unit)? = null): OpaqueRoute {
        require(kind != RouteKind.ARQS && host.isNotBlank() && port in 1..65535)
        return object : OpaqueRoute {
            override val kind = kind
            override suspend fun exchange(message: ByteArray): ByteArray {
                val operation = if (kind == RouteKind.IP) Observation.IP_EXCHANGE else Observation.DIRECT_EXCHANGE
                val start = System.nanoTime()
                val family = java.util.concurrent.atomic.AtomicReference<AddressFamily>()
                fun record(result: ResultCode, bytes: Int? = null) {
                    observe(ObservationEvent(operation, result, kind.metricPath, family.get(),
                        (System.nanoTime() - start) / 1_000_000, bytes))
                }
                observe(ObservationEvent(operation, ResultCode.STARTED, kind.metricPath, bytes = message.size))
                try {
                    val response = this@OpaqueSocketTransport.exchange(host, port, message, bind) { address ->
                        family.set(if (address is Inet6Address) AddressFamily.IPV6 else AddressFamily.IPV4)
                        connected(address)
                    }
                    record(ResultCode.SUCCESS, message.size + response.size)
                    return response
                } catch (failure: Exception) {
                    record(failure.metricResult())
                    throw failure
                }
            }
        }
    }

    private suspend fun exchange(host: String, port: Int, message: ByteArray, bind: ((Socket) -> Unit)?, connected: (InetAddress) -> Unit): ByteArray {
        OpaqueFrame.validateLength(message.size)
        return suspendCancellableCoroutine { continuation ->
            val socket = Socket()
            try {
                track(socket)
                continuation.invokeOnCancellation { closeSocket(socket) }
                val finished = AtomicBoolean()
                val deadline = deadlines.schedule({
                    if (finished.compareAndSet(false, true)) {
                        closeSocket(socket)
                        continuation.resumeWithException(TransportException(TransportFailure.TIMEOUT))
                    }
                }, deadlineMillis.toLong(), MILLISECONDS)
                val execute = Runnable {
                    try {
                        if (!continuation.isActive) return@Runnable
                        bind?.invoke(socket)
                        socket.connect(InetSocketAddress(host, port), deadlineMillis)
                        connected(socket.inetAddress)
                        OpaqueFrame.write(DataOutputStream(socket.getOutputStream()), message)
                        val response = OpaqueFrame.read(DataInputStream(socket.getInputStream()))
                        if (finished.compareAndSet(false, true)) continuation.resume(response)
                    } catch (failure: Exception) {
                        if (finished.compareAndSet(false, true)) continuation.resumeWithException(classify(failure))
                    } finally {
                        deadline.cancel(false)
                        closeSocket(socket)
                    }
                }
                try {
                    transfers.execute(execute)
                } catch (failure: RejectedExecutionException) {
                    deadline.cancel(false)
                    if (finished.compareAndSet(false, true)) continuation.resumeWithException(classify(failure))
                    closeSocket(socket)
                }
            } catch (failure: Exception) {
                closeSocket(socket)
                continuation.resumeWithException(classify(failure))
            }
        }
    }

    /** The caller must keep the callback bounded. Each connection exchanges exactly one frame per side. */
    fun listen(address: InetAddress?, port: Int, reply: (ByteArray) -> ByteArray): Listener {
        val server = ServerSocket()
        try {
            // A resumed foreground preview must reclaim the port while old TCP connections expire.
            server.reuseAddress = true
            server.bind(InetSocketAddress(address, port), 4)
            synchronized(this) {
                if (closed || listeners.size >= 2) throw TransportException(TransportFailure.UNAVAILABLE)
                listeners.add(server)
            }
        } catch (failure: Exception) {
            server.close()
            throw classify(failure)
        }
        val listener = Listener(server)
        thread(name = "pumping-transport-accept", isDaemon = true) {
            try {
                while (!server.isClosed) accept(server.accept(), listener, reply)
            } catch (_: IOException) {
                // Closing the listener unblocks accept.
            } finally {
                listener.close()
            }
        }
        return listener
    }

    private fun accept(socket: Socket, listener: Listener, reply: (ByteArray) -> ByteArray) {
        try {
            track(socket, inbound = true)
            listener.track(socket)
            val deadline = deadlines.schedule({ closeSocket(socket) }, deadlineMillis.toLong(), MILLISECONDS)
            val headerDeadline = deadlines.schedule({ closeSocket(socket) }, minOf(1_000, deadlineMillis).toLong(), MILLISECONDS)
            try {
                incomingTransfers.execute {
                    try {
                        val request = OpaqueFrame.read(DataInputStream(socket.getInputStream())) { headerDeadline.cancel(false) }
                        OpaqueFrame.write(DataOutputStream(socket.getOutputStream()), reply(request))
                    } catch (_: Exception) {
                        // No response for invalid, timed out, or rejected requests.
                    } finally {
                        headerDeadline.cancel(false)
                        deadline.cancel(false)
                        listener.release(socket)
                    }
                }
            } catch (failure: RejectedExecutionException) {
                headerDeadline.cancel(false)
                deadline.cancel(false)
                throw failure
            }
        } catch (_: Exception) {
            listener.release(socket)
        }
    }

    @Synchronized
    private fun track(socket: Socket, inbound: Boolean = false) {
        if (closed) throw TransportException(TransportFailure.UNAVAILABLE)
        val sockets = if (inbound) incoming else outgoing
        if (sockets.size >= 4) throw TransportException(TransportFailure.BUSY)
        sockets.add(socket)
    }

    private fun closeSocket(socket: Socket) {
        runCatching { socket.close() }
        synchronized(this) {
            incoming.remove(socket)
            outgoing.remove(socket)
        }
    }

    override fun close() {
        val active = synchronized(this) {
            closed = true
            listeners.toList() to (incoming + outgoing)
        }
        active.first.forEach { runCatching { it.close() } }
        active.second.forEach(::closeSocket)
        // Let pending exchanges report failure after their sockets close.
        transfers.shutdown()
        incomingTransfers.shutdown()
        deadlines.shutdown()
    }

    internal inner class Listener(private val server: ServerSocket) : Closeable {
        private val accepted = mutableSetOf<Socket>()
        val port: Int get() = server.localPort

        @Synchronized
        fun track(socket: Socket) {
            if (server.isClosed) throw TransportException(TransportFailure.UNAVAILABLE)
            accepted.add(socket)
        }

        fun release(socket: Socket) {
            synchronized(this) { accepted.remove(socket) }
            closeSocket(socket)
        }

        override fun close() {
            runCatching { server.close() }
            synchronized(this) { accepted.toList() }.forEach(::release)
            synchronized(this@OpaqueSocketTransport) { listeners.remove(server) }
        }
    }

    private fun classify(failure: Exception): Exception = when (failure) {
        is TransportException -> failure
        is SecurityException -> TransportException(TransportFailure.PERMISSION, failure)
        is UnknownHostException -> TransportException(TransportFailure.UNAVAILABLE, failure)
        is SocketTimeoutException -> TransportException(TransportFailure.TIMEOUT, failure)
        is RejectedExecutionException -> TransportException(TransportFailure.BUSY, failure)
        is EOFException, is IOException -> TransportException(TransportFailure.DISCONNECTED, failure)
        else -> failure
    }
}
