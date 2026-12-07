package app.pumping.sync.transport.bt

import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.transport.OpaqueSocketTransport
import app.pumping.sync.transport.RouteKind
import app.pumping.sync.transport.session.Interrupt
import app.pumping.sync.transport.session.SyncSessionClient
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * Research only: an OS-owned filtered BLE scan delivers matches to [BleWakeReceiver] through a
 * PendingIntent, so a match can start the app process after ordinary process death. A match is an
 * untrusted hint. The receiver passes it through [WakeGate] before any database, key or radio work.
 *
 * Configuration is a small JSON file (`wake-config.json`): the isolated synthetic slot, `enabled`, an
 * optional one-shot test `interrupt`, and an optional transport preference. Disabling clears `enabled`
 * first, so a delivery already queued in the platform is rejected, and then stops and cancels the scan.
 */
internal object BleWake {
    /** Safety net only; WakeGate is the real bound. */
    const val MAX_WAKES = 500
    private const val REQUEST = 4711
    const val ACTION = "app.pumping.sync.transport.bt.BLE_WAKE"
    const val SESSION_BUDGET_MS = 20_000L
    /** A background broadcast is an ANR after 60 s; goAsync() work must finish well before that. */
    const val MAX_BUDGET_MS = 50_000L
    /** Legacy beacon-and-serve research path (version-1 beacon). */
    const val SERVE_WINDOW_MS = 25_000L
    const val QUIET_MS = 4_000L

    fun log(context: Context) = File(context.noBackupFilesDir, "ble-wake.log")
    fun configFile(context: Context) = File(context.noBackupFilesDir, "wake-config.json")
    private fun gateFile(context: Context) = File(context.noBackupFilesDir, "wake-gate.json")

    @Synchronized fun append(context: Context, line: String) {
        val log = log(context)
        val count = if (log.exists()) log.readLines().size else 0
        if (count < 4 * MAX_WAKES) log.appendText("${System.currentTimeMillis()} ${SystemClock.elapsedRealtime()} $line\n")
    }

    fun config(context: Context): JSONObject? =
        configFile(context).takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }

    @Synchronized fun writeConfig(context: Context, config: JSONObject) {
        val file = configFile(context)
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(config.toString())
        check(temp.renameTo(file))
    }

    @Synchronized fun gate(context: Context): WakeGate = WakeGate.decode(gateFile(context).takeIf { it.exists() }?.readText())
    @Synchronized fun saveGate(context: Context, gate: WakeGate) = gateFile(context).writeText(gate.encode())

    private fun intent(context: Context, create: Boolean): PendingIntent? {
        val flags = (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE) or
            // The platform must fill in the scan results, so the PendingIntent is mutable. Explicit target.
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, REQUEST, Intent(context, BleWakeReceiver::class.java).setAction(ACTION), flags)
    }

    /** Returns the platform status code: 0 on success, -1 without a scanner. Clears the log when [freshLog]. */
    fun register(context: Context, lowPower: Boolean = true, freshLog: Boolean = true): Int {
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return -1
        // Version-2 requests only. The legacy version-1 beacon (UUID + scan response) is no longer matched.
        val filter = BleRendezvous.requestFilter()
        val settings = ScanSettings.Builder()
            .setScanMode(if (lowPower) ScanSettings.SCAN_MODE_LOW_POWER else ScanSettings.SCAN_MODE_BALANCED)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_FIRST_MATCH)
            .build()
        if (freshLog) log(context).delete()
        return scanner.startScan(listOf(filter), settings, intent(context, create = true)!!)
    }

    /** Enables wake assistance for [slot] and registers the scan. */
    fun enable(context: Context, slot: String, extra: JSONObject = JSONObject(), lowPower: Boolean = true): Int {
        writeConfig(context, JSONObject(extra.toString()).put("slot", slot).put("enabled", true))
        gateFile(context).delete()
        BleWakeJobService.scheduleMaintenance(context)
        return register(context, lowPower)
    }

    /** Disable first (rejects queued deliveries), then stop and cancel the platform registration. */
    fun disable(context: Context) {
        config(context)?.let { writeConfig(context, it.put("enabled", false)) }
        BleWakeJobService.cancelMaintenance(context)
        unregister(context)
    }

    /**
     * Re-registers an enabled scan. Measured (Tab S6, API 32): turning Bluetooth off and on silently drops the
     * PendingIntent scan, and Android does not deliver the adapter-state broadcast to a manifest receiver in the
     * background (it is not an implicit-broadcast exception). So the registration is refreshed when the app opens
     * and by an hourly maintenance job. Stop-then-start keeps exactly one registration. Returns the status, or
     * null when wake assistance is disabled.
     */
    fun refresh(context: Context, reason: String): Int? {
        if (config(context)?.optBoolean("enabled") != true) return null
        intent(context, create = false)?.let { pending ->
            runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(pending) }
        }
        val status = runCatching { register(context, freshLog = false) }.getOrElse { -2 }
        append(context, "refresh reason=$reason status=$status")
        return status
    }

    fun unregister(context: Context) {
        val pending = intent(context, create = false) ?: return
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(pending) }
        pending.cancel()
    }
}

