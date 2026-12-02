package app.pumping.sync.transport.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import android.os.SystemClock
import app.pumping.sync.transport.OpaqueFrame
import app.pumping.sync.transport.TransportException
import app.pumping.sync.transport.TransportFailure
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.PushbackInputStream
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Optional LE link-parameter requests made through a companion GATT client (see LeLinkTuner). */
internal enum class LinkTuning { NONE, HIGH, HIGH_2M }

/** Bluetooth channel types that carry the same OpaqueFrame stream protocol. */
internal enum class BluetoothChannel { L2CAP_LE, RFCOMM }

/** Typed transport-local metric. No addresses, names, tokens or payload bytes. */
internal data class BtMetric(
    val phase: String, // connect, exchange, accept, session
    val result: String, // SUCCESS or a TransportFailure name
    val durationMs: Long,
    val sentBytes: Int = 0,
    val receivedBytes: Int = 0,
    val channel: BluetoothChannel,
    val txPacket: Int? = null,
    val rxPacket: Int? = null,
)

internal object BluetoothStream {
    /** Fixed protocol UUID for the experimental RFCOMM service record. Identifies the protocol only. */
    val RFCOMM_SERVICE: UUID = UUID.fromString("7c3b1f2e-5a54-4d1e-9f0a-3b6e2c8d4a92")
    private const val SERVICE_NAME = "Pumping sync (experimental)"

    /** Conservative sustained-rate floor used only to bound large-frame deadlines. */
    private const val MIN_BYTES_PER_SECOND = 8 * 1024

    fun deadlineFor(bytes: Int, baseMillis: Long = 8_000): Long = baseMillis + bytes * 1_000L / MIN_BYTES_PER_SECOND

    fun adapter(context: Context): BluetoothAdapter =
        context.applicationContext.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf {
            runCatching { it.isEnabled }.getOrDefault(false)
        } ?: throw TransportException(TransportFailure.UNAVAILABLE)

    @SuppressLint("NewApi")
    fun listen(adapter: BluetoothAdapter, channel: BluetoothChannel): BluetoothServerSocket = guard {
        when (channel) {
            BluetoothChannel.L2CAP_LE -> {
                if (Build.VERSION.SDK_INT < 29) throw TransportException(TransportFailure.UNAVAILABLE)
                // Insecure: no bonding or system pairing prompt. Authentication is the E2EE layer's job.
                adapter.listenUsingInsecureL2capChannel()
            }
            BluetoothChannel.RFCOMM -> adapter.listenUsingInsecureRfcommWithServiceRecord(SERVICE_NAME, RFCOMM_SERVICE)
        }
    }

    @SuppressLint("NewApi")
    fun socket(device: BluetoothDevice, channel: BluetoothChannel, psm: Int): BluetoothSocket = guard {
        when (channel) {
            BluetoothChannel.L2CAP_LE -> {
                if (Build.VERSION.SDK_INT < 29) throw TransportException(TransportFailure.UNAVAILABLE)
                device.createInsecureL2capChannel(psm)
            }
            BluetoothChannel.RFCOMM -> device.createInsecureRfcommSocketToServiceRecord(RFCOMM_SERVICE)
        }
    }

    fun output(socket: BluetoothSocket): DataOutputStream {
        // Coalesce the 8-byte header with the body so L2CAP does not emit tiny SDUs per field.
        val size = runCatching { socket.maxTransmitPacketSize }.getOrDefault(0).coerceIn(4_096, 65_536)
        return DataOutputStream(BufferedOutputStream(socket.outputStream, size))
    }

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (failure: SecurityException) {
        throw TransportException(TransportFailure.PERMISSION, failure)
    } catch (failure: IOException) {
        throw TransportException(TransportFailure.UNAVAILABLE, failure)
    }

    fun classify(failure: Throwable): Exception = when (failure) {
        is TransportException -> failure
        is SecurityException -> TransportException(TransportFailure.PERMISSION, failure)
        is RejectedExecutionException -> TransportException(TransportFailure.BUSY, failure)
        is IOException -> TransportException(TransportFailure.DISCONNECTED, failure)
        is Exception -> failure
        else -> TransportException(TransportFailure.DISCONNECTED, failure)
    }
}

