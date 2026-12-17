package app.pumping.ui.lab

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.pumping.data.BreastfeedingStatus
import app.pumping.data.FeedingSource
import app.pumping.data.PhaseKind
import app.pumping.data.PowerPumpStatus
import app.pumping.data.Settings
import app.pumping.data.displayLabel
import app.pumping.domain.BottleField
import app.pumping.domain.EditorKind
import app.pumping.domain.TimeField
import app.pumping.domain.Volume
import app.pumping.domain.dayOf
import app.pumping.domain.durationSeconds
import app.pumping.domain.expiry
import app.pumping.domain.nextReminder
import app.pumping.domain.pumpElapsedText
import app.pumping.ui.EditorLayoutState
import app.pumping.ui.EditorSections
import app.pumping.ui.LocalEditorInteraction
import app.pumping.ui.SessionTimestamp
import app.pumping.ui.quantity
import app.pumping.ui.rememberDetachedEditorLayout

/* ---------- Shared form scaffolding (lab wrappers, so the component style applies) ---------- */

@Composable
internal fun rememberLabLayout(t: LabTracking, kind: EditorKind): EditorLayoutState {
    val store = t.layouts
    return rememberDetachedEditorLayout(kind, store.saved.getValue(kind), store.draft.getValue(kind), store.mode.getValue(kind)) {}
}

/** Cancel | unit | title | Save, falling back to two rows on narrow widths or large fonts. Mirrors EditorHeader. */
@Composable
private fun FormHeader(title: String, unit: String?, toggleUnit: (() -> Unit)?, cancel: () -> Unit, save: () -> Unit, enabled: Boolean, unitEnabled: Boolean) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        // One row when Cancel, unit, title and Save fit (about 320dp at font scale 1); otherwise two rows.
        val narrow = maxWidth.value / LocalDensity.current.fontScale < 320f
        val unitButton: @Composable () -> Unit = {
            if (unit != null && toggleUnit != null) OutlinedButton(toggleUnit, Modifier.size(48.dp).testTag("form-unit")
                .semantics { contentDescription = "Input unit $unit. Switch unit" }, enabled = unitEnabled, shape = CircleShape,
                contentPadding = PaddingValues(0.dp)) { Text(unit, style = MaterialTheme.typography.labelMedium) }
        }
        val titleText: @Composable (Modifier) -> Unit = {
            Text(title, it.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
        if (narrow) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                LabTextButton("Cancel", cancel); Spacer(Modifier.weight(1f)); LabPrimaryButton("Save", save, enabled = enabled)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                titleText(Modifier.weight(1f)); unitButton()
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LabTextButton("Cancel", cancel); unitButton(); titleText(Modifier.weight(1f)); LabPrimaryButton("Save", save, enabled = enabled)
        }
    }
}

/** Editor page: sticky header, one scroll container (shared with the section drag), footer with layout and style. */
@Composable
private fun FormScaffold(
    lab: LabState, title: String, layout: EditorLayoutState, unit: String?, toggleUnit: (() -> Unit)?,
    cancel: () -> Unit, save: () -> Unit, saveEnabled: Boolean, tag: String, content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler { if (layout.editing) layout.cancel() else cancel() }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding().imePadding().testTag(tag)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Design lab form · records are synthetic", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                color = LocalLabRoles.current.supporting)
            DemoBadge()
        }
        FormHeader(title, unit, toggleUnit, { if (layout.editing) layout.cancel() else cancel() }, save, saveEnabled && !layout.editing, !layout.editing)
        if (layout.editing) LayoutToolbar(layout)
        Box(Modifier.fillMaxWidth().weight(1f).onGloballyPositioned { layout.viewport = it.boundsInWindow() }, contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxSize().verticalScroll(layout.scroll).padding(16.dp).testTag("form-scroll"),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                content()
                if (!layout.editing) Column(Modifier.fillMaxWidth().testTag("form-footer"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = LocalLabRoles.current.divider)
                    LayoutToolbar(layout)
                    Selector("Time picker", app.pumping.domain.TimePickerStyle.entries, lab.tracking.pickerStyle, { it.label }, "form-picker-style") {
                        lab.tracking.pickerStyle = it }
                    Text("Component style", style = MaterialTheme.typography.labelLarge)
                    ComponentStyleChoice(lab, tag = "form-components")
                }
            }
        }
    }
}

