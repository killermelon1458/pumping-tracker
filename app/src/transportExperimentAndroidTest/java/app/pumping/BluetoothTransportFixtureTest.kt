package app.pumping

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.RouteKind
import app.pumping.sync.transport.bt.BleAdvertiser
import app.pumping.sync.transport.bt.BleHint
import app.pumping.sync.transport.bt.BleRendezvous
import app.pumping.sync.transport.bt.BluetoothCapabilities
import app.pumping.sync.transport.bt.BluetoothChannel
import app.pumping.sync.transport.bt.BluetoothRoute
import app.pumping.sync.transport.bt.BluetoothStreamServer
import app.pumping.sync.transport.bt.BtMetric
import app.pumping.sync.transport.bt.BtProbe
import app.pumping.sync.transport.bt.LinkTuning
import app.pumping.sync.transport.bt.TrialStats
import app.pumping.sync.transport.bt.bleScan
import app.pumping.sync.transport.bt.measured
import app.pumping.sync.transport.bt.reasonName
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Two-device Bluetooth fixture, driven over USB by tools/experiments/bt_transport_trials.py.
 * USB carries commands and printed results only. All payloads cross the Bluetooth radio.
 * Raw modes send random synthetic bytes; secure modes send isolated synthetic preview records.
 */
class BluetoothTransportFixtureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()

    private fun emit(tag: String, value: JSONObject) = instrumentation.sendStatus(2, Bundle().apply {
        putString("stream", "\n$tag ${value}\n")
    })
    private fun arg(name: String, default: String) = args.getString(name) ?: default
    private val channel = if (arg("bt-channel", "l2cap") == "rfcomm") BluetoothChannel.RFCOMM else BluetoothChannel.L2CAP_LE
    private val tuning = when (arg("bt-tune", "none")) {
        "high" -> LinkTuning.HIGH
        "high2m" -> LinkTuning.HIGH_2M
        else -> LinkTuning.NONE
    }
    private fun metric(m: BtMetric) = emit("BT_METRIC", JSONObject().put("phase", m.phase).put("result", m.result)
        .put("ms", m.durationMs).put("sent", m.sentBytes).put("received", m.receivedBytes)
        .put("tx", m.txPacket ?: JSONObject.NULL).put("rx", m.rxPacket ?: JSONObject.NULL))

    @Test fun fixture() = runBlocking<Unit> {
        val mode = args.getString("bt-mode")
        assumeTrue(mode != null)
        val caps = BluetoothCapabilities.probe(context)
        emit("BT_CAPS", JSONObject().put("report", caps.report()))
        if (mode == "caps") return@runBlocking
        check(caps.l2capBlocker() == null || channel == BluetoothChannel.RFCOMM) { "L2CAP blocked: ${caps.l2capBlocker()}" }
        when (mode) {
            "server" -> host { BtProbe.reply(it) }
            "client" -> client()
            "secure-host" -> {
                val outcomes = java.util.concurrent.ConcurrentHashMap<String, Int>()
                SecurePreview.open(context, arg("bt-slot", "bt"), { event ->
                    if (event.operation == app.pumping.observability.Observation.SECURE_ACCEPTANCE ||
                        event.operation == app.pumping.observability.Observation.PREVIEW_AUTHENTICATE) {
                        outcomes.merge("${event.operation.name}:${event.result.name}", 1, Int::plus)
                    }
                }).use { preview ->
                // Stops only on the harness signal or the time bound, never on a record count, so that
                // groups still in flight after the last pump session are delivered.
                host { envelope ->
                    runBlocking { preview.receive(envelope) }
                }
                emit("BT_SECURE_HOST", JSONObject().put("counts", runBlocking { preview.counts() })
                    .put("outcomes", JSONObject(outcomes.toMap())))
            }
            }
            "secure-send" -> secureSend()
            "seed" -> SecurePreview.open(context, arg("bt-slot", "bt"), {}).use { preview ->
                repeat(arg("bt-records", "1").toInt()) { preview.seed() }
                if (arg("bt-feeding", "false").toBoolean()) preview.seedFeedingAndStash()
                emit("BT_SEED", JSONObject().put("counts", preview.counts())
                    .put("pending", preview.pending(preview.activeRelationship()).size))
            }
            "open-sync" -> {
                val transports = arg("bt-transports", "l2cap")
                val result = app.pumping.sync.transport.session.OpenSyncInitiator(context, arg("bt-slot", "bt"),
                    "l2cap" in transports, "lan" in transports, arg("bt-timeout", "30000").toLong()).run()
                emit("BT_OPEN_SYNC", result)
            }
            "session-client" -> sessionClient()
            "flood" -> flood()
            "endure-host" -> endureHost()
            "endure-client" -> endureClient()
            "battery-start" -> emit("BT_BATTERY", JSONObject().put("config", app.pumping.sync.transport.session.BatteryLab.start(
                context, arg("bt-profile", "idle"), args.getString("bt-slot"), arg("bt-interval-min", "30").toLong(),
                arg("bt-hours", "8").toDouble(), arg("bt-seed-every", "3").toInt())))
            "battery-stop" -> {
                app.pumping.sync.transport.session.BatteryLab.stop(context)
                emit("BT_BATTERY", JSONObject().put("stopped", true))
            }
            "wake-send" -> wakeSend()
            "secure-verify" -> SecurePreview.open(context, arg("bt-slot", "bt"), {}).use { preview ->
                emit("BT_SECURE_VERIFY", JSONObject().put("counts", preview.counts())
                    .put("pending", preview.pending(preview.activeRelationship()).size))
            }
            else -> error("Unknown bt-mode")
        }
    }

    /** Hosts until the duration ends, the expected count of probe exchanges completes, or [stopWhen] holds. */
    private suspend fun host(stopWhen: () -> Boolean = { false }, reply: (ByteArray) -> ByteArray) {
        val seconds = arg("bt-seconds", "120").toLong()
        val expect = arg("bt-expect-exchanges", "0").toInt()
        // The harness ends hosting by creating this file over run-as; killing adb would not stop the test.
        val stop = java.io.File(context.filesDir, "bt-stop").apply { delete() }
        BluetoothStreamServer(context, channel, metric = ::metric, reply = reply).use { server ->
            BleAdvertiser(context).use { advertiser ->
                if (channel == BluetoothChannel.L2CAP_LE) advertiser.start(server.psm, BleRendezvous.newToken(),
                    lowLatency = arg("bt-adv", "lowlatency") == "lowlatency")
                emit("BT_READY", JSONObject().put("channel", channel.name))
                val deadline = SystemClock.elapsedRealtime() + seconds * 1_000
                while (SystemClock.elapsedRealtime() < deadline) {
                    if (expect > 0 && server.exchanges.get() >= expect) break
                    if (stopWhen()) break
                    if (stop.exists()) break
                    delay(200)
                }
                // Let the final reply flush before closing sessions.
                delay(1_000)
                emit("BT_SERVER", JSONObject().put("exchanges", server.exchanges.get()))
            }
        }
    }

    private suspend fun discover(): BleHint {
        val start = SystemClock.elapsedRealtime()
        val hint = withTimeout(arg("bt-scan-ms", "20000").toLong()) {
            bleScan(context, lowLatency = arg("bt-scan", "lowlatency") == "lowlatency").first()
        }
        emit("BT_DISCOVERY", JSONObject().put("ms", hint.seenElapsedMs - start).put("rssi", hint.rssi))
        return hint
    }

    private suspend fun client() {
        // Discovery trials are spaced to respect Android's limit of five scan starts per 30 seconds.
        val discoveryTrials = arg("bt-discovery-trials", "1").toInt()
        val discovery = mutableListOf<Long>()
        var failures = 0
        var hint: BleHint? = null
        repeat(discoveryTrials) { i ->
            if (i > 0) delay(7_000)
            val start = SystemClock.elapsedRealtime()
            try {
                hint = discover()
                discovery += hint!!.seenElapsedMs - start
            } catch (failure: Exception) {
                failures++
                emit("BT_DISCOVERY", JSONObject().put("failure", failure.reasonName()))
            }
        }
        emit("BT_STATS", JSONObject().put("metric", "discovery").put("stats", TrialStats.of(discovery, failures).toString()))
        val found = requireNotNull(hint) { "No rendezvous hint" }

        val connectTrials = arg("bt-connect-trials", "0").toInt()
        val connects = mutableListOf<Long>()
        var connectFailures = 0
        repeat(connectTrials) {
            BluetoothRoute(context, found.device, channel, found.psm, tuning = tuning, metric = ::metric).use { route ->
                val start = SystemClock.elapsedRealtime()
                val ok = runCatching { route.connect() }.isSuccess && route.measured(64, echo = true).ok
                if (ok) connects += SystemClock.elapsedRealtime() - start else connectFailures++
            }
            delay(arg("bt-connect-gap-ms", "500").toLong())
        }
        if (connectTrials > 0) emit("BT_STATS", JSONObject().put("metric", "connect+first-exchange")
            .put("stats", TrialStats.of(connects, connectFailures).toString()))

        val sizes = arg("bt-sizes", "").split(',').filter { it.isNotBlank() }.map { it.toInt() }
        val reps = arg("bt-reps", "5").toInt()
        val echo = arg("bt-echo", "true").toBoolean()
        if (sizes.isEmpty()) return
        BluetoothRoute(context, found.device, channel, found.psm, tuning = tuning, metric = ::metric).use { route ->
            for (size in sizes) {
                val samples = (1..reps).map { route.measured(size, echo) }
                samples.forEach {
                    emit("BT_SAMPLE", JSONObject().put("size", size).put("echo", echo).put("ms", it.ms)
                        .put("ok", it.ok).put("failure", it.failure ?: JSONObject.NULL))
                }
                val ok = samples.filter { it.ok }
                val rates = ok.mapNotNull { it.kibPerSecond }.sorted()
                emit("BT_STATS", JSONObject().put("metric", "exchange").put("size", size).put("echo", echo)
                    .put("stats", TrialStats.of(ok.map { it.ms }, samples.size - ok.size).toString())
                    .put("medianKiBps", rates.getOrNull(rates.size / 2) ?: JSONObject.NULL))
            }
        }
    }

    /**
     * Sender side of wake-then-sync: commit synthetic records, advertise a wake beacon, wait for the
     * woken receiver's listener hint, then push the records with authenticated receipts.
     */
    private suspend fun wakeSend() = SecurePreview.open(context, arg("bt-slot", "bt"), {}).use { preview ->
        repeat(arg("bt-records", "1").toInt()) { preview.seed() }
        val peer = preview.activeRelationship()
        val start = SystemClock.elapsedRealtime()
        val hint = BleAdvertiser(context).use { beacon ->
            beacon.start(0, BleRendezvous.newToken())
            withTimeout(arg("bt-wake-ms", "30000").toLong()) {
                bleScan(context).first()
            }
        }
        emit("BT_WAKE_SYNC", JSONObject().put("phase", "listener-found").put("ms", hint.seenElapsedMs - start))
        BluetoothRoute(context, hint.device, channel, hint.psm, tuning = tuning, metric = ::metric).use { bt ->
            val route = object : OpaqueRoute {
                override val kind = RouteKind.WIFI_DIRECT // fixture-only placeholder; see secureSend
                override suspend fun exchange(message: ByteArray) = bt.exchange(message, replyBudget = 4_096)
            }
            preview.probe(peer, route)
            preview.pending(peer).forEach { preview.send(peer, it, route) }
        }
        emit("BT_WAKE_SYNC", JSONObject().put("phase", "done").put("pending", preview.pending(peer).size)
            .put("beaconToLastReceiptMs", SystemClock.elapsedRealtime() - start))
        check(preview.pending(peer).isEmpty())
    }

    /**
     * Foreground responder baseline: an already-running app (no PendingIntent wake) finds the initiator's
     * request by an ordinary scan (or uses the stored LAN route) and runs the same bidirectional session.
     */
    private suspend fun sessionClient() = SecurePreview.open(context, arg("bt-slot", "bt"), {}).use { preview ->
        val peer = preview.activeRelationship()
        val start = SystemClock.elapsedRealtime()
        val out = JSONObject()
        val transport = arg("bt-transports", "l2cap")
        val summary = if (transport == "lan") {
            val host = arg("bt-lan-host", "")
            app.pumping.sync.transport.OpaqueSocketTransport(deadlineMillis = 4_000).use { socket ->
                val route = socket.route(RouteKind.IP, host, app.pumping.sync.transport.session.OpenSyncInitiator.LAN_PORT)
                // Poll the initiator's listener until it opens; each attempt is one TCP connection.
                withTimeout(arg("bt-wake-ms", "30000").toLong()) {
                    while (true) {
                        try {
                            return@withTimeout app.pumping.sync.transport.session.SyncSessionClient.run(preview, peer,
                                RouteKind.IP) { route.exchange(it) }
                        } catch (failure: Exception) {
                            if (failure is kotlinx.coroutines.CancellationException) throw failure
                            delay(250)
                        }
                    }
                    @Suppress("UNREACHABLE_CODE") error("unreachable")
                }
            }
        } else {
            emit("BT_READY", JSONObject().put("scanning", true))
            val hint = withTimeout(arg("bt-wake-ms", "30000").toLong()) { bleScan(context).first() }
            out.put("discoveredMs", hint.seenElapsedMs - start)
            BluetoothRoute(context, hint.device, channel, hint.psm, connectMillis = 8_000, metric = ::metric).use { bt ->
                app.pumping.sync.transport.session.SyncSessionClient.run(preview, peer, RouteKind.WIFI_DIRECT) {
                    bt.exchange(it, replyBudget = 4_096)
                }
            }
        }
        emit("BT_SESSION_CLIENT", out.put("pushed", summary.pushed).put("pulled", summary.pulled)
            .put("probeMs", summary.probeMs).put("sessionMs", summary.totalMs)
            .put("clientTotalMs", SystemClock.elapsedRealtime() - start).put("counts", preview.counts())
            .put("pending", preview.pending(peer).size))
    }

    /**
     * Synthetic hostile advertiser: no relationship with the target. It cycles version-2 sync requests
     * (fresh tokens, or one replayed token) every bt-flood-ms for bt-seconds, behind a listener that
     * answers with random bytes, so that every woken session fails authentication.
     */
    private suspend fun flood() {
        val replay = arg("bt-flood", "random") == "replay"
        val period = arg("bt-flood-ms", "2000").toLong()
        val seconds = arg("bt-seconds", "60").toLong()
        val random = java.security.SecureRandom()
        val fixed = BleRendezvous.newToken()
        var cycles = 0
        BluetoothStreamServer(context, channel, idleMillis = 5_000, reply = { ByteArray(64).also(random::nextBytes) }).use { server ->
            val end = SystemClock.elapsedRealtime() + seconds * 1_000
            while (SystemClock.elapsedRealtime() < end) {
                BleAdvertiser(context).use { advertiser ->
                    advertiser.start(server.psm, if (replay) fixed else BleRendezvous.newToken(), true, BleRendezvous.FLAG_L2CAP)
                    cycles++
                    delay(period)
                }
                delay(200)
            }
            emit("BT_FLOOD", JSONObject().put("cycles", cycles).put("replay", replay).put("exchanges", server.exchanges.get()))
        }
    }

    /** Authenticated E2EE delivery of isolated synthetic preview records over BLE L2CAP. */
    private suspend fun secureSend() = SecurePreview.open(context, arg("bt-slot", "bt"), {}).use { preview ->
        val records = arg("bt-records", "1").toInt()
        repeat(records) { preview.seed() }
        if (arg("bt-feeding", "false").toBoolean()) preview.seedFeedingAndStash()
        val committed = SystemClock.elapsedRealtime()
        val peer = preview.activeRelationship()
        val hint = discover()
        BluetoothRoute(context, hint.device, channel, hint.psm, tuning = tuning, metric = ::metric).use { bt ->
            // Fixture-only adapter pending a reviewed RouteKind.BLUETOOTH. SecurePreview records no path
            // from route.kind, so this placeholder never reaches connection analytics.
            val route = object : OpaqueRoute {
                override val kind = RouteKind.WIFI_DIRECT
                override suspend fun exchange(message: ByteArray) = bt.exchange(message, replyBudget = 4_096)
            }
            val probing = SystemClock.elapsedRealtime()
            preview.probe(peer, route)
            emit("BT_SECURE", JSONObject().put("phase", "probe").put("ms", SystemClock.elapsedRealtime() - probing))
            val interrupt = arg("bt-interrupt", "false").toBoolean()
            preview.pending(peer).forEachIndexed { index, group ->
                val size = preview.prepare(peer, group).size
                if (interrupt && index == 0) {
                    // Cancel mid-exchange. The receiver may already have applied it, so the retry exercises
                    // exact-ciphertext retransmission and the duplicate-receipt path.
                    val cut = withTimeoutOrNull(arg("bt-interrupt-ms", "40").toLong()) { preview.send(peer, group, route) }
                    emit("BT_SECURE", JSONObject().put("phase", "interrupted").put("completed", cut != null))
                }
                val sending = SystemClock.elapsedRealtime()
                preview.send(peer, group, route)
                emit("BT_SECURE", JSONObject().put("phase", "receipt").put("envelope", size)
                    .put("ms", SystemClock.elapsedRealtime() - sending))
            }
            emit("BT_SECURE", JSONObject().put("phase", "done").put("pending", preview.pending(peer).size)
                .put("commitToLastReceiptMs", SystemClock.elapsedRealtime() - committed))
            check(preview.pending(peer).isEmpty())
        }
    }

    // ---- Endurance (cycle 3): minimal sequential L2CAP sockets with resource accounting. ----

    /** Open descriptors of this process, and how many of them are sockets. */
    private fun fdCounts(): Pair<Int, Int> {
        val entries = java.io.File("/proc/self/fd").listFiles() ?: return -1 to -1
        val sockets = entries.count { runCatching { java.nio.file.Files.readSymbolicLink(it.toPath()).toString().startsWith("socket:") }.getOrDefault(false) }
        return entries.size to sockets
    }

    private fun endureEmit(side: String, cycle: Int, result: String, ms: Long, extra: JSONObject = JSONObject()) {
        val (fds, sockets) = fdCounts()
        emit("BT_ENDURE", extra.put("side", side).put("cycle", cycle).put("result", result).put("ms", ms)
            .put("fds", fds).put("socketFds", sockets))
    }

    /**
     * Accepts sequential L2CAP connections on a bare BluetoothServerSocket. Per connection: read 64 bytes,
     * reply 64 bytes, then either read to end of stream before closing (bt-close=eof, our transport's
     * behaviour) or close immediately after the reply (bt-close=early).
     */
    private suspend fun endureHost() {
        val adapter = app.pumping.sync.transport.bt.BluetoothStream.adapter(context)
        val count = arg("bt-cycles", "10").toInt()
        val closePolicy = arg("bt-close", "eof")
        val stop = java.io.File(context.filesDir, "bt-stop").apply { delete() }
        val server = app.pumping.sync.transport.bt.BluetoothStream.listen(adapter, BluetoothChannel.L2CAP_LE)
        endureEmit("host", 0, "LISTENING", 0)
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val acceptor = kotlin.concurrent.thread(name = "endure-accept", isDaemon = true) {
            var cycle = 0
            try {
                while (!done.get() && cycle < count) {
                    val socket = server.accept()
                    cycle++
                    val start = SystemClock.elapsedRealtime()
                    val result = runCatching {
                        val input = java.io.DataInputStream(socket.inputStream)
                        val request = ByteArray(64).also { input.readFully(it) }
                        socket.outputStream.write(request)
                        socket.outputStream.flush()
                        if (closePolicy == "eof") { while (input.read() >= 0) Unit } else Thread.sleep(300)
                    }.exceptionOrNull()?.javaClass?.simpleName ?: "SUCCESS"
                    runCatching { socket.close() }
                    Thread.sleep(200)
                    endureEmit("host", cycle, result, SystemClock.elapsedRealtime() - start, JSONObject().put("close", closePolicy))
                }
            } catch (_: java.io.IOException) {
            }
        }
        BleAdvertiser(context).use { advertiser ->
            advertiser.start(server.psm, BleRendezvous.newToken(), lowLatency = true)
            emit("BT_READY", JSONObject().put("channel", "L2CAP_LE"))
            val deadline = SystemClock.elapsedRealtime() + arg("bt-seconds", "300").toLong() * 1_000
            while (SystemClock.elapsedRealtime() < deadline && acceptor.isAlive && !stop.exists()) delay(200)
        }
        done.set(true)
        runCatching { server.close() }
        acceptor.join(2_000)
        delay(500)
        endureEmit("host", -1, "CLOSED", 0)
    }

    /**
     * Sequential cycles against the discovered host: connect, exchange 64 bytes, hold, close, pause.
     * bt-fail=true dials a PSM nobody listens on instead (failed-connection accounting). Stops after three
     * consecutive unexpected failures so a degraded stack is not stressed further.
     */
    private suspend fun endureClient() {
        val hint = discover()
        val count = arg("bt-cycles", "10").toInt()
        val fail = arg("bt-fail", "false") == "true"
        val psm = if (fail) arg("bt-fail-psm", "253").toInt() else hint.psm
        val gap = arg("bt-gap-ms", "1500").toLong()
        var consecutive = 0
        endureEmit("client", 0, "START", 0, JSONObject().put("fail", fail))
        for (cycle in 1..count) {
            val start = SystemClock.elapsedRealtime()
            val socket = app.pumping.sync.transport.bt.BluetoothStream.socket(hint.device, BluetoothChannel.L2CAP_LE, psm)
            val connected = java.util.concurrent.CompletableFuture<Throwable?>()
            kotlin.concurrent.thread(name = "endure-dial", isDaemon = true) {
                connected.complete(runCatching { socket.connect() }.exceptionOrNull())
            }
            val failure = runCatching { connected.get(10_000, java.util.concurrent.TimeUnit.MILLISECONDS) }
                .getOrElse { java.util.concurrent.TimeoutException() }
            val connectMs = SystemClock.elapsedRealtime() - start
            val result = if (failure != null) {
                runCatching { socket.close() }
                failure.javaClass.simpleName
            } else runCatching {
                val payload = ByteArray(64).also(java.util.Random()::nextBytes)
                socket.outputStream.write(payload)
                socket.outputStream.flush()
                val echo = ByteArray(64).also { java.io.DataInputStream(socket.inputStream).readFully(it) }
                check(echo.contentEquals(payload))
                Thread.sleep(arg("bt-hold-ms", "200").toLong())
            }.exceptionOrNull()?.javaClass?.simpleName ?: "SUCCESS"
            runCatching { socket.close() }
            val release = if (arg("bt-release", "none") == "gatt") releaseLink(hint.device) else "-"
            endureEmit("client", cycle, result, SystemClock.elapsedRealtime() - start, JSONObject().put("connectMs", connectMs).put("release", release))
            consecutive = if (result == "SUCCESS" || fail) 0 else consecutive + 1
            if (consecutive >= 3) { endureEmit("client", cycle, "STOPPED_3_CONSECUTIVE", 0); break }
            delay(gap)
        }
        delay(500)
        endureEmit("client", -1, "DONE", 0)
    }

    /**
     * Candidate mitigation for LE links that outlive their L2CAP channels: attach a GATT client to the same
     * peer and disconnect it. When no other client uses the link, the stack then drops it instead of keeping
     * it indefinitely. Public API only; scoped to this session's peer.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun releaseLink(device: android.bluetooth.BluetoothDevice): String {
        val connected = java.util.concurrent.CountDownLatch(1)
        val disconnected = java.util.concurrent.CountDownLatch(1)
        val callback = object : android.bluetooth.BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: android.bluetooth.BluetoothGatt, status: Int, newState: Int) {
                if (newState == android.bluetooth.BluetoothProfile.STATE_CONNECTED) connected.countDown()
                if (newState == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) { connected.countDown(); disconnected.countDown() }
            }
        }
        val start = SystemClock.elapsedRealtime()
        val gatt = device.connectGatt(context, false, callback, android.bluetooth.BluetoothDevice.TRANSPORT_LE) ?: return "NO_GATT"
        val attached = connected.await(3, java.util.concurrent.TimeUnit.SECONDS)
        gatt.disconnect()
        val released = disconnected.await(3, java.util.concurrent.TimeUnit.SECONDS)
        gatt.close()
        return (if (attached) "attached" else "noattach") + "/" + (if (released) "released" else "noevent") + "@" + (SystemClock.elapsedRealtime() - start)
    }
}