class BleWakeReceiver : BroadcastReceiver() {
    companion object {
        private val busy = AtomicBoolean()
        private val busySince = java.util.concurrent.atomic.AtomicLong()
        private const val L2CAP_ATTEMPTS = 3
        /**
         * A session holds [busy] for at most its budget. Longer means a scheduled job never started (for example a
         * network-constrained job with no network); without this bound every later wake in the process is BUSY.
         */
        internal const val STALE_BUSY_MS = BleWake.MAX_BUDGET_MS + 30_000L

        /** A scheduled job that cannot run its session clears the single-session flag itself. */
        internal fun releaseBusy() = busy.set(false)

        private fun claimBusy(now: Long): Boolean = busy.compareAndSet(false, true).also { if (it) busySince.set(now) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val received = SystemClock.elapsedRealtime()
        val results: List<ScanResult> = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java).orEmpty()
        else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra<ScanResult>(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT).orEmpty()
        val adverts = results.mapNotNull { r -> BleRendezvous.parse(r.scanRecord?.getServiceData(BleRendezvous.SERVICE))?.let { r to it } }
        val request = adverts.firstOrNull { it.second.version == 2 }
        val beacon = adverts.firstOrNull { it.second.version == 1 && it.second.psm == 0 }
        val log = BleWake.log(context)
        val count = if (log.exists()) log.readLines().count { it.contains(" wake ") } else 0
        val power = context.getSystemService(PowerManager::class.java)
        // Wall clock is recorded only to compare with the initiator's advertising start time.
        BleWake.append(context, "wake results=${results.size} requests=${if (request != null) 1 else 0} " +
            "beacons=${if (beacon != null) 1 else 0} error=${intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0)} " +
            "interactive=${power.isInteractive} idle=${power.isDeviceIdleMode} " +
            "sinceProcessStartMs=${received - Process.getStartElapsedRealtime()}")
        if (count + 1 >= BleWake.MAX_WAKES) BleWake.unregister(context)
        val config = BleWake.config(context)
        val enabled = config?.optBoolean("enabled") == true
        val slot = config?.optString("slot")?.takeIf { it.isNotBlank() }
        val chosen = request ?: beacon ?: return
        if (busy.get() && received - busySince.get() > STALE_BUSY_MS) {
            BleWakeJobService.cancel(context)
            BleWake.append(context, "stale session flag cleared heldMs=${received - busySince.get()} (scheduled job never ran)")
            busy.set(false)
        }
        var expeditedAllowed = true
        val decision = synchronized(BleWake) {
            val gate = BleWake.gate(context)
            expeditedAllowed = gate.expeditedAllowed(System.currentTimeMillis())
            gate.decide(enabled && slot != null, chosen.second.tokenHex, System.currentTimeMillis(), busy.get())
                .also { BleWake.saveGate(context, gate) }
        }
        BleWake.append(context, "gate decision=$decision cpuMs=${Process.getElapsedCpuTime()} " +
            "handledMs=${SystemClock.elapsedRealtime() - received} cpuset=${cpuset()}")
        if (decision != WakeGate.Decision.ACCEPT || !claimBusy(received)) return
        val app = context.applicationContext
        // Cycle 3: optionally hand the session to a JobScheduler job instead of running it in this broadcast.
        val requested = config!!.optString("exec", "broadcast")
        // Quota protection: after repeated failed sessions (possibly forged requests), keep expedited quota for later.
        val exec = if (requested != "broadcast" && !expeditedAllowed) "broadcast" else requested
        if (exec != requested) BleWake.append(context, "quota protection: $requested -> broadcast after repeated failed sessions")
        if (request != null && exec != "broadcast") {
            val scheduled = BleWakeJobService.schedule(app, exec, slot!!, config, request.first.device, request.second, received)
            BleWake.append(context, "job scheduled exec=$exec result=$scheduled handledMs=${SystemClock.elapsedRealtime() - received}")
            if (scheduled == android.app.job.JobScheduler.RESULT_SUCCESS) return
            // Not scheduled (for example, no expedited quota): fall back to the broadcast window.
        }
        val pending = goAsync()
        if (request != null) connectBack(app, slot!!, config, request.first.device, request.second, received, "broadcast") { pending.finish() }
        else serve(app, slot!!, pending, received)
    }