/**
 * Accepts Bluetooth stream sessions and answers each framed request with exactly one framed reply.
 * The reply callback runs on a bounded worker thread and must itself be bounded. A request that
 * throws closes that session without a reply. close() stops accepting and closes every session.
 */
internal class BluetoothStreamServer(
    context: Context,
    val channel: BluetoothChannel,
    private val maxSessions: Int = 2,
    private val idleMillis: Long = 30_000,
    private val metric: (BtMetric) -> Unit = {},
    private val reply: (ByteArray) -> ByteArray,
) : Closeable {
    private val server: BluetoothServerSocket = BluetoothStream.listen(BluetoothStream.adapter(context), channel)
    private val sessions = mutableSetOf<BluetoothSocket>()
    private val watchdog = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val closed = AtomicBoolean()
    val exchanges = AtomicInteger()

    /** Dynamic PSM for L2CAP. RFCOMM uses the SDP service record instead and reports -1. */
    val psm: Int = if (channel == BluetoothChannel.L2CAP_LE && Build.VERSION.SDK_INT >= 29) server.psm else -1

    init {
        thread(name = "pumping-bt-accept", isDaemon = true) {
            try {
                while (!closed.get()) {
                    val socket = server.accept()
                    val admitted = synchronized(sessions) {
                        (!closed.get() && sessions.size < maxSessions).also { if (it) sessions.add(socket) }
                    }
                    if (!admitted) {
                        runCatching { socket.close() }
                        metric(BtMetric("accept", TransportFailure.BUSY.name, 0, channel = channel))
                        continue
                    }
                    metric(BtMetric("accept", "SUCCESS", 0, channel = channel,
                        txPacket = runCatching { socket.maxTransmitPacketSize }.getOrNull(),
                        rxPacket = runCatching { socket.maxReceivePacketSize }.getOrNull()))
                    thread(name = "pumping-bt-session", isDaemon = true) { serve(socket) }
                }
            } catch (_: IOException) {
                // close() unblocks accept.
            } finally {
                close()
            }
        }
    }

    /** Sessions currently being served (accepted or adopted). */
    val activeSessions: Int get() = synchronized(sessions) { sessions.size }

    /**
     * Serves an outbound socket this side connected (role reversal: we are the LE central but still
     * answer requests). Same admission limit, bounds and close() behaviour as accepted sessions.
     */
    fun adopt(socket: BluetoothSocket): Boolean {
        val admitted = synchronized(sessions) {
            (!closed.get() && sessions.size < maxSessions).also { if (it) sessions.add(socket) }
        }
        if (!admitted) { runCatching { socket.close() }; return false }
        metric(BtMetric("adopt", "SUCCESS", 0, channel = channel))
        thread(name = "pumping-bt-session", isDaemon = true) { serve(socket) }
        return true
    }

    private fun serve(socket: BluetoothSocket) {
        val opened = SystemClock.elapsedRealtime()
        var result = "SUCCESS"
        try {
            val input = PushbackInputStream(BufferedInputStream(socket.inputStream, 65_536), 1)
            val output = BluetoothStream.output(socket)
            while (!closed.get()) {
                // Idle bound while waiting for the next request.
                var guard = watchdog.schedule({ runCatching { socket.close() } }, idleMillis, MILLISECONDS)
                val first = input.read()
                guard.cancel(false)
                if (first < 0) break
                input.unread(first)
                // Transfer bound for the largest permitted frame once a request has started.
                guard = watchdog.schedule({ runCatching { socket.close() } },
                    BluetoothStream.deadlineFor(OpaqueFrame.MAX_BYTES), MILLISECONDS)
                try {
                    val request = OpaqueFrame.read(DataInputStream(input))
                    val response = reply(request)
                    OpaqueFrame.write(output, response)
                    exchanges.incrementAndGet()
                } finally {
                    guard.cancel(false)
                }
            }
        } catch (failure: Exception) {
            result = ((BluetoothStream.classify(failure) as? TransportException)?.reason ?: TransportFailure.DISCONNECTED).name
        } finally {
            runCatching { socket.close() }
            synchronized(sessions) { sessions.remove(socket) }
            metric(BtMetric("session", result, SystemClock.elapsedRealtime() - opened, channel = channel))
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        synchronized(sessions) { sessions.toList() }.forEach { runCatching { it.close() } }
        watchdog.shutdownNow()
    }
}

/**
 * Client route to one discovered peer locator. The first exchange connects. A session carries
 * sequential framed request/reply exchanges, and any failure retires it. The caller retries with the
 * same ciphertext, which then reconnects. The locator is an untrusted hint, so the caller must
 * authenticate the route (SecurePreview.probe) before sending application data.
 */
internal class BluetoothRoute(
    context: Context,
    private val device: BluetoothDevice,
    val channel: BluetoothChannel,
    private val psm: Int,
    private val connectMillis: Long = 12_000,
    private val tuning: LinkTuning = LinkTuning.NONE,
    private val metric: (BtMetric) -> Unit = {},
    /** A socket the peer connected to us (role reversal). Such a route never dials; losing it is final. */
    adopted: BluetoothSocket? = null,
    /** Experiment switch for the A/B comparison; production would always release. */
    private val releaseLinks: Boolean = true,
    /** Receives the outcome of each post-session link release (diagnostics only; no addresses). */
    private val releaseLog: (String) -> Unit = {},
) : Closeable {
    @Volatile private var adopted: BluetoothSocket? = adopted
    private val adoptedOnly = adopted != null
    @Volatile private var tuner: LeLinkTuner? = null
    private val app = context.applicationContext
    private val lock = Mutex()
    private val workers = ThreadPoolExecutor(1, 2, 5_000, MILLISECONDS, ArrayBlockingQueue(2))
    private val deadlines = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var output: DataOutputStream? = null
    @Volatile private var input: DataInputStream? = null
    @Volatile private var closed = false
    /** An LE link to the peer existed at some point (connected, or a channel was refused quickly). */
    @Volatile private var linkTouched = false
    /** A connect was cancelled mid-flight (a race loser); the link may have formed just before. */
    @Volatile private var connectAborted = false

    /** Outcome of the post-session link release (see LeLinkRelease), for diagnostics. */
    @Volatile var releaseOutcome: String = "-"
        private set

    val connected: Boolean get() = socket?.isConnected == true

    suspend fun connect() = lock.withLock { ensureConnected() }

    /** [replyBudget] sizes the deadline; it does not limit the accepted reply length. */
    suspend fun exchange(message: ByteArray, replyBudget: Int = message.size): ByteArray = lock.withLock {
        OpaqueFrame.validateLength(message.size)
        ensureConnected()
        val live = requireNotNull(socket)
        val out = requireNotNull(output)
        val inp = requireNotNull(input)
        val start = SystemClock.elapsedRealtime()
        try {
            val response = blocking(BluetoothStream.deadlineFor(message.size + replyBudget), live) {
                OpaqueFrame.write(out, message)
                OpaqueFrame.read(inp)
            }
            metric(BtMetric("exchange", "SUCCESS", SystemClock.elapsedRealtime() - start,
                message.size, response.size, channel))
            response
        } catch (failure: Exception) {
            retire()
            metric(BtMetric("exchange", failure.reasonName(), SystemClock.elapsedRealtime() - start,
                message.size, 0, channel))
            throw failure
        }
    }

    private suspend fun ensureConnected() {
        if (closed) throw TransportException(TransportFailure.UNAVAILABLE)
        if (socket?.isConnected == true) return
        retire()
        if (adoptedOnly) {
            val given = adopted ?: throw TransportException(TransportFailure.DISCONNECTED)
            adopted = null
            socket = given
            output = BluetoothStream.output(given)
            input = DataInputStream(BufferedInputStream(given.inputStream, 65_536))
            return
        }
        val fresh = BluetoothStream.socket(device, channel, psm)
        val start = SystemClock.elapsedRealtime()
        try {
            blocking(connectMillis, fresh) { fresh.connect() }
        } catch (failure: Exception) {
            runCatching { fresh.close() }
            val elapsed = SystemClock.elapsedRealtime() - start
            if (failure is kotlinx.coroutines.CancellationException) connectAborted = true
            else if (failure.reasonName() != "TIMEOUT" && elapsed < LeLinkRelease.REFUSED_WITHIN_MS) linkTouched = true
            metric(BtMetric("connect", failure.reasonName(), SystemClock.elapsedRealtime() - start, channel = channel))
            throw failure
        }
        socket = fresh
        linkTouched = true
        output = BluetoothStream.output(fresh)
        input = DataInputStream(BufferedInputStream(fresh.inputStream, 65_536))
        metric(BtMetric("connect", "SUCCESS", SystemClock.elapsedRealtime() - start, channel = channel,
            txPacket = runCatching { fresh.maxTransmitPacketSize }.getOrNull(),
            rxPacket = runCatching { fresh.maxReceivePacketSize }.getOrNull()))
        if (tuning != LinkTuning.NONE && channel == BluetoothChannel.L2CAP_LE) {
            val tuningStart = SystemClock.elapsedRealtime()
            tuner = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                LeLinkTuner.attach(app, device, high = true, twoM = tuning == LinkTuning.HIGH_2M)
            }
            metric(BtMetric("tune", if (tuner != null) "SUCCESS" else TransportFailure.UNAVAILABLE.name,
                SystemClock.elapsedRealtime() - tuningStart, channel = channel))
        }
    }

    /** Runs blocking socket work with a deadline. Timeout or cancellation closes [abort]. */
    private suspend fun <T> blocking(deadlineMillis: Long, abort: BluetoothSocket, block: () -> T): T =
        suspendCancellableCoroutine { continuation ->
            val finished = AtomicBoolean()
            val timer = deadlines.schedule({
                if (finished.compareAndSet(false, true)) {
                    runCatching { abort.close() }
                    continuation.resumeWithException(TransportException(TransportFailure.TIMEOUT))
                }
            }, deadlineMillis, MILLISECONDS)
            continuation.invokeOnCancellation {
                if (finished.compareAndSet(false, true)) {
                    timer.cancel(false)
                    runCatching { abort.close() }
                }
            }
            try {
                workers.execute {
                    try {
                        val value = block()
                        if (finished.compareAndSet(false, true)) {
                            timer.cancel(false)
                            continuation.resume(value)
                        }
                    } catch (failure: Throwable) {
                        if (finished.compareAndSet(false, true)) {
                            timer.cancel(false)
                            continuation.resumeWithException(BluetoothStream.classify(failure))
                        }
                    }
                }
            } catch (failure: RejectedExecutionException) {
                if (finished.compareAndSet(false, true)) {
                    timer.cancel(false)
                    continuation.resumeWithException(TransportException(TransportFailure.BUSY, failure))
                }
            }
        }

    private fun retire() {
        tuner?.close()
        tuner = null
        val previous = socket
        socket = null
        output = null
        input = null
        previous?.let { runCatching { it.close() } }
    }

    override fun close() {
        closed = true
        adopted?.let { runCatching { it.close() } }
        adopted = null
        retire()
        workers.shutdown()
        deadlines.shutdownNow()
        // We dialled: release the LE link so it does not outlive the session (see LeLinkRelease).
        if (!adoptedOnly && linkTouched && channel == BluetoothChannel.L2CAP_LE && releaseLinks) {
            linkTouched = false
            releaseOutcome = LeLinkRelease.release(app, device)
            releaseLog("after-session $releaseOutcome")
            metric(BtMetric("release", releaseOutcome.substringBefore('@'), 0, channel = channel))
        } else if (!adoptedOnly && connectAborted && channel == BluetoothChannel.L2CAP_LE && releaseLinks) {
            // Race loser (measured: a cancelled dial left a stuck link). Off the caller's path, because the
            // race waits for its losers before the winner's session starts. Bounded by LeLinkRelease.
            connectAborted = false
            releaseOutcome = "async"
            kotlin.concurrent.thread(name = "pumping-bt-release", isDaemon = true) {
                releaseLog("race-loser " + LeLinkRelease.release(app, device))
            }
        }
    }
}

internal fun Exception.reasonName(): String = when (this) {
    is TransportException -> reason.name
    is kotlinx.coroutines.CancellationException -> "CANCELLED"
    else -> "FAILURE"
}