/** Layout customization for one form. Applies to the lab's in-memory layout only (no settings are written). */
@Composable
private fun LayoutToolbar(layout: EditorLayoutState) {
    val hidden = layout.arrangement.hidden
    if (!layout.editing) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Form layout", style = MaterialTheme.typography.labelLarge)
            Text(if (hidden.isEmpty()) "All sections shown" else "${hidden.size} hidden: " +
                hidden.joinToString { id -> layout.kind.sections.first { it.id == id }.title },
                style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting, modifier = Modifier.testTag("layout-hidden-summary"))
        }
        LabSecondaryButton("Edit layout", { layout.begin() }, icon = Icons.Outlined.DashboardCustomize)
    } else Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("layout-toolbar"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Drag a section by its handle, or use Up and Down. Untick to hide a section; required sections stay visible.",
            style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LabTextButton("Reset to default", { layout.reset() })
            LabTextButton("Cancel", { layout.cancel() })
            LabPrimaryButton("Done", { layout.done() })
        }
    }
}

@Composable
private fun FormCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(LocalLabTokens.current.outerCorner), color = LocalLabRoles.current.group) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun FormSwitch(label: String, checked: Boolean, change: (Boolean) -> Unit, detail: String? = null, enabled: Boolean = true) {
    val interactive = enabled && LocalEditorInteraction.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = interactive, role = Role.Switch, onValueChange = change).testTag("form-switch-$label"),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
        }
        Switch(checked, null, enabled = interactive)
    }
}

@Composable
private fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleMedium)

@Composable
private fun Note(text: String, tag: String? = null) = Text(text, style = MaterialTheme.typography.bodySmall,
    color = LocalLabRoles.current.supporting, modifier = if (tag != null) Modifier.testTag(tag) else Modifier)

@Composable
private fun ErrorText(text: String, tag: String) = Text(text, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag(tag))

/** A dropdown selector rendered with the lab's secondary button. */
@Composable
private fun <T> Selector(label: String, options: List<T>, selected: T, name: (T) -> String, tag: String, change: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Text(label, style = MaterialTheme.typography.labelLarge)
    Box {
        LabSecondaryButton(name(selected), { open = true }, Modifier.fillMaxWidth().testTag(tag), enabled = LocalEditorInteraction.current)
        DropdownMenu(open, { open = false }) {
            options.forEach { o -> DropdownMenuItem(text = { Text(name(o)) }, onClick = { change(o); open = false }, modifier = Modifier.testTag("$tag-${name(o)}")) }
        }
    }
}

/** Simple decimal input with the field's commit rule. */
@Composable
private fun Amount(label: String, value: String, change: (String) -> Unit, tag: String = "field-$label", error: String? = null) =
    LabTextField(label, Volume.editorDisplay(value), change, null, error = error, keyboard = KeyboardType.Decimal, tag = tag)

/* ---------- Log pump ---------- */