    /**
     * Version-2 request: connect back to the initiator and run one bidirectional session. LAN is tried first
     * when the request offers it and a stored pairing route exists; otherwise, or on failure, L2CAP is used.
     * The broadcast's goAsync() bounds the work; nothing outlives SESSION_BUDGET_MS.
     */
    internal fun connectBack(
        context: Context, slot: String, config: JSONObject, device: android.bluetooth.BluetoothDevice, advert: BleRendezvous.Advert,
        received: Long, executor: String, finish: () -> Unit,
    ) = CoroutineScope(Dispatchers.IO).launch {
        var outcome = "SUCCESS"
        var transport = "none"
        var detail = ""
        val failures: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        val interrupt = runCatching { Interrupt.valueOf(config.optString("interrupt", "NONE")) }.getOrDefault(Interrupt.NONE)
        if (interrupt != Interrupt.NONE) BleWake.writeConfig(context, JSONObject(config.toString()).put("interrupt", "NONE"))
        val prefer = config.optString("prefer", "auto")
        var linkKind = "-"
        var linkMs = -1L
        var openedMs = -1L
        var lanDetail: String? = null
        val reverse = config.optBoolean("reverse", true)
        val forwardOff = config.optString("link") == "reverse"
        var offer: ReverseOffer? = null
        try {
            withTimeout(config.optLong("budgetMs", BleWake.SESSION_BUDGET_MS).coerceIn(5_000, BleWake.MAX_BUDGET_MS)) {
                // The offer starts before the slot opens so the initiator's dial overlaps our cold start.
                if (advert.l2cap && reverse && prefer != "lan") offer = runCatching {
                    ReverseOffer(context, advert.token).also { it.start() }
                }.onFailure { failures += "offer:" + (it as? Exception)?.reasonName() }.getOrNull()
                val profile = if (config.optBoolean("profileOpen")) profileOpen(context, slot) else ""
                SecurePreview.open(context, slot, {}).use { preview ->
                    val peer = preview.activeRelationship()
                    val opened = SystemClock.elapsedRealtime() - received
                    openedMs = opened
                    if (profile.isNotEmpty()) detail = profile
                    var summary: app.pumping.sync.transport.session.ClientSummary? = null
                    val lanFailure: String? = if (advert.lan && prefer != "l2cap") {
                        val card = preview.peerRoute(peer)
                        if (card == null || card.port == 0) "NO_ROUTE" else try {
                            OpaqueSocketTransport(deadlineMillis = 4_000).use { socket ->
                                var lastFailure: Exception? = null
                                for (address in card.addresses.take(2)) {
                                    val route = socket.route(RouteKind.IP, address, card.port)
                                    try {
                                        summary = SyncSessionClient.run(preview, peer, RouteKind.IP, interrupt) { route.exchange(it) }
                                        transport = "lan"
                                        break
                                    } catch (failure: Exception) {
                                        if (failure is kotlinx.coroutines.CancellationException) throw failure
                                        lastFailure = failure
                                    }
                                }
                                if (summary == null) throw lastFailure ?: IllegalStateException("no address")
                            }
                            null
                        } catch (failure: Exception) {
                            if (failure is kotlinx.coroutines.TimeoutCancellationException) throw failure
                            failure.reasonName() + ":" + failure.javaClass.simpleName
                        }
                    } else null
                    var attempts = 0
                    if (summary == null && advert.l2cap && prefer != "lan") {
                        // Bounded retries: LE connection establishment occasionally fails. A retried session is
                        // safe because pushes resend the stored ciphertext and pulls are receipted idempotently.
                        // Each attempt races our dial against the initiator dialling our reverse offer.
                        var last: Exception? = null
                        while (summary == null && attempts < L2CAP_ATTEMPTS) {
                            attempts++
                            try {
                                // The forward dial retries inside the race: a failed dial must not leave the
                                // race waiting only for a reverse connection that may never come.
                                raceLinks(context, device, forward = if (forwardOff) null else ({
                                    // Stagger: give the initiator's reverse dial a head start. Measured: the reverse
                                    // link won every race, and a forward dial cancelled mid-connect left a stuck LE
                                    // link in 2 of 10 sessions. Cancelled during this delay, no dial happens at all.
                                    if (offer != null && attempts == 1) delay(config.optLong("forwardDelayMs", 3_000L))
                                    var dialFailure: Exception? = null
                                    var route: BluetoothRoute? = null
                                    for (dial in 1..L2CAP_ATTEMPTS) {
                                        val candidate = BluetoothRoute(context, device, BluetoothChannel.L2CAP_LE, advert.psm, connectMillis = 8_000,
                                            releaseLinks = config.optBoolean("release", true),
                                            releaseLog = { BleWake.append(context, "link release $it") })
                                        try { candidate.connect(); route = candidate; break } catch (failure: Exception) {
                                            candidate.close()
                                            if (failure is kotlinx.coroutines.CancellationException) throw failure
                                            dialFailure = failure
                                            failures += "dial:" + failure.reasonName()
                                            delay(300)
                                        }
                                    }
                                    route ?: throw dialFailure!!
                                }), reverse = offer).use { link ->
                                    linkKind = link.kind
                                    linkMs = SystemClock.elapsedRealtime() - received
                                    summary = SyncSessionClient.run(preview, peer, RouteKind.WIFI_DIRECT /* placeholder */,
                                        if (attempts == 1) interrupt else Interrupt.NONE) { link.route.exchange(it, replyBudget = 4_096) }
                                }
                                transport = if (lanFailure != null) "l2cap-fallback" else "l2cap"
                            } catch (failure: Exception) {
                                if (failure is kotlinx.coroutines.CancellationException) throw failure
                                last = failure
                                failures += failure.reasonName() + ":" + failure.javaClass.simpleName
                                delay(300)
                            }
                        }
                        if (summary == null) throw last!!
                    }
                    lanDetail = lanFailure
                    val s = summary ?: throw IllegalStateException("no usable transport (lan=$lanFailure)")
                    detail = detail + (if (detail.isEmpty()) "" else " ") + "attempts=$attempts" +
                        (if (failures.isEmpty()) "" else " retried=${failures.joinToString(",")}") + " pushed=${s.pushed} pulled=${s.pulled} openMs=$opened probeMs=${s.probeMs} sessionMs=${s.totalMs}" +
                        (lanFailure?.let { " lanFailure=$it" } ?: "") + " link=$linkKind linkMs=$linkMs"
                }
            }
        } catch (failure: Exception) {
            outcome = failure.reasonName() + ":" + failure.javaClass.simpleName
            if (failures.isNotEmpty()) detail = "retried=${failures.joinToString(",")}"
            lanDetail?.let { detail += " lanFailure=$it" }
            // Progress at the point of failure: when the slot opened and when (and how) a link connected.
            detail += " openMs=$openedMs link=$linkKind linkMs=$linkMs"
        } finally {
            offer?.close()
            val now = SystemClock.elapsedRealtime()
            synchronized(BleWake) {
                val gate = BleWake.gate(context)
                gate.finish(outcome == "SUCCESS", System.currentTimeMillis())
                BleWake.saveGate(context, gate)
            }
            BleWake.append(context, "session result=$outcome exec=$executor transport=$transport $detail receiverMs=${now - received} " +
                "cpuMs=${Process.getElapsedCpuTime()} sinceProcessStartMs=${now - Process.getStartElapsedRealtime()}")
            // Qualification app: the woken phone's own result row, visible in its Results and exports.
            if (config.optBoolean("qualification")) runCatching {
                app.pumping.sync.transport.qual.QualStore.recordWoken(context, outcome, executor, transport, detail,
                    now - received, config.optLong("armedWallMs", 0))
            }
            busy.set(false)
            finish()
        }
    }

