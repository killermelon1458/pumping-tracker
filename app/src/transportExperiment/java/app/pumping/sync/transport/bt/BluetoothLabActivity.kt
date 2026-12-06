package app.pumping.sync.transport.bt

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.pumping.ui.PumpingTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Debug-experiment launcher for synthetic Bluetooth probes. It has no tracking-data access. */
class BluetoothLabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { PumpingTheme(isSystemInDarkTheme()) { Surface(Modifier.fillMaxSize()) { BluetoothLab(this) } } }
    }
}

@Composable
private fun BluetoothLab(activity: BluetoothLabActivity) {
    val scope = rememberCoroutineScope()
    val events = remember { mutableStateListOf<String>() }
    var capabilities by remember { mutableStateOf(BluetoothCapabilities.probe(activity)) }
    var host by remember { mutableStateOf<Job?>(null) }
    var test by remember { mutableStateOf<Job?>(null) }
    fun log(value: String) {
        if (events.size == 100) events.removeAt(0)
        events.add(value)
    }
    fun stopAll(reason: String) {
        host?.cancel(); test?.cancel()
        host = null; test = null
        log(reason)
    }
    DisposableEffect(Unit) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stopAll("Background · advertising, scanning and sessions stopped")
            if (event == Lifecycle.Event.ON_START) capabilities = BluetoothCapabilities.probe(activity)
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer); host?.cancel(); test?.cancel() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        capabilities = BluetoothCapabilities.probe(activity)
        log("Permissions · missing=${capabilities.missingPermissions.size}")
    }
    fun failure(label: String, error: Exception) = log("$label · ${error.reasonName()}")

    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        app.pumping.ui.DevToolBar(activity, "Bluetooth Lab")
        Text("Low-level engineering probes: one Bluetooth LE connection at a time, run by hand. For the automated, " +
            "repeatable tests (endurance in both directions, sleeping-phone sync, Battery Saver) use Transport Qualification instead. " +
            "Synthetic probes only.", style = MaterialTheme.typography.bodySmall)
        Text(capabilities.report(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("bt-caps"))
        capabilities.l2capBlocker()?.let { Text("L2CAP unavailable · ${it.name}") }
        TextButton({ permission.launch(BluetoothCapabilities.requiredPermissions().toTypedArray()) }) {
            Text("Grant or retry Bluetooth permissions")
        }
        Button({
            if (host?.isActive == true) { stopAll("Host stopped"); return@Button }
            host = scope.launch {
                try {
                    val server = BluetoothStreamServer(activity, BluetoothChannel.L2CAP_LE,
                        metric = { m -> scope.launch { log("Host · ${m.phase} ${m.result} ${m.durationMs}ms") } }) { BtProbe.reply(it) }
                    val advertiser = BleAdvertiser(activity)
                    try {
                        advertiser.start(server.psm, BleRendezvous.newToken())
                        log("Host · advertising and listening")
                        withTimeout(300_000) { awaitCancellation() }
                    } finally {
                        advertiser.close()
                        server.close()
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    failure("Host", error)
                }
            }
        }, enabled = capabilities.l2capBlocker() == null && test?.isActive != true) {
            Text(if (host?.isActive == true) "Stop hosting" else "Host (advertise and listen, 5 min)")
        }
        Button({
            test = scope.launch {
                val started = android.os.SystemClock.elapsedRealtime()
                try {
                    val hint = withTimeout(20_000) { bleScan(activity).first() }
                    log("Scan · hint after ${android.os.SystemClock.elapsedRealtime() - started}ms rssi=${hint.rssi}")
                    BluetoothRoute(activity, hint.device, BluetoothChannel.L2CAP_LE, hint.psm,
                        metric = { m -> scope.launch { log("Client · ${m.phase} ${m.result} ${m.durationMs}ms tx=${m.txPacket} rx=${m.rxPacket}") } }).use { route ->
                        for (size in listOf(64, 2_048, 32_768, 131_072)) {
                            val sample = route.measured(size, echo = true)
                            log("Echo $size B · ${if (sample.ok) "verified" else sample.failure} ${sample.ms}ms " +
                                (sample.kibPerSecond?.let { "%.1f KiB/s".format(it) } ?: ""))
                        }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    failure("Client", error)
                }
            }
        }, enabled = capabilities.l2capBlocker() == null && host?.isActive != true && test?.isActive != true) {
            Text("Find host and run echo probes")
        }
        Button({ stopAll("All Bluetooth tests stopped") }) { Text("Stop all") }
        TextButton({
            val report = "Pumping Bluetooth Lab · ${app.pumping.BuildConfig.VERSION_NAME} · API ${Build.VERSION.SDK_INT}\n" +
                capabilities.report() + "\n" + events.joinToString("\n")
            activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Bluetooth test", report))
            log("Diagnostic report copied")
        }) { Text("Copy diagnostic report") }
        events.asReversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
