package app.pumping.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.pumping.R
import app.pumping.data.*
import app.pumping.ui.foundation.*
import java.time.LocalDate
import java.time.ZoneId

/**
 * Importing a backup (followup 23). What is in the file, then the two things that can be done with it, each named by its
 * effect: Merge into these records, and Replace all records. All numbers are measured ([ImportEffect]).
 */
@Composable
fun ImportPage(flow: ImportFlow, peerName: String?, onReviews: () -> Unit, onClose: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var preferences by rememberSaveable { mutableStateOf(false) }
    val safety = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) flow.safetyCancelled() else flow.saveSafety(preferences) { BackupFiles.write(resolver, uri, it) }
    }
    ImportContent(flow, peerName ?: "Your paired device", preferences, { preferences = it }, { safety.launch("pumping-safety-${LocalDate.now()}.json") }, onReviews, onClose)
}

@Composable
internal fun ImportContent(flow: ImportFlow, peer: String, preferences: Boolean, onPreferences: (Boolean) -> Unit, onReplace: () -> Unit, onReviews: () -> Unit, onClose: () -> Unit) {
    when (val step = flow.step) {
        null -> Unit
        // An import that is being stored always finishes, so there is no way back out of it.
        is ImportStep.Busy -> { BackHandler {}; AppPage("Import a backup", rememberScrollState(), null) { AppProgress(step.label) } }
        is ImportStep.Failed -> { BackHandler { onClose() }; AppPage("Import a backup", rememberScrollState(), onClose, backTag = "import-back") {
            StatusBanner(StatusKind.ERROR, "This file could not be imported", "Your records were not changed." +
                (step.reason?.let { "\n\n$it" } ?: "\n\nThe file may be damaged, or it is not a Pumping backup."))
            PrimaryButton("Close", onClose, Modifier.fillMaxWidth())
        } }
        is ImportStep.Done -> { BackHandler { onClose() }; ImportDone(step, peer, onReviews, onClose) }
        is ImportStep.Ready -> { BackHandler { onClose() }; ImportReady(flow, step, peer, preferences, onPreferences, onReplace, onClose) }
    }
}

@Composable
private fun ImportReady(flow: ImportFlow, step: ImportStep.Ready, peer: String, preferences: Boolean, onPreferences: (Boolean) -> Unit, onReplace: () -> Unit, onClose: () -> Unit) {
    val file = step.file; val preview = file.preview
    var restore by rememberSaveable(file) { mutableStateOf(false) }
    var approved by rememberSaveable(file) { mutableStateOf(false) }
    val merged = if (restore) preview.restore ?: preview.merge else preview.merge
    AppPage("Import a backup", rememberScrollState(), onClose, subtitle = if (file.iphone) "iPhone backup" else "Pumping backup", backTag = "import-back") {
        step.notice?.let { StatusBanner(StatusKind.INFO, it) }
        val shown = preview.merge ?: preview.replace
        if (shown != null) AppGroup("In this backup") {
            // Without a Merge there are no meaningful states, only what the file holds.
            shown.counts.forEach { (item, c) -> if (item != ImportItem.JOURNEY || c.added + c.differs > 0) row { ItemCount(item, c.total,
                if (preview.merge != null) c.words(restoring = restore) else null) } }
            if (file.unclearStash > 0) row(leading = false) { ContentRow { Note("${file.unclearStash} stash ${if (file.unclearStash == 1) "entry does" else "entries do"} not say what is left in the bag. " +
                "They are kept, but not counted as milk you have.") } }
        }
        if (file.iphone) TimeZone(file) { flow.useZone(it) }
        if (file.preferences) AppGroup("Preferences", footer = if (preferences) "Applies with either choice below, on this device only." else "Your preferences stay as they are.") {
            row { SwitchRow("Also use the backup's preferences", preferences, onPreferences,
                "Units, theme, storage times, deep freezer and formula cost" + if (file.iphone) ". Reminders are not turned on." else "", Icons.Outlined.Tune, Accent.INFO) }
        }
        AppGroup("Merge") { row(leading = false) { ContentRow {
            if (merged != null) {
                Headline("Keep your records and add what is missing")
                Lines(mergeLines(merged, preview.shared, peer, restore), "merge-effect")
                val nothing = merged.added == 0 && merged.reviews == 0 && !preferences
                if (preview.restore != null) AckRow(if (preview.merge!!.sum(ImportCounts::deleted) == 1) "Ask me in Conflict review about bringing the deleted record back" else "Ask me in Conflict review about bringing the deleted records back", restore, { restore = it }, "import-restore")
                if (preview.shared && !nothing) AckRow("Yes, share these records with ${if (peer == "Your paired device") "my paired device" else peer} too", approved, { approved = it }, "import-approve")
                PrimaryButton("Merge into these records", { flow.merge(approved, preferences, restore) }, Modifier.fillMaxWidth().testTag("import-merge"),
                    enabled = !nothing && (!preview.shared || approved))
                if (nothing) Note("There is nothing to merge.") else if (preview.shared && !approved) Note("Tick the box above first. Both devices always hold the same records.")
            } else {
                StatusBanner(StatusKind.WARNING, "This backup cannot be merged", "Merging never changes a record you already have, and it adds everything or nothing.")
                Lines(refusalLines(preview.refused ?: MergeRefused(emptyMap())), "merge-refused")
                Note("Your records were not changed. You can keep them as they are, or replace all of them below.")
            }
        } } }
        DangerZone { row(leading = false) { ContentRow {
            Headline("Start over with the backup")
            val replace = preview.replace
            if (replace == null) {
                Note("Not available while this device is paired: the other device would still have the old records. To replace everything, unpair first in Settings, under Synchronization.", "replace-unavailable")
                DestructiveButton("Replace all records", {}, Modifier.fillMaxWidth().testTag("import-replace"), enabled = false)
            } else {
                Text("Removes every record on this device, then adds the backup's records.", style = MaterialTheme.typography.bodyMedium)
                Lines(replaceLines(replace), "replace-effect")
                if (file.iphone && (replace.before[ImportItem.FEED] ?: 0) > 0) Note("iPhone backups contain no feeds, so this backup cannot bring yours back.")
                Note("You save a safety backup first, and confirm once more.")
                DestructiveButton("Replace all records", onReplace, Modifier.fillMaxWidth().testTag("import-replace"))
            }
        } } }
        if (file.notes.isNotEmpty()) Details(file.notes)
        SecondaryButton("Cancel", onClose, Modifier.fillMaxWidth().testTag("import-cancel"))
    }
    if (step.safetySaved && preview.replace != null) AppDialog("Replace all records?", { flow.keepRecords() }, listOf(
        DialogAction("Replace all records", ActionKind.DESTRUCTIVE) { flow.replace() },
        DialogAction("Keep my records", ActionKind.SECONDARY) { flow.keepRecords() },
    ), icon = Icons.Outlined.WarningAmber, iconTint = LocalAppRoles.current.destructive, tag = "replace-dialog") {
        Text("Your safety backup is saved. To undo this later, import that file and choose Replace all records.", style = MaterialTheme.typography.bodyLarge)
        Lines(replaceLines(preview.replace), "replace-confirm")
        Note(if (preferences) "The backup's preferences are used too." else "Your preferences stay as they are.")
    }
}