    private fun cpuset(): String = runCatching { File("/proc/self/cpuset").readText().trim() }.getOrDefault("?")
        .ifEmpty { "-" }

    /**
     * Diagnostic only: times the cold-process steps that dominate SecurePreview.open on some devices,
     * using read-only operations on the same isolated files (Keystore load and a read-only SQLite open).
     */
    private fun profileOpen(context: Context, slot: String): String =
        runCatching { app.pumping.sync.preview.OpenProfiler.profile(context, slot) }
            .getOrElse { "openProfile failed=${it.javaClass.simpleName}" }

    /**
     * Legacy version-1 beacon: open the slot, listen on L2CAP and advertise the PSM until the peer has
     * been quiet for QUIET_MS after its last exchange, or SERVE_WINDOW_MS elapses.
     */
    private fun serve(context: Context, slot: String, pending: PendingResult, received: Long) =
        CoroutineScope(Dispatchers.IO).launch {
            var exchanges = 0
            var result = "SUCCESS"
            try {
                withTimeout(BleWake.SERVE_WINDOW_MS) {
                    SecurePreview.open(context, slot, {}).use { preview ->
                        BluetoothStreamServer(context, BluetoothChannel.L2CAP_LE, idleMillis = 6_000) { envelope ->
                            runBlocking { preview.receive(envelope) }
                        }.use { server ->
                            BleAdvertiser(context).use { advertiser ->
                                advertiser.start(server.psm, BleRendezvous.newToken())
                                BleWake.append(context, "serving afterMs=${SystemClock.elapsedRealtime() - received}")
                                var seen = 0
                                var quietSince = SystemClock.elapsedRealtime()
                                while (true) {
                                    delay(250)
                                    val now = server.exchanges.get()
                                    if (now != seen) { seen = now; quietSince = SystemClock.elapsedRealtime() }
                                    else if (now > 0 && SystemClock.elapsedRealtime() - quietSince > BleWake.QUIET_MS) break
                                }
                                exchanges = seen
                                delay(500) // let the final reply flush
                            }
                        }
                    }
                }
            } catch (failure: Exception) {
                result = failure.reasonName()
            } finally {
                synchronized(BleWake) {
                    val gate = BleWake.gate(context)
                    gate.finish(result == "SUCCESS", System.currentTimeMillis())
                    BleWake.saveGate(context, gate)
                }
                BleWake.append(context, "served result=$result exchanges=$exchanges ms=${SystemClock.elapsedRealtime() - received}")
                busy.set(false)
                pending.finish()
            }
        }
}

/**
 * Re-registers an enabled wake scan after events that drop platform registrations: boot (after the
 * first unlock, because the slot lives in credential-protected storage) and an app upgrade.
 */
class BleWakeRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val config = BleWake.config(context)
        val status = if (config?.optBoolean("enabled") == true) runCatching { BleWake.register(context, freshLog = false) }
            .getOrElse { -2 } else null
        BleWake.append(context, "restore action=${intent.action?.substringAfterLast('.')} enabled=${status != null} status=$status")
    }
}
