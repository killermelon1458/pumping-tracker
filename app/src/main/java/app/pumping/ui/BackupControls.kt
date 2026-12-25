package app.pumping.ui


import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Upload
import app.pumping.ui.foundation.*
import app.pumping.PumpViewModel
import app.pumping.data.*
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Export and import entry points. [onImport] opens the import page with the chosen file's content. */
@Composable
fun BackupControls(vm: PumpViewModel, onImport: (read: suspend () -> String) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val backup = remember { Backup(vm.repo, vm.store) }
    val legacy = remember { LegacyBackup(vm.repo, vm.store) }
    var status by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var exportPreview by remember { mutableStateOf<LegacyExport?>(null) }
    var exportText by remember { mutableStateOf<String?>(null) }

    val nativeExport =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json")
        ) { uri ->
            if (uri != null)
                vm.launch {
                    withContext(Dispatchers.IO) {
                        BackupFiles.write(resolver, uri, backup.export())
                    }
                    status = "Complete record backup exported. Keep this sensitive file private."
                }
        }
    val csvExport =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri
            ->
            if (uri != null)
                vm.launch {
                    withContext(Dispatchers.IO) { BackupFiles.write(resolver, uri, backup.csv()) }
                    status = "Session CSV exported."
                }
        }
    val legacyExport =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) { uri ->
            val payload = exportText
            exportText = null
            if (uri != null && payload != null)
                vm.launch {
                    withContext(Dispatchers.IO) { BackupFiles.write(resolver, uri, payload) }
                    status =
                        "Compatible .pumping exported. It is not encrypted; iPhone acceptance is unverified."
                }
        }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) { status = ""; onImport { BackupFiles.read(resolver, uri) } }
        }
    BackupActions(
        busy = busy,
        status = status,
        onImport = { picker.launch(arrayOf("*/*")) },
        onExport = { nativeExport.launch("pumping-backup-${LocalDate.now()}.json") },
        onLegacyExport = {
            busy = true
            vm.launch {
                try {
                    exportPreview = withContext(Dispatchers.IO) { legacy.export() }
                } finally {
                    busy = false
                }
            }
        },
        onCsvExport = { csvExport.launch("pumping-sessions-${LocalDate.now()}.csv") },
    )
    exportPreview?.let { result ->
        Confirm(
            "Legacy export is not encrypted",
            result.warnings.joinToString("\n\n") +
                "\n\nNative JSON is the preferred complete backup.",
            { exportPreview = null },
            {
                exportText = result.text
                exportPreview = null
                legacyExport.launch("pumping-compatible-${LocalDate.now()}.pumping")
            },
        )
    }
}

/**
 * Backup & restore entry points (followup 17 CP6): Import backup and Export backup are the emphasized actions; the
 * compatible .pumping export and the session CSV are secondary. Import opens [ImportPage]; there is no delete-all action.
 */
@Composable
fun BackupActions(
    busy: Boolean,
    status: String,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onLegacyExport: () -> Unit,
    onCsvExport: () -> Unit,
) {
    AppGroup("Back up and restore",
        footer = "Export backup saves every record to one private file (native JSON). Import backup reads a Pumping .pumping or JSON backup and shows what will change before anything is saved. No files are uploaded.") {
        row(leading = false) { ContentRow {
            // Side by side when the pane (not the window) fits both labels at the current font scale.
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                val wide = maxWidth >= 440.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
                val buttons: @Composable (Modifier) -> Unit = { m ->
                    PrimaryButton("Import backup", onImport, m.testTag("backup-import"), icon = Icons.Outlined.Download, enabled = !busy)
                    PrimaryButton("Export backup", onExport, m.testTag("backup-export"), icon = Icons.Outlined.Upload, enabled = !busy)
                }
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons(Modifier.weight(1f)) }
                else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
            }
        } }
    }
    if (busy) AppProgress("Working…")
    if (status.isNotEmpty()) StatusBanner(StatusKind.INFO, status)
    AppGroup("Other formats",
        footer = "Export backup (native JSON) keeps Android inventory history and original import metadata and is the complete backup. The compatible .pumping file is not encrypted and is checked before saving; iPhone acceptance is unverified.") {
        row(leading = false) { ContentRow {
            SecondaryButton("Export compatible .pumping (legacy, unencrypted)", onLegacyExport, Modifier.fillMaxWidth().testTag("backup-legacy"), enabled = !busy)
            SecondaryButton("Export session history (CSV)", onCsvExport, Modifier.fillMaxWidth().testTag("backup-csv"), enabled = !busy)
        } }
    }
}
