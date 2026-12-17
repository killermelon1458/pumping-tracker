package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/* Every interaction type in its relevant states. All handlers are simulated. */

@Composable
internal fun GalleryPage(lab: LabState, back: () -> Unit) {
    val d = lab.demo
    var decision by remember { mutableStateOf(false) }
    var destructive by remember { mutableStateOf(false) }
    var destructiveConfirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(busy) { if (busy) { kotlinx.coroutines.delay(1_500); busy = false } }
    LabPage("Component gallery", lab.scroll(LabRoute.GALLERY), back) {
        Section("Buttons", "Filled: the main action. Outlined: an independent secondary action. Text: a low-emphasis contextual action.")
        AppGroup { row(leading = false) { ContentRow {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("Save", { d.lastOutcome = "Save pressed." })
                PrimaryButton("Disabled", {}, enabled = false)
                PrimaryButton("Check", { busy = true }, busy = busy, busyText = "Checking…")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Export", { d.lastOutcome = "Export pressed." }, icon = Icons.Outlined.IosShare)
                SecondaryButton("Disabled", {}, enabled = false)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                AppTextButton("Show details", { d.lastOutcome = "Text button pressed." })
                AppTextButton("Disabled", {}, enabled = false)
                AppIconButton(Icons.Outlined.Refresh, "Refresh", { d.lastOutcome = "Refresh pressed." })
                AppIconButton(Icons.Outlined.Share, "Share (disabled)", {}, enabled = false)
            }
            Text("Destructive", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DestructiveButton("Delete…", { destructive = true })
                DestructiveButton("Delete", {}, filled = true, enabled = false)
            }
        } } }

        Section("Text and links", "A sentence is not a control. Links inside prose are underlined; actions are buttons.")
        AppGroup { row(leading = false) { ContentRow {
            Text("Ordinary explanation reads as plain text and does nothing when tapped.", style = MaterialTheme.typography.bodyMedium)
            LinkText("Inline document link: see the ", "Privacy Policy", " for details.", { lab.open(LabRoute.DOC_PRIVACY) })
        } } }

        Section("Selection")
        AppGroup {
            row { SwitchRow("On", d.gallerySwitch, { d.gallerySwitch = it }, "Whole row toggles; the thumb shows a check", Icons.Outlined.ToggleOn) }
            row { SwitchRow("Disabled with a fix", false, {}, "Needs a prerequisite", Icons.Outlined.ToggleOff, enabled = false,
                reason = "Turn on the switch above first.", resolveLabel = "Turn it on", resolve = { d.gallerySwitch = true }) }
            row { SwitchRow("Not applicable", true, {}, "Inapplicable right now", Icons.Outlined.Block, enabled = false,
                reason = "Pause is unavailable because synchronization is already paused.") }
            row(leading = false) { ChoiceRow("Connected choice") {
                ChoiceGroup(listOf("Day", "Week", "Month"), d.gallerySegment, { it }, { d.gallerySegment = it }, tag = "gallery-segment") } }
            row(leading = false) { RadioRows(listOf("Start" to "Radio rows for longer options", "End" to null), d.galleryRadio) { d.galleryRadio = it } }
            row(leading = false) { ContentRow {
                Text("Chips: several can be selected", style = MaterialTheme.typography.bodyMedium)
                MultiChoice(listOf("Pump", "Feeding", "Stash"), { it in d.galleryChips },
                    { chip -> d.galleryChips = if (chip in d.galleryChips) d.galleryChips - chip else d.galleryChips + chip }, tag = "gallery-chip")
            } }
        }

        Section("Text fields")
        AppGroup { row(leading = false) { ContentRow {
            AppTextField("Device name", d.galleryField, { d.galleryField = it.take(48) }, "Shown on the paired device",
                error = if (d.galleryField.isBlank()) "Enter a name" else null)
            AppTextField("Server address", "https://relay.example.org", {}, "Checking…", busy = true)
            AppTextField("Disabled field", "Unavailable while paused", {}, "Resume to edit", enabled = false)
            AppTextField("Amount", "12..5", {}, "", error = "Enter a number such as 4.5")
        } } }

        Section("Status and progress", "Status is shown with icon and words, never color alone, and is not tappable.")
        AppGroup { row(leading = false) { ContentRow {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusChip(StatusKind.SUCCESS, "Synced")
                StatusChip(StatusKind.SUCCESS, "Last synced 9:41 AM")
                StatusChip(StatusKind.INFO, "Syncing", busy = true)
                StatusChip(StatusKind.PENDING, "3 waiting to send")
                StatusChip(StatusKind.PAUSED, "Paused")
                StatusChip(StatusKind.WARNING, "1 to review")
            }
            AppProgress("Sending changes: 2 of 5", 2, 5)
            AppProgress("Checking the other device…")
            StatusBanner(StatusKind.INFO, "Information", "Neutral facts about the current state.")
            StatusBanner(StatusKind.WARNING, "Warning", "Something needs attention soon.", "Review") { d.lastOutcome = "Review pressed." }
            StatusBanner(StatusKind.ERROR, "Error", "The action failed. Records are safe.", "Try again") { d.lastOutcome = "Try again pressed." }
            StatusBanner(StatusKind.SUCCESS, "Success", "The change was applied.")
        } } }

        Section("Dialogs")
        AppGroup { row(leading = false) { ContentRow {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Two-action decision", { decision = true })
                SecondaryButton("Three-action disclosure", { d.disclosureOpen = true })
                DestructiveButton("Destructive with confirmation", { destructive = true })
            }
            Text("Remote authorization result (demo): ${d.authorization.name.lowercase()}", style = MaterialTheme.typography.bodySmall,
                color = LocalAppRoles.current.supporting)
        } } }

        Section("Conflict preview", "Read only. No resolver is connected.")
        ConflictPreview()
    }
    if (decision) AppDialog("Discard changes?", { decision = false }, listOf(
        DialogAction("Keep editing", ActionKind.TEXT) { decision = false },
        DialogAction("Discard", ActionKind.PRIMARY) { decision = false; d.lastOutcome = "Changes discarded (demo)." },
    ), tag = "decision-dialog") { Text("Your edits to this session will be lost.") }
    if (destructive) AppDialog("Delete this bag?", { destructive = false }, listOf(
        DialogAction("Cancel", ActionKind.TEXT) { destructive = false },
        DialogAction("Continue", ActionKind.SECONDARY) { destructive = false; destructiveConfirm = true },
    ), icon = Icons.Outlined.WarningAmber, iconTint = LocalAppRoles.current.destructive, tag = "gallery-delete-1") {
        Text("Bag 12 and its withdrawal history will be removed.")
    }
    if (destructiveConfirm) AppDialog("Delete Bag 12 permanently?", { destructiveConfirm = false }, listOf(
        DialogAction("Keep bag", ActionKind.SECONDARY) { destructiveConfirm = false },
        DialogAction("Delete bag", ActionKind.DESTRUCTIVE) { destructiveConfirm = false; d.lastOutcome = "Deletion simulated." },
    ), icon = Icons.Outlined.DeleteForever, iconTint = LocalAppRoles.current.destructive, tag = "gallery-delete-2") {
        Text("This cannot be undone.")
    }
}

@Composable
private fun Section(title: String, note: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = LocalAppRoles.current.supporting)
    }
}

@Composable
private fun ConflictPreview() {
    val rows = listOf(
        Triple("Start", "9:05 AM", "9:05 AM"),
        Triple("Duration", "18 min", "20 min"),
        Triple("Amount", "4.5 oz", "4.5 oz"),
        Triple("Notes", "—", "Left side only"),
    )
    AppGroup { row(leading = false) { ContentRow {
        Row { Text("Field", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Text("This device", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Text("Other device", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge) }
        rows.forEach { (field, a, b) ->
            val differs = a != b
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(field, style = MaterialTheme.typography.bodyMedium)
                    if (differs) Text("Differs", style = MaterialTheme.typography.labelSmall, color = LocalAppRoles.current.warning)
                }
                Text(a, Modifier.weight(1f), fontWeight = if (differs) FontWeight.Bold else null)
                Text(b, Modifier.weight(1f), fontWeight = if (differs) FontWeight.Bold else null)
            }
        }
    } } }
}

