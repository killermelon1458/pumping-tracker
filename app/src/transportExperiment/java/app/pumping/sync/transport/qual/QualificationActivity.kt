package app.pumping.sync.transport.qual

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.pumping.sync.transport.bt.BluetoothCapabilities
import app.pumping.sync.transport.session.BatteryLab
import app.pumping.ui.PumpingTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Self-contained physical qualification for the isolated experiment build (research only, synthetic data).
 * Works without ADB, root or a server: pairing over BLE, connection endurance in either role, sleeping-peer
 * wake and sync, power and background state, a battery sampler, persistent results, export and a copyable
 * summary. The suites are the same code the USB lab harness drives (EnduranceSuite, WakeSuite, OpenSync).
 */
class QualificationActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Only a new process can have lost a test; a recreated activity in a live process still owns its test.
        if (QualRunner.job?.isActive != true) QualRunner.recovered = QualStore.recoverInterrupted(applicationContext) ?: QualRunner.recovered
        // Opening the app restores a wake scan that a Bluetooth off/on dropped (bounded: one stop and start).
        app.pumping.sync.transport.bt.BleWake.refresh(applicationContext, "app-open")
        setContent { PumpingTheme(isSystemInDarkTheme()) { Surface(Modifier.fillMaxSize()) { Qualification(this) } } }
    }
}

/**
 * Runs one test at a time in a process-wide scope, so a test survives activity recreation (rotation, theme
 * change) and is recorded as INTERRUPTED if the process dies. Cancel stops it and its resources close.
 */
internal object QualRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var job by mutableStateOf<Job?>(null)
    var running by mutableStateOf<String?>(null)
    var progress by mutableStateOf("")
    var lastOutcome by mutableStateOf("")
    var recovered by mutableStateOf<String?>(null)
    var confirmRequest by mutableStateOf<Pair<String, CompletableDeferred<Boolean>>?>(null)
    var revision by mutableStateOf(0)

    fun start(context: Context, test: String, params: JSONObject = JSONObject(), body: suspend () -> Pair<String, JSONObject>) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        running = test
        progress = "Starting…"
        job = scope.launch {
            val id = QualStore.begin(app, test, params)
            val (outcome, detail) = try {
                body()
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                // A test's own bounded wait (for example, no peer found in time) is a failure, not a user cancel.
                "FAIL" to JSONObject().put("failure", "TIMEOUT").put("reason", "Timed out waiting for the other phone")
            } catch (cancel: CancellationException) {
                "CANCELLED" to JSONObject().put("reason", "Cancelled by the user")
            } catch (failure: Exception) {
                "FAIL" to JSONObject().put("failure", failure.javaClass.simpleName)
                    .put("reason", (failure.message ?: "").replace(Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}"), "<addr>").take(160))
            }
            QualStore.finish(app, id, test, outcome, detail.put("params", params))
            // NonCancellable: after Cancel this coroutine is already cancelled, and a plain withContext would throw
            // before clearing the running state, leaving every test button ignored (found by UI validation).
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                lastOutcome = "$test: $outcome"
                running = null
                progress = ""
                confirmRequest = null
                revision++
            }
        }
    }

    fun cancel() { job?.cancel() }

    /** Suspends until the user answers the fingerprint dialog. */
    suspend fun confirm(fingerprint: String): Boolean {
        val answer = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) { confirmRequest = fingerprint to answer }
        return answer.await().also { withContext(Dispatchers.Main) { confirmRequest = null } }
    }

    /** UNSUPPORTED result for capabilities this device lacks, instead of a crash or an unusable screen. */
    fun blocker(context: Context): String? = BluetoothCapabilities.probe(context).let { caps ->
        when {
            caps.missingPermissions.isNotEmpty() -> "Bluetooth permissions are missing: ${caps.missingPermissions.joinToString { it.substringAfterLast('.') }}"
            caps.l2capBlocker() != null -> "Bluetooth LE L2CAP is unavailable here (${caps.l2capBlocker()!!.name}; needs Android 10+ with Bluetooth on)"
            else -> null
        }
    }
}

/**
 * Endurance phases shared by the single-role buttons and the automatic both-directions run. A host phase ends
 * after [cycles] connections, 45 s after the client goes quiet, or when [windowSeconds] pass with no client.
 */
internal object EnduranceRuns {
    const val CYCLES = 20