@Composable
internal fun PumpLogPage(lab: LabState, back: () -> Unit) {
    val t = lab.tracking
    val d = t.pumpDraft ?: run { LaunchedEffect(Unit) { back() }; return }
    val s = t.settings(lab.demo)
    val layout = rememberLabLayout(t, EditorKind.PUMP)
    var expanded by remember { mutableStateOf<LabTimeTarget?>(null) }
    var discard by remember { mutableStateOf(false) }
    var future by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var removePhases by remember { mutableStateOf<PowerPumpStatus?>(null) }
    var timingExpanded by remember { mutableStateOf(d.hasDetails) }
    val existing = d.existing
    fun close() { t.pumpDraft = null; back() }
    fun cancel() { if (d.dirty) discard = true else close() }
    fun save() {
        if (d.timing.end > LabClock.now() && !future) { if (d.build(s) != null) future = true; return }
        future = false
        if (t.savePump(d, s, LabClock.now()) != null) back()
    }
    val recorded = buildSet {
        if (existing != null) {
            if (existing.breastfedBefore != BreastfeedingStatus.UNKNOWN) add("breastfeeding")
            if (existing.powerStatus == PowerPumpStatus.POWER || d.hasDetails) add("power")
            if (existing.pumpProfileId != null) add("pump")
            if (existing.notes.isNotEmpty()) add("notes")
            if (t.bags.any { it.sourceSession == existing.id }) add("stash")
        }
    }
    FormScaffold(lab, if (existing == null) "Log Pump" else "Edit Pump", layout, d.unit, { d.toggleUnit() }, ::cancel, ::save,
        expanded == null && d.output()?.let { it > 0 || d.noMilk } == true, tag = "pump-form") {
        EditorSections(layout, recorded, "Recorded information") { section ->
            when (section) {
                "timing" -> FormCard {
                    if (d.hasDetails) {
                        val records = runCatching { d.phases.map { it.kind to it.seconds() } }.getOrNull()
                        if (records != null) {
                            Text("Pumping time: ${pumpElapsedText(records.filter { it.first == PhaseKind.PUMP }.sumOf { it.second } * 1000)}")
                            Text("Total elapsed time: ${pumpElapsedText(records.sumOf { it.second } * 1000)}")
                        }
                        Note("Pumping time excludes rests; total elapsed time includes them.")
                    } else LabTextField("Duration (minutes)", d.duration, { v -> d.duration = v; d.timingError = null
                        runCatching { durationSeconds(v) }.getOrNull()?.let { if (it != d.timing.seconds) d.editTime(TimeField.DURATION, it, s); d.duration = v } },
                        null, keyboard = KeyboardType.Decimal, onCommit = { d.commitDuration(s) }, tag = "pump-duration")
                    if (!d.hasDetails && (!d.elapsedKnown || (d.power == PowerPumpStatus.POWER && !d.timed)))
                        Note("Duration is active pumping time; actual total elapsed time is not recorded.")
                    SessionTimestamp("Start", d.timing.start, s, expanded == LabTimeTarget.START, true, { expanded = null },
                        { expanded = if (expanded == LabTimeTarget.START) null else LabTimeTarget.START }, { expanded = null }) { d.editTime(TimeField.START, it, s) }
                    SessionTimestamp("End", d.timing.end, s, expanded == LabTimeTarget.END, true, { expanded = null },
                        { expanded = if (expanded == LabTimeTarget.END) null else LabTimeTarget.END }, { expanded = null }) { d.editTime(TimeField.END, it, s) }
                    d.timingError?.let { ErrorText(it, "pump-timing-error") }
                    if (d.timed) Note("Active duration excludes pauses. Start and end retain the full session span.")
                }
                "power" -> FormCard {
                    FormSwitch("Power Pump", d.power == PowerPumpStatus.POWER, { on ->
                        val next = if (on) PowerPumpStatus.POWER else PowerPumpStatus.NORMAL
                        if (!on && d.phases.isNotEmpty()) removePhases = next else d.power = next
                    }, if (d.power == PowerPumpStatus.UNKNOWN) "Not specified for this historical record" else null)
                    if (existing != null && d.power != PowerPumpStatus.UNKNOWN) LabTextButton("Mode not specified", {
                        if (d.phases.isNotEmpty()) removePhases = PowerPumpStatus.UNKNOWN else d.power = PowerPumpStatus.UNKNOWN })
                    if (d.power == PowerPumpStatus.POWER) {
                        LabTextButton(if (timingExpanded) "Hide timing details" else "Timing details (optional)", { timingExpanded = !timingExpanded })
                        if (timingExpanded) PhaseEditor(d)
                    }
                }
                "breastfeeding" -> FormCard {
                    Heading("Breastfed before pumping?")
                    SegmentedChoice(BreastfeedingStatus.entries, d.breastfed, { it.displayLabel() }, { d.breastfed = it }, tag = "pump-breastfed")
                }
                "pump" -> FormCard {
                    Selector("Pump", listOf(null) + t.pumps.map { it.id }, d.pumpId, { id -> t.pumps.firstOrNull { it.id == id }?.nickname ?: "Unspecified" },
                        "pump-selector") { d.pumpId = it }
                    LabTextButton("Manage Pumps", { lab.demo.lastOutcome = "Pump management is not part of this preview. The demo has two synthetic pumps." },
                        enabled = LocalEditorInteraction.current)
                }
                "milk" -> FormCard {
                    FormSwitch("No milk expressed", d.noMilk, { d.noMilk = it })
                    if (!d.noMilk) {
                        if (d.split) {
                            Amount("Left Breast (${d.unit})", d.left, { d.left = it })
                            Amount("Right Breast (${d.unit})", d.right, { d.right = it })
                            Text("Total: ${d.output()?.let { quantity(it, s) } ?: "—"}", Modifier.testTag("pump-split-total"))
                        } else Amount("Volume (${d.unit})", d.total, { d.total = it }, tag = "pump-volume")
                        FormSwitch("Track each breast separately", d.split, { d.split = it })
                    }
                }
                "stash" -> FormCard {
                    val previous = existing?.let { e -> t.bags.filter { it.sourceSession == e.id }.sumOf { it.volume } } ?: 0L
                    if (previous > 0) Text("Previously stashed: ${quantity(previous, s)}. Existing bags keep their inventory history.")
                    FormSwitch("Stash It", d.stash, { on -> d.stash = on
                        if (on && d.allocations == listOf(LabAllocation())) d.output()?.let { out ->
                            d.allocations = listOf(LabAllocation(Volume.format(maxOf(0, out - previous), d.unit, 5))) } })
                    if (d.stash) {
                        Note("Allocate up to your measured output. These are new bags.")
                        d.allocations.forEachIndexed { i, a ->
                            Text("Bag allocation ${i + 1}", color = MaterialTheme.colorScheme.secondary)
                            Amount("Quantity (${d.unit})", a.amount, { v -> d.allocations = d.allocations.toMutableList().also { it[i] = a.copy(amount = v) } },
                                tag = "pump-bag-$i")
                            SegmentedChoice(if (s.deep) listOf("Fridge", "Freezer", "Deep Freezer") else listOf("Fridge", "Freezer"), a.location, { it },
                                { v -> d.allocations = d.allocations.toMutableList().also { it[i] = a.copy(location = v) } }, tag = "pump-bag-$i-location")
                            Note("Estimated expiry: ${dayOf(expiry(d.timing.end, s.days(a.location)))}")
                        }
                        Row {
                            LabTextButton("+ Add bag", { d.allocations = d.allocations + LabAllocation() })
                            if (d.allocations.size > 1) LabTextButton("Remove last", { d.allocations = d.allocations.dropLast(1) })
                        }
                    }
                }
                "reminder" -> FormCard {
                    FormSwitch("Next Pump", d.reminder, { d.reminder = it }, "Demo: configured only; nothing is scheduled")
                    if (d.reminder) {
                        SessionTimestamp("Remind at", d.remindAt, s, expanded == LabTimeTarget.REMIND, true, { expanded = null },
                            { expanded = if (expanded == LabTimeTarget.REMIND) null else LabTimeTarget.REMIND }, { expanded = null }) {
                            d.remindAt = it; d.customReminder = true }
                        Row { listOf(15, 30, 60).forEach { m -> LabTextButton("+$m min", { d.remindAt += m * 60_000L; d.customReminder = true }) } }
                    }
                }
                "notes" -> LabTextField("Notes (optional)", d.notes, { d.notes = it }, null, lines = 3, tag = "pump-notes")
            }
        }
        d.error?.let { ErrorText(it, "pump-validation") }
        if (existing != null) LabDestructiveButton("Delete session", { deleting = true }, enabled = !layout.editing)
        Note(if (d.elapsedKnown) "Daily statistics use the session’s local start date."
            else "Daily grouping uses the saved Start time; actual total elapsed time is not recorded.")
    }
    if (discard) LabDialog("Discard changes?", { discard = false }, listOf(
        DialogAction("Keep editing", ActionKind.TEXT) { discard = false },
        DialogAction("Discard", ActionKind.DESTRUCTIVE) { discard = false; close() },
    ), tag = "pump-discard") { Text("Your unsaved session changes will be lost.") }
    if (future) LabDialog("Ends in the future", { future = false }, listOf(
        DialogAction("Review", ActionKind.TEXT) { future = false },
        DialogAction("Save anyway", ActionKind.PRIMARY) { save() },
    ), tag = "pump-future") { Text("This session ends in the future. Did you mean to save it this way?") }
    if (deleting && existing != null) LabDialog("Delete pump session permanently?", { deleting = false }, listOf(
        DialogAction("Cancel", ActionKind.TEXT) { deleting = false },
        DialogAction("Delete", ActionKind.DESTRUCTIVE) { deleting = false; t.deletePump(existing.id); back() },
    ), icon = Icons.Outlined.DeleteOutline, iconTint = LocalLabRoles.current.destructive, tag = "pump-delete") {
        Text("${dateTime(existing.start, s)} · ${quantity(existing.volume, s)}")
        Text("Bags made from this session stay in the stash. Demo records only.")
    }
    removePhases?.let { next -> LabDialog("Remove timing intervals?", { removePhases = null }, listOf(
        DialogAction("Cancel", ActionKind.TEXT) { removePhases = null },
        DialogAction("Remove", ActionKind.DESTRUCTIVE) { d.phases = emptyList(); d.power = next; removePhases = null },
    ), tag = "pump-remove-phases") { Text("This removes interval information. Duration and your last edited time are kept.") } }
}

