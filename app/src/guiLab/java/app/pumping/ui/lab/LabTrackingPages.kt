package app.pumping.ui.lab

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.pumping.domain.TimerState
import app.pumping.domain.TimeField
import app.pumping.domain.nextMorning
import app.pumping.domain.nextReminder
import app.pumping.ui.Bottle
import app.pumping.ui.FeedingScreen
import app.pumping.ui.PumpScreen
import app.pumping.ui.SessionTimestamp
import app.pumping.ui.clock
import app.pumping.ui.dateTime
import kotlinx.coroutines.delay

/** The demo clock: ticks while shown (every [periodMs]), except in tests where [LabClock.fixed] pins it. */
@Composable
internal fun rememberLabNow(periodMs: Long = 30_000L): Long {
    val now by produceState(LabClock.now(), periodMs) {
        if (LabClock.fixed != null) return@produceState
        while (true) { delay(periodMs); value = LabClock.now() }
    }
    return now
}

/** Compact strip at the top of previews and forms: the shared component style, reachable without leaving. */
@Composable
internal fun PreviewControls(lab: LabState, extra: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) { ComponentStyleChoice(lab, tag = "preview-components") }
        extra?.invoke()
    }
}

/** Top bar shared by previews and tracking tools: Back, title, Demo marker. */
@Composable
internal fun PreviewTopBar(title: String, back: () -> Unit, subtitle: String? = null) {
    val largeText = LocalDensity.current.fontScale >= 1.3f
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back, Modifier.testTag("lab-back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
            if (largeText) DemoBadge(Modifier.padding(top = 4.dp))
        }
        if (!largeText) DemoBadge(Modifier.padding(end = 12.dp))
    }
}

/**
 * Faithful Pump / Feeding tab preview: renders the app's real PumpScreen and FeedingScreen composables over the lab's
 * synthetic records. Actions open the lab's demo forms and tools instead of the real ones.
 */
