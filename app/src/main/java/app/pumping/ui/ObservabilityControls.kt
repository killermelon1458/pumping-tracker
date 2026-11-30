package app.pumping.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.pumping.PumpViewModel
import app.pumping.observability.LocalObservability.Stream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ObservabilityControls(vm: PumpViewModel) {
    val store = vm.app.observability
    val resolver = LocalContext.current.contentResolver
    val verbose by store.verbose.collectAsState()
    val analytics by store.analytics.collectAsState()
    var clear by remember { mutableStateOf<Stream?>(null) }
    var summary by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf("") }

    fun save(stream: Stream, uri: android.net.Uri) = vm.launch {
        withContext(Dispatchers.IO) {
            requireNotNull(resolver.openOutputStream(uri, "wt")) { "Could not open export destination." }
                .use { store.export(stream, it) }
        }
        notice = "Report saved."
    }

    val diagnosticExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let { uri -> save(Stream.DIAGNOSTICS, uri) }
    }
    val analyticsExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let { uri -> save(Stream.CONNECTIONS, uri) }
    }
    CardBlock {
        Text("Diagnostics", style = MaterialTheme.typography.titleLarge)
        Toggle("Debug mode", verbose, store::setVerbose)
        Text("Critical errors are recorded locally. Debug mode records more technical events. Report times may reveal usage patterns.")
        TextButton({ diagnosticExport.launch("pumping-diagnostics.json") }) { Text("Save diagnostic logs") }
        TextButton({ clear = Stream.DIAGNOSTICS }) { Text("Clear diagnostic logs") }
        if (notice.isNotEmpty()) Text(notice)
    }
    if (store.engineeringBuild) {
        CardBlock {
            Text("Connection analytics", style = MaterialTheme.typography.titleLarge)
            Toggle("Collect connection analytics", analytics, { enabled ->
                vm.launch { withContext(Dispatchers.IO) { store.setAnalytics(enabled) } }
            })
            Text("This engineering build keeps technical measurements on this device. Reports may reveal usage patterns.")
            TextButton({
                vm.launch { summary = withContext(Dispatchers.IO) { store.connectionSummary() } }
            }) { Text("View connection statistics") }
            summary?.let { counts ->
                Text(counts)
                TextButton({ summary = null }) { Text("Hide connection statistics") }
            }
            TextButton({ analyticsExport.launch("pumping-connection-analytics.json") }) { Text("Save connection analytics") }
            TextButton({ clear = Stream.CONNECTIONS }) { Text("Reset connection analytics") }
        }
    }
    clear?.let { selected ->
        AlertDialog(
            onDismissRequest = { clear = null },
            title = { Text(if (selected == Stream.DIAGNOSTICS) "Clear diagnostic logs?" else "Reset connection analytics?") },
            confirmButton = {
                TextButton({
                    clear = null
                    vm.launch {
                        withContext(Dispatchers.IO) { store.clear(selected) }
                        if (selected == Stream.CONNECTIONS) summary = null
                        notice = "Local report cleared."
                    }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton({ clear = null }) { Text("Cancel") } },
        )
    }
}