    suspend fun host(context: Context, windowSeconds: Long, label: String = "Hosting"): Pair<String, JSONObject> {
        var served = 0; var failed = 0; var fdFirst = -1; var fdEnd = -1
        EnduranceSuite.host(context, CYCLES, "eof", windowSeconds, idleAfterLastMs = 45_000,
            ready = { QualRunner.progress = "$label: waiting for the other phone to connect…" }) { e ->
            if (e.optInt("cycle") > 0) {
                served++
                if (e.optString("result") != "SUCCESS") failed++
                if (fdFirst < 0) fdFirst = e.optInt("fds")
                fdEnd = e.optInt("fds")
                QualRunner.progress = "$label: served $served of $CYCLES connections"
            }
        }
        val detail = JSONObject().put("role", "host").put("served", served).put("failedSessions", failed)
            .put("fdDelta", if (fdFirst >= 0) fdEnd - fdFirst else JSONObject.NULL)
        return when {
            served == 0 -> "FAIL" to detail.put("reason", "No client connected within ${windowSeconds / 60} minutes")
            failed > 0 -> "FAIL" to detail.put("reason", "$failed of $served sessions failed")
            served < CYCLES -> "FAIL" to detail.put("reason", "Only $served of $CYCLES connections arrived")
            else -> "PASS" to detail
        }
    }

    /**
     * Two figures: first-try connections (raw LE connection reliability; `successes`, comparable with
     * Transport-001) and cycles completed with at most one retry after a fresh scan (what a sync session
     * sees, since the sync path also retries once on a fresh advertisement). PASS needs every cycle completed;
     * retried connections are reported in `note` and `failures`, never hidden.
     */
    suspend fun client(context: Context, scanMs: Long, label: String = "Connecting"): Pair<String, JSONObject> {
        val connects = mutableListOf<Long>(); var fdStart = -1; var fdEnd = -1; var completed = 0
        val failures = org.json.JSONArray() // per failed first attempt: cycle, exception, timing, rescan and retry
        QualRunner.progress = "$label: looking for the hosting phone…"
        val ok = EnduranceSuite.client(context, CYCLES, release = true, scanMs = scanMs, recover = true) { e ->
            val cycle = e.optInt("cycle")
            if (cycle == 1) fdStart = e.optInt("fds") // after one-time thread and binder setup
            if (cycle > 0 && e.has("connectMs")) {
                fdEnd = e.optInt("fds")
                if (e.optBoolean("completed")) completed++
                if (e.optString("result") == "SUCCESS") connects += e.optLong("connectMs")
                else failures.put(JSONObject().apply {
                    put("cycle", cycle); put("error", e.optString("result")); put("connectMs", e.optLong("connectMs"))
                    for (k in listOf("sinceLastMs", "previousRelease", "release", "adapterOn", "rescanFound", "rescanMs",
                        "sameAddress", "samePsm", "retry", "retryConnectMs")) if (e.has(k)) put(k, e.opt(k))
                })
                val retried = if (e.has("retry")) ", retry ${e.optString("retry")}" else ""
                QualRunner.progress = "$label: connection $cycle of $CYCLES ${e.optString("result")} (${e.optLong("connectMs")} ms$retried)"
            }
        }
        val detail = JSONObject().put("role", "client").put("cycles", CYCLES).put("successes", ok).put("completed", completed)
            .put("medianConnectMs", connects.sorted().getOrNull(connects.size / 2) ?: JSONObject.NULL)
            .put("fdDelta", if (fdStart >= 0 && fdEnd >= 0) fdEnd - fdStart else JSONObject.NULL)
        if (failures.length() > 0) detail.put("failures", failures)
            .put("note", "${CYCLES - ok} of $CYCLES first connection attempts failed; ${completed - ok} recovered with one retry")
        return if (completed == CYCLES) "PASS" to detail
            else "FAIL" to detail.put("reason", "${CYCLES - completed} of $CYCLES connections failed even after one retry")
    }