@Composable
internal fun TrackingPreviewPage(lab: LabState, feeding: Boolean, back: () -> Unit) {
    val t = lab.tracking
    val d = lab.demo
    val s = t.settings(d)
    val now = rememberLabNow()
    val empty = lab.previewEmpty
    val conflicted = if (d.syncEnabled && d.conflicts > 0 && !empty) {
        if (feeding) t.feedings.getOrNull(1)?.let { mapOf("feedings/${it.id}" to "demo") }
        else t.sessions.getOrNull(1)?.let { mapOf("sessions/${it.id}" to "demo") }
    } else null
    val pill: (@Composable () -> Unit)? = if (d.syncEnabled) { { DemoSyncPill(lab) } } else null
    val gear: @Composable () -> Unit = {
        IconButton({ lab.open(LabRoute.ROOT) }, Modifier.testTag("preview-settings")) { Icon(Icons.Outlined.Settings, "Settings (design lab)") }
    }
    val emptyToggle: @Composable () -> Unit = {
        IconButton({ lab.previewEmpty = !lab.previewEmpty }, Modifier.testTag("preview-empty")) {
            Icon(if (empty) Icons.Outlined.ListAlt else Icons.Outlined.Inbox, if (empty) "Show demo records" else "Show empty state")
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
    // Short windows (landscape phones, large fonts): one compact bar so the screen itself keeps most of the height.
    val compact = maxHeight / LocalDensity.current.fontScale < 420.dp
    Column(Modifier.fillMaxSize().testTag(if (feeding) "feeding-preview" else "pump-preview")) {
        if (compact) Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back, Modifier.testTag("lab-back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(if (feeding) "Feeding preview" else "Pump preview", Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            LabTextButton(lab.components.label, { lab.components = if (lab.components == LabComponentStyle.CURRENT) LabComponentStyle.NATIVE
                else LabComponentStyle.CURRENT }, icon = Icons.Outlined.SwapHoriz, modifier = Modifier.testTag("preview-components-toggle")
                .semantics { contentDescription = "Component style: ${lab.components.label}. Switch" })
            emptyToggle()
            DemoBadge(Modifier.padding(end = 8.dp))
        } else {
            PreviewTopBar(if (feeding) "Feeding preview" else "Pump preview", back, "Synthetic records · the app's real screen")
            PreviewControls(lab) { emptyToggle() }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                if (feeding) FeedingScreen(
                    if (empty) emptyList() else t.feedings, s, now,
                    log = { t.beginFeeding(s, LabClock.now()); lab.open(LabRoute.FEEDING_LOG) },
                    edit = { t.beginFeeding(s, LabClock.now(), it); lab.open(LabRoute.FEEDING_LOG) },
                    reminder = { lab.open(LabRoute.FEEDING_REMINDER) },
                    conflicts = conflicted.orEmpty(), review = { lab.open(LabRoute.SYNC) },
                    headerControls = pill, headerTrailing = gear,
                ) else PumpScreen(
                    if (empty) emptyList() else t.sessions, s, now,
                    TimerState(id = if (t.timer.started) "lab-timer" else ""),
                    reminder = { lab.open(LabRoute.PUMP_REMINDER) },
                    start = { lab.open(LabRoute.PUMP_TIMER) },
                    log = { t.beginPump(s, LabClock.now()); lab.open(LabRoute.PUMP_LOG) },
                    edit = { t.beginPump(s, LabClock.now(), it); lab.open(LabRoute.PUMP_LOG) },
                    stashedSessionIds = t.stashedSessionIds(), detailedSessionIds = t.detailedSessionIds(),
                    conflicts = conflicted.orEmpty(), review = { lab.open(LabRoute.SYNC) },
                    headerControls = pill, headerTrailing = gear,
                )
            }
        }
        NavigationBar {
            NavigationBarItem(!feeding, { if (feeding) lab.replace(LabRoute.PUMP_PREVIEW) }, { Icon(Icons.Outlined.WaterDrop, null) },
                label = { Text("Pump") }, modifier = Modifier.testTag("preview-tab-pump"))
            NavigationBarItem(feeding, { if (!feeding) lab.replace(LabRoute.FEEDING_PREVIEW) }, { Icon(Icons.Outlined.ChildCare, null) },
                label = { Text("Feeding") }, modifier = Modifier.testTag("preview-tab-feeding"))
        }
    }
    }
}

