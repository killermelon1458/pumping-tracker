package app.pumping.sync.transport.qual

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.SystemClock
import app.pumping.sync.transport.bt.BleAdvertiser
import app.pumping.sync.transport.bt.BluetoothChannel
import app.pumping.sync.transport.bt.BluetoothStream
import app.pumping.sync.transport.bt.LeLinkRelease
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/**
 * Bluetooth LE L2CAP connection endurance, shared by the on-device qualification app and the USB lab
 * fixture (cycle 3). Minimal sequential sockets on a bare BluetoothServerSocket, with the app process's
 * descriptor counts after every connection. Every event goes to [emit] as one JSON object.
 */
internal object EnduranceSuite {
    /** Open descriptors of this process, and how many of them are sockets. */
    fun fdCounts(): Pair<Int, Int> {
        val entries = File("/proc/self/fd").listFiles() ?: return -1 to -1
        val sockets = entries.count {
            runCatching { java.nio.file.Files.readSymbolicLink(it.toPath()).toString().startsWith("socket:") }.getOrDefault(false)
        }
        return entries.size to sockets
    }

    private fun event(side: String, cycle: Int, result: String, ms: Long, extra: JSONObject = JSONObject()): JSONObject {
        val (fds, sockets) = fdCounts()
        return extra.put("side", side).put("cycle", cycle).put("result", result).put("ms", ms)
            .put("fds", fds).put("socketFds", sockets)
    }

    /**
     * Accepts up to [cycles] sequential connections. Per connection: read 64 bytes, echo them, then read to end
     * of stream before closing ([closePolicy] "eof", our transport's behaviour) or close after the reply
     * ("early"). Ends when [cycles] connections were served, [seconds] elapse, [stop] holds, or the caller is
     * cancelled. [ready] runs once listening and advertising.
     */
    suspend fun host(
        context: Context, cycles: Int, closePolicy: String, seconds: Long,
        stop: () -> Boolean = { false }, ready: () -> Unit = {}, idleAfterLastMs: Long = 0, emit: (JSONObject) -> Unit,
    ) {
        val lastActivity = java.util.concurrent.atomic.AtomicLong(0)
        val server = BluetoothStream.listen(BluetoothStream.adapter(context), BluetoothChannel.L2CAP_LE)
        emit(event("host", 0, "LISTENING", 0))
        val done = AtomicBoolean()
        val acceptor = thread(name = "endure-accept", isDaemon = true) {
            var cycle = 0
            try {
                while (!done.get() && cycle < cycles) {
                    val socket = server.accept()
                    cycle++
                    val start = SystemClock.elapsedRealtime()
                    val result = runCatching {
                        val input = DataInputStream(socket.inputStream)
                        val request = ByteArray(64).also { input.readFully(it) }
                        socket.outputStream.write(request)
                        socket.outputStream.flush()
                        if (closePolicy == "eof") { while (input.read() >= 0) Unit } else Thread.sleep(300)
                    }.exceptionOrNull()?.javaClass?.simpleName ?: "SUCCESS"
                    runCatching { socket.close() }
                    Thread.sleep(200)
                    lastActivity.set(SystemClock.elapsedRealtime())
                    emit(event("host", cycle, result, SystemClock.elapsedRealtime() - start, JSONObject().put("close", closePolicy)))
                }
            } catch (_: IOException) {
                // close() unblocks accept.
            }
        }
        try {
            BleAdvertiser(context).use { advertiser ->
                advertiser.start(server.psm, LabPurpose.token(LabPurpose.ENDURANCE), lowLatency = true)
                ready()
                val deadline = SystemClock.elapsedRealtime() + seconds * 1_000
                // With [idleAfterLastMs], the host also ends once the client has gone quiet after at least one connection.
                fun idle() = idleAfterLastMs > 0 && lastActivity.get() > 0 && SystemClock.elapsedRealtime() - lastActivity.get() > idleAfterLastMs
                while (SystemClock.elapsedRealtime() < deadline && acceptor.isAlive && !stop() && !idle()) {
                    coroutineContext.ensureActive()
                    delay(200)
                }
            }
        } finally {
            done.set(true)
            runCatching { server.close() }
            acceptor.join(2_000)
            emit(event("host", -1, "CLOSED", 0))
        }
    }