private fun dateTime(time: Long, s: Settings) = app.pumping.ui.dateTime(time, s)

@Composable
private fun PhaseEditor(d: PumpDraft) {
    Note("Intervals run consecutively in the order shown.")
    LabTextButton("Use 20 / 10 / 10 / 10 / 10 preset", { d.applyPreset() }, modifier = Modifier.testTag("power-preset"))
    d.phases.forEachIndexed { index, p ->
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Interval ${index + 1}", style = MaterialTheme.typography.labelLarge)
                SegmentedChoice(listOf(PhaseKind.PUMP, PhaseKind.REST), p.kind, { if (it == PhaseKind.PUMP) "Pump" else "Rest" },
                    { k -> d.phases = d.phases.map { if (it.id == p.id) it.copy(kind = k) else it } }, tag = "phase-$index-kind")
                LabTextField("Interval ${index + 1} minutes", p.minutes, { v -> d.phases = d.phases.map { if (it.id == p.id) it.copy(minutes = v) else it } },
                    null, keyboard = KeyboardType.Decimal, error = if (runCatching { p.seconds() }.isFailure) "Enter minutes, such as 10" else null,
                    tag = "phase-$index-minutes")
                FlowRow {
                    LabTextButton("Up", { d.phases = d.phases.toMutableList().apply { add(index - 1, removeAt(index)) } }, enabled = index > 0)
                    LabTextButton("Down", { d.phases = d.phases.toMutableList().apply { add(index + 1, removeAt(index)) } }, enabled = index < d.phases.lastIndex)
                    LabTextButton("Remove", { d.phases = d.phases.filterNot { it.id == p.id } })
                }
            }
        }
    }
    FlowRow {
        LabTextButton("Add pump interval", { d.phases = d.phases + LabPhase("lab-phase-${System.nanoTime()}", PhaseKind.PUMP, if (d.phases.isEmpty()) d.duration.ifBlank { "10" } else "10") })
        LabTextButton("Add rest interval", { d.phases = d.phases + LabPhase("lab-phase-${System.nanoTime()}", PhaseKind.REST, "5") })
    }
    if (d.phases.isEmpty()) Note("No intervals saved. Enabling Power Pump does not assume a routine.")
}