/** Simulated sync status pill for the preview header. Opens the lab's Synchronization demo. */
@Composable
private fun DemoSyncPill(lab: LabState) {
    val d = lab.demo
    val text = when {
        d.paused -> "Paused"
        d.syncing -> "Syncing…"
        d.pending > 0 -> "${d.pending} waiting"
        else -> "Synced ${d.lastSyncedAgoMinutes}m ago"
    }
    Surface(shape = CircleShape, color = LocalLabRoles.current.infoContainer, contentColor = LocalLabRoles.current.onInfoContainer,
        modifier = Modifier.heightIn(min = 48.dp).padding(vertical = 4.dp)
            .semantics(mergeDescendants = true) { contentDescription = "Demo synchronization: $text" }
            .clickable { lab.open(LabRoute.SYNC) }.testTag("preview-sync-pill")) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (d.paused) Icons.Outlined.PauseCircle else Icons.Outlined.Sync, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/* ---------- Pump timer (foreground simulation) ---------- */

@Composable
internal fun PumpTimerPage(lab: LabState, back: () -> Unit) {
    val t = lab.tracking
    val timer = t.timer
    val now = rememberLabNow(if (timer.running) 1000L else 30_000L)
    var target by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    val elapsed = timer.elapsed(now)
    LabPage("Pump timer", lab.scroll(LabRoute.PUMP_TIMER), back, subtitle = "Foreground simulation; no notification or service") {
        PreviewControls(lab)
        LabGroup { row(leading = false) { ContentRow {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Target", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                LabSecondaryButton("◷ ${timer.targetMinutes} min", { target = true }, icon = null)
            }
            if (timer.started) Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                Bottle((elapsed / 60_000f / timer.targetMinutes).coerceIn(0f, 1f), Modifier.size(120.dp, 170.dp))
            }
            Text("%02d:%02d".format(elapsed / 60_000, elapsed / 1000 % 60), Modifier.fillMaxWidth().testTag("timer-display"),
                style = MaterialTheme.typography.displayMedium, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            Text(when { !timer.started -> "Not started"; timer.running -> "Running"; else -> "Paused · paused time is not counted" },
                Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = LocalLabRoles.current.supporting)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    !timer.started -> LabPrimaryButton("Start", { val n = LabClock.now(); t.timer = timer.copy(startedAt = n, runningSince = n) }, icon = Icons.Outlined.PlayArrow)
                    timer.running -> LabPrimaryButton("Pause", { val n = LabClock.now(); t.timer = timer.copy(accumulated = timer.elapsed(n), runningSince = 0) }, icon = Icons.Outlined.Pause)
                    else -> LabPrimaryButton("Resume", { t.timer = timer.copy(runningSince = LabClock.now()) }, icon = Icons.Outlined.PlayArrow)
                }
                if (timer.started) {
                    LabSecondaryButton("Reset", { reset = true })
                    LabSecondaryButton("Done", {
                        val n = LabClock.now()
                        val stopped = timer.copy(accumulated = timer.elapsed(n), runningSince = 0)
                        t.beginPump(t.settings(lab.demo), n, timed = stopped)
                        t.timer = LabTimer(targetMinutes = timer.targetMinutes)
                        lab.replace(LabRoute.PUMP_LOG)
                    })
                }
            }
        } } }
        Text("The real timer survives backgrounding, process death and reboot through persisted state; this demo keeps time only while the app process lives.",
            style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
    }
    if (target) {
        var text by remember { mutableStateOf(timer.targetMinutes.toString()) }
        val value = text.toIntOrNull()?.takeIf { it in 1..240 }
        LabDialog("Target time", { target = false }, listOf(
            DialogAction("Cancel", ActionKind.TEXT) { target = false },
            DialogAction("Set", ActionKind.PRIMARY, enabled = value != null) { t.timer = timer.copy(targetMinutes = value!!); target = false },
        ), tag = "timer-target") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(5, 10, 15, 20, 25, 30).forEach { m -> LabTextButton("$m min", { text = m.toString() }) }
            }
            LabTextField("Minutes (1–240)", text, { text = it.filter(Char::isDigit).take(3) }, null,
                error = if (value == null) "Enter 1 to 240 minutes" else null, keyboard = androidx.compose.ui.text.input.KeyboardType.Number)
        }
    }
    if (reset) LabDialog("Reset timer?", { reset = false }, listOf(
        DialogAction("Cancel", ActionKind.TEXT) { reset = false },
        DialogAction("Reset", ActionKind.DESTRUCTIVE) { t.timer = LabTimer(targetMinutes = timer.targetMinutes); reset = false },
    ), tag = "timer-reset") { Text("The elapsed time is discarded. No session is saved.") }
}

/* ---------- Reminders (configured, never scheduled) ---------- */

