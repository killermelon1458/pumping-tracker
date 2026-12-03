package app.pumping.observability

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import app.pumping.PumpingApp
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun TestReportControls(source: LocalObservability.TestScope, currentState: () -> JSONObject) {
    val context = LocalContext.current
    val journal = (context.applicationContext as PumpingApp).observability
    val scope = rememberCoroutineScope()
    val filename = "pumping-${source.name.lowercase(Locale.ROOT).replace('_', '-')}-report.json"
    var report by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf("") }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val contents = report ?: return@rememberLauncherForActivityResult
        if (uri != null) scope.launch {
            notice = try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                        .use { it.write(contents.encodeToByteArray()) }
                }
                "Test report saved."
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                "Could not save the test report. Choose another location."
            }
        }
    }
    TextButton(onClick = {
        val state = currentState()
        scope.launch {
            report = withContext(Dispatchers.IO) { journal.testReport(source, state) }
        }
    }) { Text("Export test report") }
    if (notice.isNotEmpty()) Text(notice)
    report?.let { contents ->
        AlertDialog(
            onDismissRequest = { report = null },
            title = { Text("Export test report") },
            text = { Text("Contains local technical events and timing. Review the file before sharing.") },
            confirmButton = { TextButton(onClick = { save.launch(filename) }) { Text("Save file") } },
            dismissButton = {
                TextButton(onClick = {
                    scope.launch {
                        try {
                            val file = withContext(Dispatchers.IO) {
                                val folder = File(context.cacheDir, "test-reports").apply { mkdirs() }
                                File(folder, filename).apply { writeText(contents) }
                            }
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.testreports", file)
                            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                clipData = ClipData.newRawUri(filename, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }, "Share test report"))
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            notice = "Could not share the test report. Try saving it instead."
                        }
                    }
                }) { Text("Share") }
            },
        )
    }
}