/* ---------- Log feeding ---------- */

@Composable
internal fun FeedingLogPage(lab: LabState, back: () -> Unit) {
    val t = lab.tracking
    val d = t.feedingDraft ?: run { LaunchedEffect(Unit) { back() }; return }
    val s = t.settings(lab.demo)
    val layout = rememberLabLayout(t, EditorKind.FEEDING)
    var expanded by remember { mutableStateOf<LabTimeTarget?>(null) }
    var discard by remember { mutableStateOf(false) }
    var future by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var pendingSource by remember { mutableStateOf<String?>(null) }
    var bagMenu by remember { mutableStateOf(false) }
    val existing = d.existing
    val links = existing?.let { e -> t.withdrawals.filter { it.feedingId == e.id } }.orEmpty()
    fun close() { t.feedingDraft = null; back() }
    fun cancel() { if (d.dirty) discard = true else close() }
    fun save() {
        if ((d.timing.end ?: d.timing.start) > LabClock.now() && !future) { if (d.build(LabClock.now()) != null) future = true; return }
        future = false
        if (t.saveFeeding(d, LabClock.now()) != null) back()
    }
    val sel = d.selection
    val forced = buildSet {
        if (existing?.formulaProfileId != null || existing?.formulaName?.isNotEmpty() == true || (sel.formula && (d.formulaId != null || d.recordedLabel.isNotEmpty()))) add("formula")
        if (links.isNotEmpty() || d.withdrawals.isNotEmpty()) add("stash")
        if (d.notes.isNotEmpty() || existing?.notes?.isNotEmpty() == true) add("notes")
        if (t.feedingAutomatic) add("reminder")
    }
    val unavailable = buildSet {
        if (!sel.formula && existing?.formulaName.isNullOrBlank() && existing?.formulaProfileId == null) add("formula")
        if (sel.nursingOnly && links.isEmpty() && d.withdrawals.isEmpty()) add("stash")
    }
    FormScaffold(lab, if (existing == null) "Log Feeding" else "Edit Feeding", layout, d.unit, { d.toggleUnit() }, ::cancel, ::save,
        expanded == null, tag = "feeding-form") {
        EditorSections(layout, forced, "Contains feeding information", unavailable) { section ->
            when (section) {
                "details" -> FormCard {
                    Heading("Time")
                    if (d.hasEnd) LabTextField("Duration (minutes)", d.duration, { v -> d.duration = v
                        runCatching { durationSeconds(v) }.getOrNull()?.let { d.editTime(TimeField.DURATION, it); d.duration = v } },
                        null, keyboard = KeyboardType.Decimal, tag = "feeding-duration")
                    SessionTimestamp("Start", d.timing.start, s, expanded == LabTimeTarget.START, true, { expanded = null },
                        { expanded = if (expanded == LabTimeTarget.START) null else LabTimeTarget.START }, { expanded = null }) { d.editTime(TimeField.START, it) }
                    if (d.hasEnd) SessionTimestamp("End", d.timing.end ?: d.timing.start, s, expanded == LabTimeTarget.END, true, { expanded = null },
                        { expanded = if (expanded == LabTimeTarget.END) null else LabTimeTarget.END }, { expanded = null }, unset = d.timing.end == null) {
                        d.editTime(TimeField.END, it) }
                    FormSwitch("Record end time", d.hasEnd, { on -> d.hasEnd = on; t.feedingRecordEnd = on })
                }
                "source" -> FormCard {
                    Heading("Consumed")
                    val labels = listOf("Not specified", "Breast milk", "Breastfeeding", "Formula")
                    LabChoiceChips(labels, { when (it) { "Not specified" -> sel.unspecified; "Breast milk" -> sel.milk; "Formula" -> sel.formula; else -> sel.nursing } },
                        { label ->
                            val removesFormula = sel.formula && (label == "Formula" || label == "Not specified") && (d.formulaId != null || d.recordedLabel.isNotEmpty())
                            if (removesFormula) pendingSource = label else d.choose(label)
                        }, enabled = LocalEditorInteraction.current, tag = "feeding-source")
                    val totalLabel = if (sel.nursing) "Total bottle consumed (${d.unit})" else "Total consumed (${d.unit})"
                    when (sel.source) {
                        FeedingSource.MIXED -> {
                            Amount(totalLabel, d.amounts.total, { d.editAmount(BottleField.TOTAL, it) }, tag = "feeding-total")
                            Amount("Breast milk consumed (${d.unit})", d.amounts.milk, { d.editAmount(BottleField.MILK, it) }, tag = "feeding-milk")
                            Amount("Formula consumed (${d.unit})", d.amounts.formula, { d.editAmount(BottleField.FORMULA, it) }, tag = "feeding-formula")
                            d.amounts.error?.let { ErrorText(it, "feeding-amount-error") }
                        }
                        FeedingSource.BREAST_MILK -> Amount(totalLabel, d.amounts.milk, { d.editAmount(BottleField.MILK, it) }, tag = "feeding-total")
                        FeedingSource.FORMULA -> Amount(totalLabel, d.amounts.formula, { d.editAmount(BottleField.FORMULA, it) }, tag = "feeding-total")
                        FeedingSource.UNKNOWN -> if (!sel.nursingOnly) Amount("Total consumed (${d.unit})", d.amounts.total, { d.editAmount(BottleField.TOTAL, it) }, tag = "feeding-total")
                    }
                    if (sel.nursing) Amount("Measured breastfeeding (${d.unit}, optional)", d.nursed, { d.nursed = it }, tag = "feeding-nursed")
                }
                "formula" -> FormCard {
                    if (sel.formula) {
                        Selector("Formula", listOf(null) + t.formulas.map { it.id }, d.formulaId,
                            { id -> t.formulas.firstOrNull { it.id == id }?.name ?: "Not recorded" }, "formula-selector") { d.formulaId = it }
                        if (d.recordedLabel.isNotEmpty()) Text("Recorded formula: ${d.recordedLabel}")
                        if (d.formulaId == null && d.recordedLabel.isNotEmpty()) LabTextButton("Clear recorded formula label", { d.recordedLabel = "" })
                    } else if (layout.editing) Text("Shown when Formula is selected")
                    else { Text("Recorded formula: ${existing?.formulaName.orEmpty()}"); Text("Formula removed on Save") }
                    if (sel.formula || layout.editing) LabTextButton("Manage formulas", {
                        lab.demo.lastOutcome = "Formula management is not part of this preview. The demo has two synthetic formulas." },
                        enabled = LocalEditorInteraction.current)
                }
                "stash" -> FormCard {
                    Heading("Stash removal")
                    Note("Withdrawn and consumed amounts can differ. Milk removed from Stash is not automatically returned if it was not consumed.")
                    links.forEach { w ->
                        val bag = t.bags.firstOrNull { it.id == w.bagId }
                        Text("Bag #${bag?.number ?: "—"} · ${quantity(w.amount, s)} withdrawn")
                        Note("Unlink and Reverse withdrawal are not simulated in this preview.")
                    }
                    d.withdrawals.forEachIndexed { i, (bagId, amount) ->
                        val bag = t.bags.first { it.id == bagId }
                        Amount("Withdraw bag #${bag.number} (${d.unit})", amount, { v -> d.withdrawals = d.withdrawals.toMutableList().also { it[i] = bagId to v } },
                            tag = "withdraw-$i")
                        LabTextButton("Remove planned withdrawal", { d.withdrawals = d.withdrawals.filterIndexed { j, _ -> j != i } })
                    }
                    Box {
                        LabTextButton("Add bag withdrawal", { bagMenu = true }, enabled = LocalEditorInteraction.current && !sel.nursingOnly)
                        DropdownMenu(bagMenu, { bagMenu = false }) {
                            val available = t.bags.filter { b -> b.remaining > 0 && d.withdrawals.none { it.first == b.id } }
                            if (available.isEmpty()) DropdownMenuItem(text = { Text("No available bags; feeding can be saved without Stash") }, onClick = { bagMenu = false })
                            available.forEach { b -> DropdownMenuItem(text = { Text("Bag #${b.number} · ${b.location} · ${quantity(b.remaining, s)} available") },
                                onClick = { d.withdrawals = d.withdrawals + (b.id to ""); bagMenu = false }, modifier = Modifier.testTag("withdraw-bag-${b.number}")) }
                        }
                    }
                }
                "notes" -> LabTextField("Feeding notes", d.notes, { d.notes = it }, null, lines = 3, tag = "feeding-notes")
                "reminder" -> FormCard {
                    FormSwitch("Remind after each feeding", t.feedingAutomatic, { t.feedingAutomatic = it },
                        "Demo: ${t.feedingMinutes} min after the latest feeding · nothing is scheduled")
                    if (t.feedingAutomatic) Note("Next: ${dateTime(nextReminder(maxOf(d.timing.start, t.feedings.firstOrNull()?.start ?: 0), t.feedingMinutes), s)}")
                }
            }
        }
        d.error?.let { ErrorText(it, "feeding-validation") }
        if (existing != null) LabDestructiveButton("Delete feeding", { deleting = true }, enabled = !layout.editing)
    }
    if (discard) LabDialog("Discard feeding changes?", { discard = false }, listOf(
        DialogAction("Keep editing", ActionKind.TEXT) { discard = false },
        DialogAction("Discard", ActionKind.DESTRUCTIVE) { discard = false; close() },
    ), tag = "feeding-discard") { Text("Unsaved feeding details will be lost.") }
    if (future) LabDialog("In the future", { future = false }, listOf(
        DialogAction("Review", ActionKind.TEXT) { future = false },
        DialogAction("Save anyway", ActionKind.PRIMARY) { save() },
    ), tag = "feeding-future") { Text("This feeding is in the future. Did you mean to save it this way?") }
    if (deleting && existing != null) LabDialog("Delete feeding permanently?", { deleting = false }, listOf(
        DialogAction("Cancel", ActionKind.TEXT) { deleting = false },
        DialogAction("Delete", ActionKind.DESTRUCTIVE) { deleting = false; t.deleteFeeding(existing.id); back() },
    ), icon = Icons.Outlined.DeleteOutline, iconTint = LocalLabRoles.current.destructive, tag = "feeding-delete") {
        Text("${dateTime(existing.start, s)} · ${quantity(existing.total, s)}")
        if (links.isNotEmpty()) Text("Stash withdrawals stay recorded; milk is not returned automatically.")
    }
    pendingSource?.let { label -> LabDialog("Remove formula from feeding?", { pendingSource = null }, listOf(
        DialogAction("Cancel", ActionKind.TEXT) { pendingSource = null },
        DialogAction("Remove", ActionKind.PRIMARY) { d.choose(label); d.recordedLabel = ""; pendingSource = null },
    ), tag = "feeding-remove-formula") { Text("The selected formula is removed from this feeding when you save.") } }
}