@Composable
internal fun PumpReminderPage(lab: LabState, back: () -> Unit) {
    val t = lab.tracking
    val s = t.settings(lab.demo)
    val now = rememberLabNow()
    val last = t.sessions.firstOrNull()
    val suggested = last?.let { nextReminder(if (s.pumpReference == app.pumping.domain.PumpReference.END) it.end else it.start, s.reminderMinutes) }
        ?: nextReminder(now, s.reminderMinutes)
    var at by remember { mutableLongStateOf(t.pumpReminderAt ?: suggested) }
    var expanded by remember { mutableStateOf(false) }
    LabPage("Next pump", lab.scroll(LabRoute.PUMP_REMINDER), back, subtitle = "Demo: nothing is scheduled") {
        PreviewControls(lab)
        StatusBanner(StatusKind.INFO, if (t.pumpReminderAt != null) "Demo reminder set for ${dateTime(t.pumpReminderAt!!, s)}" else "No demo reminder set",
            "No alarm, job or notification is created, and no permission is requested.")
        LabGroup { row(leading = false) { ContentRow {
            SessionTimestamp("Remind at", at, s, expanded, true, openDate = { expanded = false },
                openTime = { expanded = !expanded }, cancelTime = { expanded = false }) { at = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(15, 30, 60).forEach { m -> LabTextButton("+$m min", { at += m * 60_000L }) }
            }
            LabPrimaryButton("Set reminder", { t.pumpReminderAt = at; back() }, Modifier.fillMaxWidth())
        } } }
        LabGroup {
            row { NavRow("Skip This Time", "Next: ${clock(nextReminder(maxOf(at, now), s.reminderMinutes), s)}", Icons.Outlined.SkipNext, Accent.PRIMARY) {
                t.pumpReminderAt = nextReminder(maxOf(at, now), s.reminderMinutes); back() } }
            row { NavRow("Skip Tonight", "Next: ${dateTime(nextMorning(now, s.morningHour), s)}", Icons.Outlined.Bedtime, Accent.ALT) {
                t.pumpReminderAt = nextMorning(now, s.morningHour); back() } }
            row { NavRow("Reminder Settings", "Interval and quiet hours", Icons.Outlined.Tune, Accent.NEUTRAL) { lab.open(LabRoute.REMINDERS) } }
        }
        if (t.pumpReminderAt != null) LabDestructiveButton("Turn reminders off", { t.pumpReminderAt = null })
    }
}

@Composable
internal fun FeedingReminderPage(lab: LabState, back: () -> Unit) {
    val t = lab.tracking
    val s = t.settings(lab.demo)
    val now = rememberLabNow()
    var at by remember { mutableLongStateOf(t.feedingReminderAt ?: nextReminder(t.feedings.firstOrNull()?.start ?: now, t.feedingMinutes)) }
    var expanded by remember { mutableStateOf(false) }
    var minutes by remember { mutableStateOf(t.feedingMinutes.toString()) }
    val minutesValue = minutes.toIntOrNull()?.takeIf { it in 1..10080 }
    LabPage("Next feeding", lab.scroll(LabRoute.FEEDING_REMINDER), back, subtitle = "Demo: nothing is scheduled") {
        PreviewControls(lab)
        StatusBanner(StatusKind.INFO, t.feedingReminderAt?.let { "Demo reminder set for ${dateTime(it, s)}" } ?: "No demo reminder set",
            "No alarm, job or notification is created, and no permission is requested.")
        LabGroup {
            row { SwitchRow("Remind after each feeding", t.feedingAutomatic, { t.feedingAutomatic = it },
                "Counts from the start of the latest feeding", Icons.Outlined.Autorenew) }
            if (t.feedingAutomatic) row(leading = false) { ContentRow {
                LabTextField("Minutes after a feeding (1–10080)", minutes, { minutes = it.filter(Char::isDigit).take(5) }, null,
                    error = if (minutesValue == null) "Enter 1 to 10080 minutes" else null,
                    keyboard = androidx.compose.ui.text.input.KeyboardType.Number,
                    onCommit = { minutesValue?.let { t.feedingMinutes = it } })
            } }
        }
        LabGroup { row(leading = false) { ContentRow {
            SessionTimestamp("Remind at", at, s, expanded, true, openDate = { expanded = false },
                openTime = { expanded = !expanded }, cancelTime = { expanded = false }) { at = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(15, 30, 60).forEach { m -> LabTextButton("+$m min", { at += m * 60_000L }) }
            }
            LabPrimaryButton("Set reminder", { minutesValue?.let { t.feedingMinutes = it }; t.feedingReminderAt = at; back() }, Modifier.fillMaxWidth())
        } } }
        if (t.feedingReminderAt != null) LabDestructiveButton("Turn reminder off", { t.feedingReminderAt = null })
    }
}

/** Used by forms: Start/End/Remind-at fields share one expanded picker at a time. */
internal enum class LabTimeTarget { START, END, REMIND }

internal fun TimeField.label() = name.lowercase().replaceFirstChar { it.uppercase() }
