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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/*
 * Permanent development Component Gallery (followup 16): every shared component in its variants and states, the
 * appearance controls and behavior, and adaptive examples. It renders in the app's real appearance; the only override
 * is the labelled density demo, and the side-by-side style comparisons are explicitly isolated. All handlers are
 * simulated. New shared components are added here as part of the GUI standard (docs/gui/GUI_STANDARD.md).
 */

@Composable
internal fun GalleryPage(lab: LabState, back: () -> Unit) {
    val d = lab.demo
    var decision by remember { mutableStateOf(false) }
    var destructive by remember { mutableStateOf(false) }
    var destructiveConfirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(busy) { if (busy) { kotlinx.coroutines.delay(1_500); busy = false } }
    var palette by remember { mutableStateOf(ProductPalette.PINK) }
    var surface by remember { mutableStateOf(LightSurface.LINEN) }
    var groups by remember { mutableStateOf(GroupLayout.HYBRID) }
    var long by remember { mutableStateOf(LONG_LABELS[0]) }
    var six by remember { mutableStateOf("2 h") }
    var three by remember { mutableStateOf(false) }
    var ack by remember { mutableStateOf(false) }
    LabPage("Component gallery", lab.scroll(LabRoute.GALLERY), back, subtitle = "Shared components in the app's current appearance") {
        AppGroup("Demo override", footer = "Density is a development-only option. Everything else follows Settings → Appearance.") {
            row(leading = false) { ChoiceRow("Density") {
                ChoiceGroup(UiDensity.entries, lab.density, { it.label }, { lab.density = it }, tag = "gallery-density", tagKey = { it.name })
            } }
        }

        Section("Rows and groups", "Custom grouped rows (owner preference). Group and icon style come from Appearance.")
        AppGroup("Example group", footer = "Footer text explains a group.") {
            row { NavRow("Navigation row", "Opens a page", Icons.Outlined.Tune, Accent.PRIMARY, value = "Value", tag = "gallery-nav") { d.lastOutcome = "Navigation row pressed." } }
            row { InfoRow("Information row", "Read only", Icons.Outlined.Info, Accent.INFO) }
            row { NavRow("Selected row", "Marks the page shown beside a list", Icons.Outlined.CheckCircle, Accent.SUCCESS, selected = true) {} }
        }
        AppGroup("Managed items", footer = "A list of the user's items: a whole-row add tile, then compact rows whose actions sit on the right when there is room and beneath the name otherwise. State an action's consequence here.") {
            row { AddRow("Add new item", "Whole row adds", "gallery-add") { d.lastOutcome = "Add row pressed." } }
            row { ItemRow("Synthetic item", "Type · brand", Icons.Outlined.WaterDrop, Accent.PRIMARY, "gallery-item", listOf(
                RowAction("Edit", "gallery-item-edit") { d.lastOutcome = "Edit pressed." },
                RowAction("Archive", "gallery-item-archive", "Archive Synthetic item. Past records keep it.") { d.lastOutcome = "Archive pressed." },
            )) { d.lastOutcome = "Item opened." } }
        }
        Text("Group styles side by side (isolated comparison)", style = MaterialTheme.typography.labelLarge)
        GroupLayout.entries.forEach { l ->
            CompositionLocalProvider(LocalGroupTreatment provides groupTreatment(l)) {
                AppGroup(l.label) {
                    row { InfoRow("First row", "A", Icons.Outlined.WaterDrop, Accent.PRIMARY) }
                    row { InfoRow("Second row", "B", Icons.Outlined.AcUnit, Accent.ALT) }
                }
            }
        }
        Text("Icon styles side by side (isolated comparison)", style = MaterialTheme.typography.labelLarge)
        IconStyle.entries.forEach { style ->
            CompositionLocalProvider(LocalIconStyle provides style) {
                AppGroup(style.label) {
                    row { InfoRow("Primary · alternate", "", Icons.Outlined.WaterDrop, Accent.PRIMARY) }
                    row { InfoRow("Success · information", "", Icons.Outlined.CheckCircle, Accent.SUCCESS) }
                    row { InfoRow("Warning keeps its color", "", Icons.Outlined.WarningAmber, Accent.WARNING) }
                }
            }
        }

        Section("Appearance controls", "Interactive samples (local to this page; Settings is not changed)")
        AppGroup { row(leading = false) { ContentRow {
            PaletteSwatches(palette, LocalAppRoles.current.dark, { palette = it }, tag = "gallery-palette")
            LightSurfaceRows(surface, palette, { surface = it }, tag = "gallery-light")
            GroupStyleChoice(groups, { groups = it }, tag = "gallery-layout")
        } } }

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
            LinkText("Inline document link: see the ", "Privacy Policy", " for details.", { d.lastOutcome = "In the app this opens the document." })
        } } }

        Section("Selection")
        AppGroup {
            row { FactRow("7 pumps", "1 new · 6 already here", Icons.Outlined.WaterDrop) }
            row { SwitchRow("On", d.gallerySwitch, { d.gallerySwitch = it }, "Whole row toggles; the thumb shows a check", Icons.Outlined.ToggleOn) }
            row { SwitchRow("Disabled with a fix", false, {}, "Needs a prerequisite", Icons.Outlined.ToggleOff, enabled = false,
                reason = "Turn on the switch above first.", resolveLabel = "Turn it on", resolve = { d.gallerySwitch = true }) }
            row { SwitchRow("Not applicable", true, {}, "Inapplicable right now", Icons.Outlined.Block, enabled = false,
                reason = "Pause is unavailable because synchronization is already paused.") }
            row(leading = false) { ChoiceRow("Connected choice") {
                ChoiceGroup(listOf("Day", "Week", "Month"), d.gallerySegment, { it }, { d.gallerySegment = it }, tag = "gallery-segment") } }
            row(leading = false) { ChoiceRow("Long translated labels (measured fallback)") {
                ChoiceGroup(LONG_LABELS, long, { it }, { long = it }, tag = "gallery-long") } }
            row(leading = false) { ChoiceRow("Six options") {
                ChoiceGroup(listOf("1 h", "1.5 h", "2 h", "2.5 h", "3 h", "4 h"), six, { it }, { six = it }, tag = "gallery-six") } }
            row(leading = false) { RadioRows(listOf("Start" to "Radio rows for longer options", "End" to null), d.galleryRadio) { d.galleryRadio = it } }
            row(leading = false) { ContentRow { AckRow("Independent acknowledgment, initially unchecked", ack, { ack = it }, "gallery-ack") } }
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
            PrerequisiteNote("Explains why a control is unavailable and how to resolve it.", "Resolve", { d.lastOutcome = "Resolve pressed." }, indented = false)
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
                SecondaryButton("Three actions", { three = true })
                DestructiveButton("Destructive with confirmation", { destructive = true })
            }
        } } }

        Section("Danger zone", "Consequential actions are set apart and each needs its own confirmation.")
        DangerZone {
            row(leading = false) { ContentRow { DestructiveButton("Delete demo data…", { destructive = true }) } }
        }

        Section("Forms", "Draft, field validation, Cancel and Discard, single save, rotation and resize")
        AppGroup { row { NavRow("Form pattern", "${d.formSaves.size} saved in this demo", Icons.Outlined.EditNote, Accent.ALT,
            tag = "nav-Form pattern") { lab.open(LabRoute.FORM_DEMO) } } }

        Section("Adaptive", "Decided from measured space and text size, never from the device")
        AppGroup { row(leading = false) { ContentRow {
            val space = rememberWindowSpace()
            Text("This window: ${space.width.value.toInt()} × ${space.height.value.toInt()} dp · ${space.widthClass.name.lowercase()} · " +
                "font ${"%.1f".format(LocalDensity.current.fontScale)} · ${if (space.twoPane) "two panes" else "one pane"} for list and detail",
                style = MaterialTheme.typography.bodyMedium)
            Text("Readable content is capped at 640 dp and centered on wide windows (AdaptivePane).",
                style = MaterialTheme.typography.bodySmall, color = LocalAppRoles.current.supporting)
        } } }

        Section("Conflict preview", "Read only. No resolver is connected.")
        ConflictPreview()
    }
    if (three) AppDialog("Choose how to continue", { three = false }, listOf(
        DialogAction("Continue", ActionKind.PRIMARY) { three = false; d.lastOutcome = "Continue pressed." },
        DialogAction("Use another option", ActionKind.SECONDARY) { three = false; d.lastOutcome = "Alternative pressed." },
        DialogAction("Cancel", ActionKind.TEXT) { three = false },
    ), tag = "three-dialog") { Text("Three actions stack as full-width buttons. The body scrolls; the actions stay visible.") }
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

/** Synthetic long labels (German-length words) for layout stress; not product strings. */
internal val LONG_LABELS = listOf("Standardeinstellung", "Benachrichtigungen", "Automatisch")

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