    /**
     * Both orientations without further taps: the phone that starts first hosts, then connects; the other
     * connects, then hosts. PASS only if both directions pass.
     */
    suspend fun both(context: Context, first: Boolean): Pair<String, JSONObject> {
        val phase1 = if (first) host(context, 600, "Direction 1 of 2 (this phone hosts)")
            else client(context, 120_000, "Direction 1 of 2 (this phone connects)")
        // A client phase that never found the host ends with a timeout before this point; record it and stop.
        val phase2 = if (first) runCatching { client(context, 120_000, "Direction 2 of 2 (this phone connects)") }
                .getOrElse { if (it is kotlinx.coroutines.TimeoutCancellationException) "FAIL" to JSONObject().put("reason", "The other phone did not start hosting") else throw it }
            else host(context, 180, "Direction 2 of 2 (this phone hosts)")
        val pass = phase1.first == "PASS" && phase2.first == "PASS"
        val detail = JSONObject().put("direction1", phase1.second.put("outcome", phase1.first))
            .put("direction2", phase2.second.put("outcome", phase2.first))
        listOfNotNull(phase1.second.optString("note").takeIf { it.isNotEmpty() }?.let { "1: $it" },
            phase2.second.optString("note").takeIf { it.isNotEmpty() }?.let { "2: $it" }).takeIf { it.isNotEmpty() }
            ?.let { detail.put("note", it.joinToString("; ")) }
        if (!pass) detail.put("reason", listOfNotNull(phase1.second.optString("reason").takeIf { it.isNotEmpty() }?.let { "1: $it" },
            phase2.second.optString("reason").takeIf { it.isNotEmpty() }?.let { "2: $it" }).joinToString("; "))
        return (if (pass) "PASS" else "FAIL") to detail
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Qualification(activity: ComponentActivity) {
    val context = activity.applicationContext
    val prefs = remember { context.getSharedPreferences("qualification-ui", 0) }
    var status by remember { mutableStateOf(JSONObject()) }
    var power by remember { mutableStateOf(PowerStatus.snapshot(context)) }
    var caps by remember { mutableStateOf(PowerStatus.capabilities(context)) }
    var wakeOn by remember { mutableStateOf(WakeSuite.enabled(context)) }
    var wakeExec by remember { mutableStateOf(WakeSuite.executor(context)) }
    var samplerOn by remember { mutableStateOf(BatteryLab.config(context) != null) }
    var useLan by remember { mutableStateOf(prefs.getBoolean("lan", false)) }
    var copied by remember { mutableStateOf("") }
    val revision = QualRunner.revision
    LaunchedEffect(revision) {
        status = withContext(Dispatchers.IO) { QualSlot.status(context) }
        power = PowerStatus.snapshot(context)
        caps = PowerStatus.capabilities(context)
        wakeOn = WakeSuite.enabled(context)
        wakeExec = WakeSuite.executor(context)
        samplerOn = BatteryLab.config(context) != null
    }
    var askedOnce by remember { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { askedOnce = true; QualRunner.revision++ }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(QualStore.export(context, snapshot(power, caps, status)).encodeToByteArray()) }
            copied = "Exported."
        }.onFailure { copied = "Export failed: ${it.javaClass.simpleName}" }
    }
    val busy = QualRunner.running != null
    val paired = status.optBoolean("paired")
    fun unsupported(test: String): Boolean {
        val reason = QualRunner.blocker(context) ?: return false
        QualRunner.start(context, test) { "UNSUPPORTED" to JSONObject().put("reason", reason) }
        return true
    }
    fun sync(times: Int) {
        if (unsupported("sleeping-peer-sync")) return
        val params = JSONObject().put("times", times).put("lan", useLan).put("saver", power.opt("batterySaver"))
        QualRunner.start(context, if (times == 1) "sleeping-peer-sync" else "sleeping-peer-sync-x$times", params) {
            val completes = mutableListOf<Long>(); val failures = mutableListOf<String>(); val routes = mutableListOf<String>()
            var last = JSONObject()
            for (i in 1..times) {
                if (i > 1) {
                    QualRunner.progress = "Sync $i of $times starts in 30 s (the other phone settles back to sleep)…"
                    kotlinx.coroutines.delay(30_000)
                }
                // A fresh synthetic record each time gives this phone something to deliver as well.
                if (times > 1) QualSlot.seed(context)
                QualRunner.progress = "Sync $i of $times: asking the sleeping phone to wake (up to 45 s)…"
                val r = WakeSuite.openSync(context, lan = useLan)
                last = r
                val by = r.optJSONObject("requestsBy") ?: JSONObject()
                routes += when { by.optInt("lan") > 0 -> "lan"; by.optInt("l2cap") > 0 -> "bluetooth"; else -> "none" }
                if (r.optBoolean("completed")) completes += r.optLong("completeMs") else failures += (r.optString("failure").ifEmpty { "NO_SESSION" })
            }
            val detail = JSONObject().put("successes", completes.size).put("times", times)
                .put("completeMs", if (times == 1) (last.opt("completeMs") ?: JSONObject.NULL) else JSONObject.NULL)
                .put("medianCompleteMs", completes.sorted().getOrNull(completes.size / 2) ?: JSONObject.NULL)
                .put("route", routes.joinToString(",")).put("lan", useLan).put("saver", power.opt("batterySaver"))
                .put("countsAfter", last.opt("countsAfter") ?: JSONObject.NULL)
                .put("reverseConnects", last.opt("reverseConnects") ?: JSONObject.NULL)
            if (failures.isNotEmpty()) detail.put("failure", failures.joinToString(","))
                .put("reason", "${failures.size} of $times syncs did not complete: the other phone did not answer in time")
            (if (completes.size == times) "PASS" else "FAIL") to detail
        }
    }

