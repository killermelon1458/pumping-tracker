package app.pumping.ui

import app.pumping.observability.Observation
import app.pumping.observability.ResultCode

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import app.pumping.sync.SharedImportPreview
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class NativeReplacementRequest(val text: String, val preferences: Boolean)

private data class ReplacementRequest(val preview: LegacyPreview, val applySettings: Boolean)

@Composable
fun BackupControls(vm: PumpViewModel) {
    val currentFeedings by vm.repo.feeding.feedings().collectAsState(initial = emptyList())
    var nativeSafety by remember { mutableStateOf<NativeReplacementRequest?>(null) }
    var nativeConfirmation by remember { mutableStateOf<NativeReplacementRequest?>(null) }
    var nativeFeedingCount by remember { mutableIntStateOf(0) }
    val resolver = LocalContext.current.contentResolver
    val backup = remember { Backup(vm.repo, vm.store) }
    val legacy = remember { LegacyBackup(vm.repo, vm.store) }
    var status by rememberSaveable { mutableStateOf("") }
    var text by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<LegacyPreview?>(null) }
    var nativeCounts by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var sharedPreview by remember { mutableStateOf<SharedImportPreview?>(null) }
    var reviewDeleted by remember { mutableStateOf(false) }
    var approveShared by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf("Merge") }
    var applySettings by remember { mutableStateOf(false) }
    var zone by remember { mutableStateOf(ZoneId.systemDefault().id) }
    var busy by remember { mutableStateOf(false) }
    var replacement by remember { mutableStateOf<ReplacementRequest?>(null) }
    var replacementConfirm by remember { mutableStateOf<ReplacementRequest?>(null) }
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
    val nativeSafetyExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val request=nativeSafety;nativeSafety=null
        if(uri!=null && request!=null) vm.launch {
            busy=true
            try {withContext(Dispatchers.IO){BackupFiles.write(resolver,uri,backup.export())};nativeConfirmation=request}
            finally {busy=false}
        } else status="Replace cancelled. No records changed."
    }
    val safetyExport =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json")
        ) { uri ->
            val request = replacement
            replacement = null
            if (uri != null && request != null)
                vm.launch {
                    busy = true
                    try {
                        withContext(Dispatchers.IO) {
                            BackupFiles.write(resolver, uri, backup.export())
                        }
                        replacementConfirm = request
                    } finally {
                        busy = false
                    }
                }
            else status = "Replace cancelled. No records were changed."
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
            if (uri != null)
                vm.launch {
                    busy = true
                    try {
                        val selected =
                            withContext(Dispatchers.IO) { BackupFiles.read(resolver, uri) }
                        sharedPreview = null
                        approveShared = false
                        reviewDeleted = false
                        mode = "Merge"
                        applySettings = false
                        zone = ZoneId.systemDefault().id
                        if (selected.trimStart().startsWith("{")) {
                            val root =
                                withContext(Dispatchers.Default) {
                                    LegacyFormat.parseJson(selected)
                                }
                            require(
                                root.opt("format") == "Pumping" && root.optInt("version") in 1..7
                            ) {
                                "Not a supported native Pumping backup. Original iPhone backups must use the .pumping envelope."
                            }
                            nativeFeedingCount = root.optJSONArray("feedings")?.length() ?: 0
                            nativeCounts =
                                root.getJSONArray("sessions").length() to
                                    root.getJSONArray("bags").length()
                            sharedPreview = withContext(Dispatchers.IO) { backup.sharedPreview(selected) }
                            preview = null
                        } else {
                            preview =
                                withContext(Dispatchers.IO) {
                                    legacy.preview(legacy.prepare(selected, ZoneId.of(zone)))
                                }
                            sharedPreview = withContext(Dispatchers.IO) { legacy.sharedPreview(requireNotNull(preview).plan) }
                            nativeCounts = null
                        }
                        text = selected
                    } finally {
                        busy = false
                    }
                }
        }
    fun importLegacy(p: LegacyPreview, replace: Boolean, preferences: Boolean) {
        busy = true
        vm.launch {
            try {
                withContext(Dispatchers.IO) {
                    legacy.import(
                        p.plan,
                        if (replace) LegacyImportMode.REPLACE else LegacyImportMode.MERGE,
                        preferences,
                        replaceConfirmed = replace,
                        sharedConfirmed = sharedPreview?.linked == true && approveShared,
                        reviewStamp = sharedPreview?.reviewStamp,
                    )
                }
                vm.app.observability.diagnostic(Observation.BACKUP_IMPORT, ResultCode.SUCCESS)
                vm.app.reminders.restore(vm.app)
                status =
                    if (replace)
                        "Replaced records with ${p.plan.pumpCount} pump sessions and ${p.plan.stashCount} stash events. Safety backup saved."
                    else
                        "Import complete: ${p.plan.pumpCount-p.duplicatePumps} new pump sessions, ${p.duplicatePumps} already present; ${p.plan.stashCount-p.duplicateStash} new stash events, ${p.duplicateStash} already present."
                if (p.plan.warnings.any { it.contains("excluded") })
                    status +=
                        " Unverified stash events were retained; affected bags are excluded from available inventory."
                text = null
                preview = null
                replacementConfirm = null
            } finally {
                busy = false
            }
        }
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
    val p = preview
    if (text != null && p != null)
        AlertDialog(
            onDismissRequest = {
                if (!busy) {
                    text = null
                    preview = null
                }
            },
            title = { Text("Import iPhone backup") },
            text = {
                Column(
                    Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("${p.plan.pumpCount} pump sessions · ${p.plan.stashCount} stash events")
                    Text(
                        "Already present: ${p.duplicatePumps} pumps · ${p.duplicateStash} stash events. Conflicts: ${p.conflicts}."
                    )
                    Text(
                        "Inventory bags understood: ${p.plan.bags.size}. Other stash events remain available for export."
                    )
                    if (p.deletedPumps + p.deletedStash > 0)
                        Text(
                            "Previously deleted: ${p.deletedPumps} pumps · ${p.deletedStash} stash events. Merge keeps these deleted; confirmed Replace can restore them."
                        )
                    SharedImportNotice(sharedPreview, approveShared) { approveShared = it }
                    if (sharedPreview == null) Choices(listOf("Merge", "Replace"), mode) { mode = it }
                    Text(
                        if (sharedPreview != null)
                            "Review how these records will enter shared history."
                        else if (mode == "Merge")
                            "Existing imported IDs keep local edits. Conflicts reject the entire import."
                        else
                            "Replace removes all current sessions, bags, ledger, feeding/formula records and audits. ${currentFeedings.size} feeding records will be removed; iOS cannot restore them. First save a native v7 safety backup, then confirm."
                    )
                    Field("Source time zone", zone, { zone = it })
                    TextButton(
                        {
                            vm.launch {
                                busy = true
                                approveShared = false
                                try {
                                    withContext(Dispatchers.IO) {
                                        val plan = legacy.prepare(requireNotNull(text), ZoneId.of(zone))
                                        legacy.preview(plan) to legacy.sharedPreview(plan)
                                    }.let { (local, shared) ->
                                        preview = local
                                        sharedPreview = shared
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text("Apply time zone")
                    }
                    Text(
                        "Using ${p.plan.zone}. Source wall-clock times are interpreted in this zone, never as UTC. Choose the original zone if you have moved."
                    )
                    Toggle(
                        "Apply supported settings",
                        applySettings,
                        { applySettings = it },
                        "Unit, theme, storage durations, deep-freezer visibility and formula cost. No reminder schedules are activated.",
                    )
                    Text(
                        if (applySettings) "Supported preferences will change with this import."
                        else "Your current preferences will be kept."
                    )
                    p.plan.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(
                    {
                        if (mode == "Replace") {
                            replacement = ReplacementRequest(p, applySettings)
                            safetyExport.launch("pumping-safety-${LocalDate.now()}.json")
                        } else importLegacy(p, false, applySettings)
                    },
                    enabled =
                        !busy && zone == p.plan.zone && (sharedPreview?.let { approveShared } ?: (mode == "Replace" || p.conflicts == 0)),
                ) {
                    Text(if (mode == "Replace") "Save safety backup" else "Import")
                }
            },
            dismissButton = {
                TextButton(
                    {
                        text = null
                        preview = null
                    },
                    enabled = !busy,
                ) {
                    Text("Cancel")
                }
            },
        )
    val counts = nativeCounts
    if (text != null && p == null && counts != null)
        AlertDialog(
            onDismissRequest = {
                if (!busy) {
                    text = null
                    nativeCounts = null
                }
            },
            title = { Text("Import native backup?") },
            text = {
                Column {
                    Text(
                        "${counts.first} sessions · ${counts.second} bags · $nativeFeedingCount feedings. Identical records are skipped. Conflicts reject the complete import."
                    )
                    SharedImportNotice(sharedPreview, approveShared) { approveShared = it }
                    if ((sharedPreview?.deleted ?: 0) > 0) {
                        Toggle("Review restoring previously deleted records", reviewDeleted, { reviewDeleted = it })
                    }
                    if (sharedPreview == null) Choices(listOf("Merge","Replace"),mode) {mode=it}
                    if(mode=="Replace") Text("Replace removes all current records, including ${currentFeedings.size} feedings, formulas and withdrawal audits. Older files may contain no Feeding data. Save a native v7 safety backup before confirming.")
                    Toggle(
                        "Restore supported preferences",
                        applySettings,
                        { applySettings = it },
                        "Unit, theme, storage durations, deep-freezer visibility and formula cost, when saved in this backup.",
                    )
                }
            },
            confirmButton = {
                TextButton(
                    {
                        val selected = text!!
                        if(mode=="Replace") {
                            nativeSafety=NativeReplacementRequest(selected,applySettings)
                            nativeSafetyExport.launch("pumping-safety-${LocalDate.now()}.json")
                            return@TextButton
                        }
                        busy = true
                        vm.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    backup.import(selected, applyLegacySettings = applySettings, sharedConfirmed = sharedPreview?.linked == true && approveShared, restoreDeleted = reviewDeleted, reviewStamp = sharedPreview?.reviewStamp)
                                }
                                vm.app.reminders.restore(vm.app)
                                text = null
                                nativeCounts = null
                                vm.app.observability.diagnostic(Observation.BACKUP_IMPORT, ResultCode.SUCCESS)
                                status = "Native backup imported successfully."
                            } catch (failure: IllegalArgumentException) {
                                vm.app.observability.diagnostic(Observation.BACKUP_ERROR, ResultCode.INVALID, critical = true)
                                status = failure.message ?: "Native backup import failed."
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = !busy && (sharedPreview == null || approveShared),
                ) {
                    Text(if(mode=="Replace") "Save safety backup" else "Import")
                }
            },
            dismissButton = {
                TextButton(
                    {
                        text = null
                        nativeCounts = null
                    },
                    enabled = !busy,
                ) {
                    Text("Cancel")
                }
            },
        )
    nativeConfirmation?.let { request ->
        Confirm("Replace all native records?","Safety backup saved. This removes all current pump/stash/feeding/formula records and audits (${currentFeedings.size} current feedings), then restores the selected file. Older backups cannot restore Feeding data.",
            {nativeConfirmation=null}, {
                nativeConfirmation=null;busy=true
                vm.launch { try {
                    withContext(Dispatchers.IO){backup.import(request.text,request.preferences,replace=true,replaceConfirmed=true)}
                    vm.app.reminders.restore(vm.app);text=null;nativeCounts=null;status="Native replacement complete. Safety backup saved."
                } finally {busy=false} }
            })
    }
    replacementConfirm?.let { request ->
        Confirm(
            "Replace all records?",
            "Safety backup saved. This removes your current sessions, stash records, pump profiles, ${currentFeedings.size} feeding records, formulas and withdrawal audits (iOS cannot restore Feeding data), and imports ${request.preview.plan.pumpCount} pumps and ${request.preview.plan.stashCount} stash events. ${if(request.applySettings) "Supported preferences will also change." else "Preferences will be kept."}",
            { replacementConfirm = null },
            {
                replacementConfirm = null
                importLegacy(request.preview, true, request.applySettings)
            },
        )
    }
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


@Composable
private fun SharedImportNotice(preview: SharedImportPreview?, approved: Boolean, onApproval: (Boolean) -> Unit) {
    if (preview == null) return
    Text("${preview.newRecords} new · ${preview.duplicates} unchanged · ${preview.conflicts} conflicts · ${preview.deleted} previously deleted")
    Text("Accepted changes enter shared history. Conflicting versions remain available for review. Previously deleted records stay suppressed.")
    Text("Replacing records requires separating the dataset first.")
    Toggle("Approve import into shared history", approved, onApproval)
}


/**
 * Backup & restore entry points (followup 17 CP6): Import backup and Export backup are the emphasized actions; the
 * compatible .pumping export and the session CSV are secondary. The same launchers and flows as before (import preview,
 * Merge/Replace with a safety backup and confirmation, exports); there is no delete-all action.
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
