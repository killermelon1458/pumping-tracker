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
        // Lab-only: when USB test control has created this marker (run-as), show over the keyguard so the real
        // screen can be driven on a phone with a secure lock. Off by default; synthetic data only.
        applyLabLockScreenFlag()
        // Only a new process can have lost a test; a recreated activity in a live process still owns its test.
        if (QualRunner.job?.isActive != true) QualRunner.recovered = QualStore.recoverInterrupted(applicationContext) ?: QualRunner.recovered
        setContent { PumpingTheme(isSystemInDarkTheme()) { Surface(Modifier.fillMaxSize()) { Qualification(this) } } }
    }

    override fun onResume() {
        super.onResume()
        applyLabLockScreenFlag()
    }

    private fun applyLabLockScreenFlag() {
        if (android.os.Build.VERSION.SDK_INT < 27) return
        val on = java.io.File(noBackupFilesDir, "qualification/show-when-locked").exists()
        setShowWhenLocked(on)
        setTurnScreenOn(on)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Qualification(activity: ComponentActivity) {
    val context = activity.applicationContext
    var status by remember { mutableStateOf(JSONObject()) }
    var power by remember { mutableStateOf(PowerStatus.snapshot(context)) }
    var caps by remember { mutableStateOf(PowerStatus.capabilities(context)) }
    var wakeOn by remember { mutableStateOf(WakeSuite.enabled(context)) }
    var copied by remember { mutableStateOf("") }
    val revision = QualRunner.revision
    LaunchedEffect(revision) {
        status = withContext(Dispatchers.IO) { QualSlot.status(context) }
        power = PowerStatus.snapshot(context)
        caps = PowerStatus.capabilities(context)
        wakeOn = WakeSuite.enabled(context)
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
    fun unsupported(test: String): Boolean {
        val reason = QualRunner.blocker(context) ?: return false
        QualRunner.start(context, test) { "UNSUPPORTED" to JSONObject().put("reason", reason) }
        return true
    }

    QualRunner.confirmRequest?.let { (fingerprint, answer) ->
        AlertDialog(onDismissRequest = {},
            title = { Text("Compare fingerprints") },
            text = { Text("The other phone's fingerprint is\n\n$fingerprint\n\nDoes the other phone show exactly this?", Modifier.testTag("qual-fingerprint")) },
            confirmButton = { Button({ answer.complete(true) }) { Text("They match") } },
            dismissButton = { TextButton({ answer.complete(false) }) { Text("They differ") } })
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Transport qualification", style = MaterialTheme.typography.headlineMedium)
        Text("Experimental build · synthetic data only · no tracking data is read or sent", style = MaterialTheme.typography.bodySmall)
        QualRunner.recovered?.let { Text("A previous \"$it\" test was interrupted when the app stopped; it is recorded as INTERRUPTED.",
            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("qual-recovered")) }

        QualRunner.running?.let { test ->
            Card(Modifier.fillMaxWidth().testTag("qual-running")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Running: $test", style = MaterialTheme.typography.titleMedium)
                    Text(QualRunner.progress, Modifier.testTag("qual-progress"))
                    Button({ QualRunner.cancel() }) { Text("Cancel test") }
                }
            }
        }

        Section("This phone") {
            Text("Pairing: " + if (status.optBoolean("paired")) "paired" else "not paired", Modifier.testTag("qual-paired"))
            status.optString("fingerprint").takeIf { it.isNotEmpty() }?.let { Text("Fingerprint: $it") }
            status.optString("trustedPeer").takeIf { it.isNotEmpty() && it != "null" }?.let { Text("Trusted phone: $it", Modifier.testTag("qual-peer")) }
            status.optString("counts").takeIf { it.isNotEmpty() }?.let { Text("Synthetic records: $it · waiting to send: ${status.optInt("pendingOut")}") }
            Text("Bluetooth: ${caps.optString("report")}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("qual-caps"))
            QualRunner.blocker(context)?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("qual-blocker")) }
            Text("Battery Saver: ${onOff(power.opt("batterySaver"))} · Doze: ${onOff(power.opt("deviceIdle"))} · " +
                "standby bucket: ${power.optString("standbyBucket")} · battery optimisation exempt: ${onOff(power.opt("ignoringBatteryOptimizations"))} · " +
                "plugged in: ${onOff(power.opt("plugged"))}", style = MaterialTheme.typography.bodySmall)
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

        Section("1 · Pair two phones") {
            Text("Start \"Host pairing\" on one phone, then \"Join pairing\" on the other within 3 minutes. The phones trust each other " +
                "from then on (trust on first use); fingerprints are shown for optional checking.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ if (!unsupported("pairing-host")) QualRunner.start(context, "pairing-host") {
                    val r = PairingSuite.host(context, { QualRunner.progress = it })
                    (if (r.optBoolean("paired")) "PASS" else "FAIL") to r } }, enabled = !busy) { Text("Host pairing") }
                Button({ if (!unsupported("pairing-join")) QualRunner.start(context, "pairing-join") {
                    val r = PairingSuite.join(context, { QualRunner.progress = it })
                    (if (r.optBoolean("paired")) "PASS" else "FAIL") to r } }, enabled = !busy) { Text("Join pairing") }
                TextButton({ QualSlot.reset(context); QualRunner.revision++ }, enabled = !busy) {
                    Text(if (status.optBoolean("paired")) "Re-pair (replace trusted phone)" else "Reset synthetic data") }
            }
        }

        Section("2 · Connection endurance") {
            Text("Start the host on one phone, then the client on the other. Run it both ways round to test both roles.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ if (!unsupported("endurance-host")) QualRunner.start(context, "endurance-host", JSONObject().put("cycles", 20)) {
                    var served = 0; var failed = 0; var fdFirst = -1; var fdEnd = -1
                    EnduranceSuite.host(context, 20, "eof", 600, idleAfterLastMs = 45_000,
                        ready = { QualRunner.progress = "Hosting. Start the client on the other phone." }) { e ->
                        if (e.optInt("cycle") > 0) {
                            served++
                            if (e.optString("result") != "SUCCESS") failed++
                            if (fdFirst < 0) fdFirst = e.optInt("fds")
                            fdEnd = e.optInt("fds")
                            QualRunner.progress = "Served $served connections"
                        }
                    }
                    val detail = JSONObject().put("served", served).put("failedSessions", failed)
                        .put("fdDelta", if (fdFirst >= 0) fdEnd - fdFirst else JSONObject.NULL)
                    when {
                        served == 0 -> "FAIL" to detail.put("reason", "No client connected within 10 minutes")
                        failed > 0 -> "FAIL" to detail.put("reason", "$failed of $served sessions failed")
                        else -> "PASS" to detail
                    }
                } }, enabled = !busy) { Text("Endurance host") }
                Button({ if (!unsupported("endurance-client")) QualRunner.start(context, "endurance-client", JSONObject().put("cycles", 20)) {
                    val connects = mutableListOf<Long>(); var fdStart = -1; var fdEnd = -1
                    val ok = EnduranceSuite.client(context, 20, release = true) { e ->
                        val cycle = e.optInt("cycle")
                        if (cycle == 1) fdStart = e.optInt("fds") // after one-time thread and binder setup
                        if (cycle > 0 && e.has("connectMs")) {
                            fdEnd = e.optInt("fds")
                            if (e.optString("result") == "SUCCESS") connects += e.optLong("connectMs")
                            QualRunner.progress = "Cycle $cycle: ${e.optString("result")} (${e.optLong("connectMs")} ms connect)"
                        }
                    }
                    (if (ok == 20) "PASS" else "FAIL") to JSONObject().put("cycles", 20).put("successes", ok)
                        .put("medianConnectMs", connects.sorted().getOrNull(connects.size / 2) ?: JSONObject.NULL)
                        .put("fdDelta", if (fdStart >= 0 && fdEnd >= 0) fdEnd - fdStart else JSONObject.NULL)
                } }, enabled = !busy) { Text("Endurance client") }
            }
        }

        Section("3 · Sleeping-peer sync") {
            Text("On the phone that will sleep: allow wake, add a record, then turn the screen off and leave it. " +
                "On the other phone: tap \"Sync now\" (this stands in for opening the app).")
            Text("Wake: " + if (wakeOn) "allowed on this phone" else "off", Modifier.testTag("qual-wake"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({
                    if (QualRunner.blocker(context) == null && status.optBoolean("paired")) {
                        if (wakeOn) WakeSuite.disable(context) else WakeSuite.enable(context)
                    }
                    QualRunner.revision++
                }, enabled = !busy && (wakeOn || (status.optBoolean("paired") && QualRunner.blocker(context) == null))) {
                    Text(if (wakeOn) "Stop allowing wake" else "Allow wake") }
                OutlinedButton({ QualRunner.start(context, "add-record") {
                    "PASS" to JSONObject().put("counts", QualSlot.seed(context)) } }, enabled = !busy && status.optBoolean("paired")) { Text("Add synthetic record") }
                Button({ if (!unsupported("sleeping-peer-sync")) QualRunner.start(context, "sleeping-peer-sync",
                    JSONObject().put("saver", power.opt("batterySaver"))) {
                    QualRunner.progress = "Advertising a sync request and waiting for the other phone (up to 45 s)…"
                    val r = WakeSuite.openSync(context)
                    (if (r.optBoolean("completed")) "PASS" else "FAIL") to JSONObject()
                        .put("completeMs", r.opt("completeMs") ?: JSONObject.NULL).put("failure", r.opt("failure") ?: JSONObject.NULL)
                        .put("countsAfter", r.opt("countsAfter") ?: JSONObject.NULL).put("saver", power.opt("batterySaver"))
                } }, enabled = !busy && status.optBoolean("paired")) { Text("Sync now") }
            }
            if (!status.optBoolean("paired")) Text("Pair the phones first.", style = MaterialTheme.typography.bodySmall)
            WakeSuite.recentWakeSessions(context).takeIf { it.isNotEmpty() }?.let { sessions ->
                Text("Recent sessions after this phone was woken:", style = MaterialTheme.typography.labelLarge)
                sessions.forEach { Text(it.substringAfter("session ").take(140), style = MaterialTheme.typography.bodySmall) }
            }
        }

        Section("4 · Battery measurement") {
            Text("Start the sampler, unplug the phone and leave it. Stop it later and export the results. " +
                "Readings taken while plugged in are not battery measurements.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ QualRunner.start(context, "battery-start") {
                    "PASS" to BatteryLab.start(context, "idle", null, 60, 12.0, 0) } }, enabled = !busy) { Text("Start sampler (hourly, 12 h)") }
                OutlinedButton({ QualRunner.start(context, "battery-stop") { BatteryLab.stop(context); "PASS" to JSONObject() } },
                    enabled = !busy) { Text("Stop sampler") }
            }
        }

        Section("Results") {
            if (QualRunner.lastOutcome.isNotEmpty()) Text("Last: ${QualRunner.lastOutcome}", Modifier.testTag("qual-last"))
            val results = remember(revision) { QualStore.results(context).takeLast(12).reversed() }
            if (results.isEmpty()) Text("No results yet.")
            results.forEach { r -> Text("${r.optString("time").drop(5)} · ${r.optString("test")} · ${r.optString("outcome")}",
                style = MaterialTheme.typography.bodySmall) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    val text = QualStore.summary(context, "Pumping transport qualification · ${QualStore.device()}")
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Qualification summary", text))
                    copied = "Summary copied."
                }) { Text("Copy summary") }
                OutlinedButton({ exporter.launch("pumping-qualification.json") }) { Text("Export results…") }
                TextButton({ QualStore.clear(context); QualRunner.revision++ }, enabled = !busy) { Text("Clear results") }
            }
            if (copied.isNotEmpty()) Text(copied, Modifier.testTag("qual-copied"))
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

private fun onOff(value: Any?) = when (value) { true -> "on"; false -> "off"; else -> "unknown" }

private fun snapshot(power: JSONObject, caps: JSONObject, status: JSONObject) = JSONObject()
    .put("power", power).put("capabilities", caps).put("paired", status.optBoolean("paired")).put("counts", status.optString("counts"))