@Composable
private fun ImportDone(d: ImportStep.Done, peer: String, onReviews: () -> Unit, onClose: () -> Unit) {
    val shared = d.file.preview.shared
    AppPage("Import a backup", rememberScrollState(), onClose, backTag = "import-back") {
        StatusBanner(StatusKind.SUCCESS, doneTitle(d), when {
            d.replaced -> "This device now has ${d.effect.after.words().ifEmpty { "no records" }}. Your safety backup has the old ones."
            shared && d.effect.added > 0 -> "$peer gets the additions the next time both devices synchronize."
            else -> "Your existing records were not changed."
        })
        if (d.effect.reviews > 0) StatusBanner(StatusKind.WARNING, if (d.effect.reviews == 1) "1 item needs your decision" else "${d.effect.reviews} items need your decision",
            "Until then your own records stay in use.", "Open Conflict review", onReviews)
        if (!d.replaced) AppGroup("What happened to the backup's records") {
            d.effect.counts.forEach { (item, c) -> if (c.total > 0 && (item != ImportItem.JOURNEY || c.added + c.differs > 0)) row { ItemCount(item, c.total, c.words(done = true)) } }
        }
        PrimaryButton("Done", onClose, Modifier.fillMaxWidth().testTag("import-done"))
    }
}

@Composable
private fun ItemCount(item: ImportItem, total: Int, detail: String?) {
    FactRow(when { item == ImportItem.JOURNEY -> item.title(); total == 0 -> "No ${item.title().lowercase()}"; else -> item.words(total) },
        detail?.ifEmpty { null }, item.icon(), item.accent(), "count-${item.name}")
}

@Composable
private fun ImportItem.icon(): ImageVector = when (this) {
    ImportItem.PUMP -> Icons.Outlined.WaterDrop
    ImportItem.FEED -> ImageVector.vectorResource(R.drawable.ic_feeding_bottle)
    ImportItem.BAG -> Icons.Outlined.AcUnit
    ImportItem.SAVED_PUMP -> Icons.Outlined.Build
    ImportItem.FORMULA -> Icons.Outlined.LocalDrink
    ImportItem.JOURNEY -> Icons.Outlined.Flag
}
private fun ImportItem.accent() = when (this) { ImportItem.BAG -> Accent.ALT; ImportItem.FORMULA, ImportItem.JOURNEY -> Accent.INFO; else -> Accent.PRIMARY }

/** iPhone files hold clock times without a zone. */
@Composable
private fun TimeZone(file: OpenedBackup, onUse: (ZoneId) -> Unit) {
    var zone by rememberSaveable(file) { mutableStateOf(file.zone.orEmpty()) }
    val parsed = runCatching { ZoneId.of(zone.trim()) }.getOrNull()
    AppGroup("Where was the iPhone?", footer = "The file has clock times but no time zone. They are read as ${file.zone} times.") { row(leading = false) { ContentRow {
        AppTextField("Time zone", zone, { zone = it }, helper = "Change it only if the iPhone was in another time zone.",
            error = if (parsed == null) "Not a time zone. Example: America/Denver" else null, tag = "import-zone")
        if (parsed != null && parsed.id != file.zone) SecondaryButton("Use this time zone", { onUse(parsed) }, Modifier.fillMaxWidth())
    } } }
}

@Composable
private fun Details(notes: List<String>) {
    var open by rememberSaveable { mutableStateOf(false) }
    if (!open) AppTextButton("What an iPhone backup cannot carry over", { open = true })
    else AppGroup("What an iPhone backup cannot carry over") { notes.forEach { row(leading = false) { ContentRow { Note(it) } } } }
}

@Composable
private fun Headline(text: String) = Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

@Composable
private fun Lines(lines: List<String>, tag: String) = Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun Note(text: String, tag: String = "") = Text(text, Modifier.testTag(tag), style = MaterialTheme.typography.bodyMedium, color = LocalAppRoles.current.supporting)