    /**
     * [cycles] sequential connect / 64-byte echo / hold / close cycles against the endurance host found by
     * scanning. [fail] dials a PSM nobody listens on instead. [release] applies LeLinkRelease after each cycle.
     * Stops after three consecutive unexpected failures so a degraded stack is not stressed further.
     *
     * After a failed connection the client rescans briefly (at most [rescanMs]) and reports whether the host was
     * still advertising, at the same address and PSM (booleans only; addresses are never recorded). This tests
     * the hypothesis that the host's resolvable private address rotated mid-run (AOSP re-enables a connectable
     * set with its old address after each connection, but rotation disables it briefly and assigns a new one),
     * which would strand a client that keeps dialling the address from its first scan. With [recover], the failed
     * cycle is retried once, after [gapMs], with the fresh scan result, as the sync path does (it always dials
     * an address from a fresh advertisement); later cycles use the fresh result too. One retry per cycle at most.
     * Returns the number of cycles whose first attempt succeeded; recovered cycles are reported in events.
     */
    suspend fun client(
        context: Context, cycles: Int, gapMs: Long = 1_500, holdMs: Long = 200, fail: Boolean = false,
        failPsm: Int = 253, release: Boolean = false, scanMs: Long = 20_000, recover: Boolean = false,
        rescanMs: Long = 4_000, emit: (JSONObject) -> Unit,
    ): Int {
        val started = SystemClock.elapsedRealtime()
        var hint = withTimeout(scanMs) { LabPurpose.scan(context, LabPurpose.ENDURANCE).first() }
        val token = hint.token.copyOf()
        emit(event("client", 0, "START", 0, JSONObject().put("fail", fail).put("discoveryMs", SystemClock.elapsedRealtime() - started)
            .put("rssi", hint.rssi)))
        var consecutive = 0
        var successes = 0
        var previousRelease = "-"
        var lastClosedAt = 0L
        for (cycle in 1..cycles) {
            coroutineContext.ensureActive()
            val sinceLastMs = if (lastClosedAt > 0) SystemClock.elapsedRealtime() - lastClosedAt else -1
            val outcome = cycle(context, hint.device, if (fail) failPsm else hint.psm, holdMs)
            lastClosedAt = SystemClock.elapsedRealtime()
            val releaseOutcome = if (release) LeLinkRelease.release(context, hint.device) else "-"
            val extra = JSONObject().put("connectMs", outcome.third).put("release", releaseOutcome)
                .put("previousRelease", previousRelease).put("sinceLastMs", sinceLastMs)
                .put("adapterOn", runCatching { BluetoothStream.adapter(context).isEnabled }.getOrDefault(false))
            previousRelease = releaseOutcome
            var completed = outcome.first == "SUCCESS"
            if (!completed && !fail) {
                val rescanStart = SystemClock.elapsedRealtime()
                val fresh = withTimeoutOrNull(rescanMs) {
                    LabPurpose.scan(context, LabPurpose.ENDURANCE).first { it.token.contentEquals(token) }
                }
                extra.put("rescanFound", fresh != null).put("rescanMs", SystemClock.elapsedRealtime() - rescanStart)
                if (fresh != null) {
                    extra.put("sameAddress", fresh.device.address == hint.device.address).put("samePsm", fresh.psm == hint.psm)
                    hint = fresh
                }
                if (recover && fresh != null) {
                    delay(gapMs)
                    val retry = cycle(context, hint.device, hint.psm, holdMs)
                    lastClosedAt = SystemClock.elapsedRealtime()
                    val retryRelease = if (release) LeLinkRelease.release(context, hint.device) else "-"
                    previousRelease = retryRelease
                    extra.put("retry", retry.first).put("retryConnectMs", retry.third).put("retryRelease", retryRelease)
                    completed = retry.first == "SUCCESS"
                }
            }
            emit(event("client", cycle, outcome.first, outcome.second, extra.put("completed", completed)))
            if (outcome.first == "SUCCESS") successes++
            consecutive = if (completed || fail) 0 else consecutive + 1
            if (consecutive >= 3) { emit(event("client", cycle, "STOPPED_3_CONSECUTIVE", 0)); break }
            delay(gapMs)
        }
        emit(event("client", -1, "DONE", 0, JSONObject().put("successes", successes)))
        return successes
    }

    /** One cycle: (result, total ms, connect ms). Blocking connect on its own thread, bounded to 10 s. */
    private fun cycle(context: Context, device: BluetoothDevice, psm: Int, holdMs: Long): Triple<String, Long, Long> {
        val start = SystemClock.elapsedRealtime()
        val socket = BluetoothStream.socket(device, BluetoothChannel.L2CAP_LE, psm)
        val connected = CompletableFuture<Throwable?>()
        thread(name = "endure-dial", isDaemon = true) { connected.complete(runCatching { socket.connect() }.exceptionOrNull()) }
        val failure = runCatching { connected.get(10_000, TimeUnit.MILLISECONDS) }.getOrElse { java.util.concurrent.TimeoutException() }
        val connectMs = SystemClock.elapsedRealtime() - start
        val result = if (failure != null) failure.javaClass.simpleName else runCatching {
            val payload = ByteArray(64).also(Random()::nextBytes)
            socket.outputStream.write(payload)
            socket.outputStream.flush()
            val echo = ByteArray(64).also { DataInputStream(socket.inputStream).readFully(it) }
            check(echo.contentEquals(payload))
            Thread.sleep(holdMs)
        }.exceptionOrNull()?.javaClass?.simpleName ?: "SUCCESS"
        runCatching { socket.close() }
        return Triple(result, SystemClock.elapsedRealtime() - start, connectMs)
    }
}