    QualRunner.confirmRequest?.let { (fingerprint, answer) ->
        AlertDialog(onDismissRequest = {},
            title = { Text("Compare fingerprints") },
            text = { Text("The other phone's fingerprint is\n\n$fingerprint\n\nDoes the other phone show exactly this?", Modifier.testTag("qual-fingerprint")) },
            confirmButton = { Button({ answer.complete(true) }) { Text("They match") } },
            dismissButton = { TextButton({ answer.complete(false) }) { Text("They differ") } })
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp)) {
        // Pinned: the return path and a running test's progress and Cancel never scroll out of reach.
        Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            app.pumping.ui.DevToolBar(activity, "Transport Qualification")
            QualRunner.running?.let { test ->
                Card(Modifier.fillMaxWidth().testTag("qual-running")) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Running: $test", style = MaterialTheme.typography.titleMedium)
                        Text(QualRunner.progress, Modifier.testTag("qual-progress"))
                        Text("Keep this screen open until the result appears.", style = MaterialTheme.typography.bodySmall)
                        Button({ QualRunner.cancel() }) { Text("Cancel test") }
                    }
                }
            } ?: run {
                if (QualRunner.lastOutcome.isNotEmpty()) Text("Last result: ${QualRunner.lastOutcome}",
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("qual-last"))
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Automated tests between two phones that both have Pumping Transport installed. They use generated test " +
                "data only; your real records are never read or sent. Start with section 1 on both phones. Tap " +
                "\"How to run\" in any section for step-by-step instructions.", style = MaterialTheme.typography.bodyMedium)
            QualRunner.recovered?.let { Text("A previous \"$it\" test was interrupted when the app stopped; it is recorded as INTERRUPTED.",
                color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("qual-recovered")) }

            Section("This phone", "Capabilities and power state. Nothing to run.") {
                Guide("This shows what this phone supports. If Bluetooth permissions are missing, tap \"Grant permissions\" " +
                    "(Android calls it \"Nearby devices\"). If Bluetooth LE L2CAP is unavailable, this phone cannot run the " +
                    "Bluetooth tests (Android 10 or newer with Bluetooth on is needed); its tests are then recorded as " +
                    "UNSUPPORTED instead of failing. \"Refresh\" re-reads Battery Saver and the other power settings.")
                Text("Pairing: " + if (paired) "paired" else "not paired", Modifier.testTag("qual-paired"))
                status.optString("fingerprint").takeIf { it.isNotEmpty() }?.let { Text("Fingerprint: $it") }
                status.optString("trustedPeer").takeIf { it.isNotEmpty() && it != "null" }?.let { Text("Trusted phone: $it", Modifier.testTag("qual-peer")) }
                status.optString("counts").takeIf { it.isNotEmpty() }?.let { Text("Synthetic records: $it · waiting to send: ${status.optInt("pendingOut")}") }
                Text("Bluetooth: ${caps.optString("report")}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("qual-caps"))
                if (!caps.optBoolean("expeditedJobs")) Text("Expedited background jobs need Android 12 or newer; the woken phone runs its sync " +
                    "inside the wake event instead.", style = MaterialTheme.typography.bodySmall)
                QualRunner.blocker(context)?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("qual-blocker")) }
                Text("Battery Saver: ${onOff(power.opt("batterySaver"))} · Doze: ${onOff(power.opt("deviceIdle"))} · " +
                    "standby bucket: ${power.optString("standbyBucket")} · battery optimisation exempt: ${onOff(power.opt("ignoringBatteryOptimizations"))} · " +
                    "plugged in: ${onOff(power.opt("plugged"))}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("qual-power"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ permissions.launch(BluetoothCapabilities.requiredPermissions().toTypedArray()) }) { Text("Grant permissions") }
                    OutlinedButton({ QualRunner.revision++ }) { Text("Refresh") }
                }
                // Android stops showing the request once the user has declined; settings is then the only way back.
                if (askedOnce && BluetoothCapabilities.probe(context).missingPermissions.isNotEmpty()) {
                    Text("Android did not grant the permissions. Allow \"Nearby devices\" in the app's settings.",
                        style = MaterialTheme.typography.bodySmall)
                    TextButton({ activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", context.packageName, null))) }) { Text("Open app settings") }
                }
            }

            Section("1 · Pair two phones", "Two phones, side by side · about 1 minute · once per pair of phones") {
                Guide("1. Open this screen on both phones, with Bluetooth on.\n" +
                    "2. Phone A: tap \"Host pairing\". It waits up to 3 minutes.\n" +
                    "3. Phone B: tap \"Join pairing\".\n" +
                    "4. Done when both phones show \"Pairing: paired\" and a \"Trusted phone\" line. No code comparison is " +
                    "needed; the fingerprints are shown only for optional checking.\n" +
                    "Failure: TIMEOUT means the phones did not find each other; IDENTITY_CHANGE means this phone already " +
                    "trusts a different phone. To pair with another phone, tap \"Re-pair\" on both phones first (this starts " +
                    "fresh synthetic test data).\n" +
                    "Wi-Fi: if both phones are on the same Wi-Fi while pairing, they also learn each other's home-network " +
                    "address for the home Wi-Fi option in section 3.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ if (!unsupported("pairing-host")) QualRunner.start(context, "pairing-host") {
                        val r = PairingSuite.host(context, { QualRunner.progress = it })
                        (if (r.optBoolean("paired")) "PASS" else "FAIL") to r } }, enabled = !busy) { Text("Host pairing") }
                    Button({ if (!unsupported("pairing-join")) QualRunner.start(context, "pairing-join") {
                        val r = PairingSuite.join(context, { QualRunner.progress = it })
                        (if (r.optBoolean("paired")) "PASS" else "FAIL") to r } }, enabled = !busy) { Text("Join pairing") }
                    TextButton({ QualSlot.reset(context); QualRunner.revision++ }, enabled = !busy) {
                        Text(if (paired) "Re-pair (replace trusted phone)" else "Reset synthetic data") }
                }
            }

            Section("2 · Bluetooth connection endurance", "Two phones, screens on, this screen open · about 4 minutes for both directions · pairing not needed") {
                Guide("Measures whether 20 Bluetooth connections in a row succeed, in each direction, and whether resources leak.\n" +
                    "1. Phone A: tap \"Both directions: start first\".\n" +
                    "2. Phone B, within 2 minutes: tap \"Both directions: start second\".\n" +
                    "3. A hosts while B connects 20 times; then they swap roles by themselves and A connects 20 times. " +
                    "Keep both screens on and this screen open.\n" +
                    "4. Done when both phones show a result. If a connection fails, the connecting phone looks for the host " +
                    "again and retries that connection once, as a real sync would. PASS = all 20 connections completed each way; " +
                    "the result still says how many first attempts failed. FAIL = some failed even after the retry. " +
                    "Either is a real result worth reporting, not something to repeat until it passes.\n" +
                    "One direction only: \"Endurance host\" on one phone, then \"Endurance client\" on the other (about 2 minutes).")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ if (!unsupported("endurance-both-first")) QualRunner.start(context, "endurance-both-first",
                        JSONObject().put("cycles", EnduranceRuns.CYCLES)) { EnduranceRuns.both(context, first = true) } },
                        enabled = !busy) { Text("Both directions: start first") }
                    Button({ if (!unsupported("endurance-both-second")) QualRunner.start(context, "endurance-both-second",
                        JSONObject().put("cycles", EnduranceRuns.CYCLES)) { EnduranceRuns.both(context, first = false) } },
                        enabled = !busy) { Text("Both directions: start second") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ if (!unsupported("endurance-host")) QualRunner.start(context, "endurance-host",
                        JSONObject().put("cycles", EnduranceRuns.CYCLES)) { EnduranceRuns.host(context, 600) } },
                        enabled = !busy) { Text("Endurance host") }
                    OutlinedButton({ if (!unsupported("endurance-client")) QualRunner.start(context, "endurance-client",
                        JSONObject().put("cycles", EnduranceRuns.CYCLES)) { EnduranceRuns.client(context, 60_000) } },
                        enabled = !busy) { Text("Endurance client") }
                }
            }

            Section("3 · Sleeping-phone sync", "Two paired phones · about 5 minutes · the sleeping phone stays locked with the app closed") {
                Guide("Measures whether a locked, idle phone wakes over Bluetooth and syncs in the background, the way it " +
                    "would when someone opens the app on the other phone.\n" +
                    "1. Sleeping phone (B): tap \"Allow wake\", then \"Add synthetic record\".\n" +
                    "2. On B, press Home (closing the app is fine), lock the screen and leave it alone for at least 2 minutes.\n" +
                    "3. Other phone (A): tap \"Sync now\" (or \"Sync 5 times\", about 3 minutes, for a repeat run).\n" +
                    "4. PASS normally arrives within 30 seconds: A exchanged records with B while B stayed locked. B also " +
                    "records its own \"woken-sync\" result, which you can see after unlocking it.\n" +
                    "5. Swap the roles to test the other direction.\n" +
                    "Battery Saver: repeat with Battery Saver (Power saving) turned on for the sleeping phone. The result " +
                    "notes whether it was on.\n" +
                    "Home Wi-Fi: with \"Try home Wi-Fi first\" on and both phones on the same Wi-Fi, Bluetooth only wakes B and " +
                    "the records travel over Wi-Fi (route=lan); otherwise it falls back to Bluetooth. The address is learned " +
                    "at pairing, so re-pair if a phone's Wi-Fi address changed.\n" +
                    "Background method (set on the sleeping phone before \"Allow wake\"): an expedited background job is the " +
                    "recommended method; \"inside the wake event\" is the comparison.\n" +
                    "Cleanup: tap \"Stop allowing wake\" when finished.")
                Text("Wake: " + if (wakeOn) "allowed on this phone (${execName(wakeExec)})" else "off", Modifier.testTag("qual-wake"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({
                        if (QualRunner.blocker(context) == null && paired) {
                            if (wakeOn) WakeSuite.disable(context) else WakeSuite.enable(context, wakeExecChoice(prefs))
                        }
                        QualRunner.revision++
                    }, enabled = !busy && (wakeOn || (paired && QualRunner.blocker(context) == null))) {
                        Text(if (wakeOn) "Stop allowing wake" else "Allow wake") }
                    OutlinedButton({ QualRunner.start(context, "add-record") {
                        "PASS" to JSONObject().put("counts", QualSlot.seed(context)) } }, enabled = !busy && paired) { Text("Add synthetic record") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ sync(1) }, enabled = !busy && paired) { Text("Sync now") }
                    Button({ sync(5) }, enabled = !busy && paired) { Text("Sync 5 times") }
                }
                Toggle("Try home Wi-Fi first (this phone)", useLan) { useLan = it; prefs.edit().putBoolean("lan", it).apply() }
                Toggle("Wake runs as an expedited background job (sleeping phone; off = inside the wake event)",
                    wakeExecChoice(prefs) == "job-auto", enabled = !wakeOn) {
                    prefs.edit().putString("exec", if (it) "job-auto" else "broadcast").apply(); QualRunner.revision++
                }
                if (!paired) Text("Pair the phones first (section 1).", style = MaterialTheme.typography.bodySmall)
                WakeSuite.recentWakeSessions(context).takeIf { it.isNotEmpty() }?.let { sessions ->
                    Text("Recent sessions after this phone was woken:", style = MaterialTheme.typography.labelLarge)
                    sessions.forEach { Text(it.substringAfter("session ").take(140), style = MaterialTheme.typography.bodySmall) }
                }
            }

            Section("4 · Long-idle wake (overnight)", "Two paired phones · unattended overnight · about 5 minutes of your time") {
                Guide("Measures whether wake still works after many hours of deep sleep.\n" +
                    "1. Evening, phone B: tap \"Allow wake\" and \"Add synthetic record\" (section 3), lock it and leave it " +
                    "unplugged overnight as usual.\n" +
                    "2. Morning, before touching B: on phone A tap \"Sync now\".\n" +
                    "3. Export the results on both phones (section 6). B's \"woken-sync\" result shows how many minutes it had " +
                    "been idle since wake was allowed.\n" +
                    "Do not run a battery measurement on the same phones the same night.")
            }

            Section("5 · Battery measurement (unattended)", "One phone per run · 8–12 hours unplugged · no other tests during the run") {
                Guide("Records the battery level every hour so the cost of keeping wake listening can be compared with a baseline.\n" +
                    "1. Choose the run: for a baseline, make sure wake is off (\"Stop allowing wake\"); for the wake-listening " +
                    "cost, tap \"Allow wake\" first (section 3).\n" +
                    "2. Tap \"Start battery sampler\", unplug the phone, lock it and leave it for 8–12 hours.\n" +
                    "3. Afterwards tap \"Stop battery sampler\" and export the results.\n" +
                    "Readings taken while plugged in are not battery measurements. Run baseline and wake runs on separate days " +
                    "with similar use.")
                Text("Sampler: " + if (samplerOn) "running" else "stopped", Modifier.testTag("qual-sampler"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ QualRunner.start(context, "battery-start", JSONObject().put("wakeListening", wakeOn)) {
                        "PASS" to BatteryLab.start(context, "idle", null, 60, 12.0, 0).put("wakeListening", wakeOn) } },
                        enabled = !busy && !samplerOn) { Text("Start battery sampler (hourly, 12 h)") }
                    OutlinedButton({ QualRunner.start(context, "battery-stop") { BatteryLab.stop(context); "PASS" to JSONObject() } },
                        enabled = !busy && samplerOn) { Text("Stop battery sampler") }
                }
            }

            Section("6 · Results", "Saved on this phone; they survive closing the app") {
                Guide("\"Copy summary\" copies a short text you can paste into a message. \"Export results…\" saves the complete " +
                    "diagnostic file (choose Downloads or Drive) to share with the developers. A test cut short because the app " +
                    "was closed is recorded as INTERRUPTED. Results contain test measurements only, no records or addresses.")
                val results = remember(revision) { QualStore.results(context).takeLast(12).reversed() }
                if (results.isEmpty()) Text("No results yet.")
                results.forEach { r ->
                    val reason = r.optJSONObject("detail")?.optString("reason")?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""
                    Text("${r.optString("time").drop(5)} · ${r.optString("test")} · ${r.optString("outcome")}$reason",
                        style = MaterialTheme.typography.bodySmall)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({
                        val text = QualStore.summary(context, "Pumping Transport qualification · ${app.pumping.ui.DevBuildInfo.label(context)} · ${QualStore.device()}")
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Qualification summary", text))
                        copied = "Summary copied."
                    }) { Text("Copy summary") }
                    OutlinedButton({ exporter.launch("pumping-transport-results.json") }) { Text("Export results…") }
                    TextButton({ QualStore.clear(context); QualRunner.revision++ }, enabled = !busy) { Text("Clear results") }
                }
                if (copied.isNotEmpty()) Text(copied, Modifier.testTag("qual-copied"))
            }
        }
    }
}

private fun wakeExecChoice(prefs: android.content.SharedPreferences) = prefs.getString("exec", "job-auto") ?: "job-auto"

private fun execName(exec: String) = when (exec) {
    "job-auto" -> "expedited background job"
    "broadcast" -> "inside the wake event"
    else -> exec
}

@Composable
private fun Toggle(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        androidx.compose.material3.Switch(checked, change, enabled = enabled)
        Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
}

/** Collapsible step-by-step instructions. */
@Composable
private fun Guide(text: String) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = !open }) { Text(if (open) "Hide instructions ▴" else "How to run ▾") }
    if (open) Text(text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Section(title: String, needs: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(needs, style = MaterialTheme.typography.bodySmall)
            content()
        }
    }
}

private fun onOff(value: Any?) = when (value) { true -> "on"; false -> "off"; else -> "unknown" }

private fun snapshot(power: JSONObject, caps: JSONObject, status: JSONObject) = JSONObject()
    .put("power", power).put("capabilities", caps).put("paired", status.optBoolean("paired")).put("counts", status.optString("counts"))
