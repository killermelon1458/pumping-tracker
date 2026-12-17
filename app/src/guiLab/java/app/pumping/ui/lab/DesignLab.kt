package app.pumping.ui.lab

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import app.pumping.BuildConfig

/**
 * Settings design laboratory (GUI development build only). Everything shown is simulated: no control reads or
 * writes the app's settings, records, synchronization runtime, authorization, relay or files.
 */
@Composable
fun DesignLab(appDark: Boolean, close: () -> Unit) {
    val lab = remember { LabState.get(appDark) }
    val dark = when (lab.mode) { LabMode.SYSTEM -> isSystemInDarkTheme(); LabMode.LIGHT -> false; LabMode.DARK -> true }
    LabTheme(lab.palette, dark, lab.layout, lab.density, lab.components, lab.lightSurface) {
        // The lab is a full-screen dialog window: give its system bars icons that contrast with the lab theme.
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }
        Surface(Modifier.fillMaxSize().testTag("design-lab"), color = MaterialTheme.colorScheme.background) {
            BackHandler { if (!lab.back()) close() }
            val back = { if (!lab.back()) close() }
            when (lab.route) {
                LabRoute.ROOT -> RootPage(lab, back)
                LabRoute.APPEARANCE -> AppearancePage(lab, back)
                LabRoute.TRACKING -> TrackingPage(lab, back)
                LabRoute.REMINDERS -> RemindersPage(lab, back)
                LabRoute.SYNC -> SyncPage(lab, back)
                LabRoute.BACKUP -> BackupPage(lab, back)
                LabRoute.LEGAL -> LegalPage(lab, back)
                LabRoute.DOC_TERMS, LabRoute.DOC_PRIVACY, LabRoute.DOC_HEALTH -> DocumentPage(lab, lab.route, back)
                LabRoute.ABOUT -> AboutPage(lab, back)
                LabRoute.GALLERY -> GalleryPage(lab, back)
                LabRoute.PUMP_PREVIEW -> TrackingPreviewPage(lab, feeding = false, back)
                LabRoute.FEEDING_PREVIEW -> TrackingPreviewPage(lab, feeding = true, back)
                LabRoute.PUMP_LOG -> PumpLogPage(lab, back)
                LabRoute.FEEDING_LOG -> FeedingLogPage(lab, back)
                LabRoute.PUMP_TIMER -> PumpTimerPage(lab, back)
                LabRoute.PUMP_REMINDER -> PumpReminderPage(lab, back)
                LabRoute.FEEDING_REMINDER -> FeedingReminderPage(lab, back)
                LabRoute.EXPRESSIVE -> ExpressivePage(lab, back)
            }
            RemoteDisclosure(lab)
            OutcomeDialog(lab)
        }
    }
}

/** Simulated outcome of a demo action: makes clear nothing real happened. */
@Composable
private fun OutcomeDialog(lab: LabState) {
    val outcome = lab.demo.lastOutcome ?: return
    LabDialog("Demo only", { lab.demo.lastOutcome = null },
        listOf(DialogAction("OK", ActionKind.PRIMARY) { lab.demo.lastOutcome = null }),
        icon = Icons.Outlined.Science, tag = "demo-outcome") {
        Text(outcome)
        Text("Nothing in the app, its records, keys or the relay was changed.", style = MaterialTheme.typography.bodySmall,
            color = LocalLabRoles.current.supporting)
    }
}

/* ---------- Root ---------- */

@Composable
private fun RootPage(lab: LabState, close: () -> Unit) {
    val d = lab.demo
    LabPage("Settings", lab.scroll(LabRoute.ROOT), close, subtitle = "Design lab · simulated settings") {
        LabControls(lab)
        LabGroup("Display") {
            row { NavRow("Appearance", "Theme, accent color and layout", Icons.Outlined.Palette, Accent.PRIMARY) { lab.open(LabRoute.APPEARANCE) } }
            row { SwitchRow("Dark theme", lab.mode == LabMode.DARK || lab.mode == LabMode.SYSTEM && LocalLabRoles.current.dark,
                { lab.mode = if (it) LabMode.DARK else LabMode.LIGHT }, "Inline preference example", Icons.Outlined.DarkMode, Accent.ALT) }
        }
        LabGroup("Tracking") {
            row { NavRow("Tracking & units", "${d.displayUnit} · ${if (d.clock24) "24-hour" else "12-hour"} · ${d.reference} reference",
                Icons.Outlined.Straighten, Accent.PRIMARY) { lab.open(LabRoute.TRACKING) } }
            row { NavRow("Reminders", if (d.reminders) "Pumping every ${d.reminderHours}" else "Off", Icons.Outlined.NotificationsNone,
                Accent.WARNING) { lab.open(LabRoute.REMINDERS) } }
        }
        LabGroup("Data") {
            row { NavRow("Synchronization", syncSummary(d), Icons.Outlined.Sync, Accent.INFO) { lab.open(LabRoute.SYNC) } }
            row { NavRow("Backup & data", "Last backup ${d.lastBackupDays} days ago", Icons.Outlined.Backup, Accent.SUCCESS) { lab.open(LabRoute.BACKUP) } }
        }
        LabGroup("About") {
            row { NavRow("Terms & Privacy", "Terms, privacy and health data policies", Icons.AutoMirrored.Outlined.Article, Accent.NEUTRAL) { lab.open(LabRoute.LEGAL) } }
            row { NavRow("About Pumping", BuildConfig.VERSION_NAME, Icons.Outlined.Info, Accent.NEUTRAL) { lab.open(LabRoute.ABOUT) } }
        }
        LabGroup("Design lab", footer = "Not part of the future Settings screen.") {
            row { NavRow("Component gallery", "Buttons, switches, fields, status and dialogs in every state", Icons.Outlined.Widgets, Accent.ALT) { lab.open(LabRoute.GALLERY) } }
            row { NavRow("Pump preview", "Real Pump screen with synthetic records and working demo forms", Icons.Outlined.WaterDrop, Accent.PRIMARY, tag = "nav-Pump preview") { lab.open(LabRoute.PUMP_PREVIEW) } }
            row { NavRow("Feeding preview", "Real Feeding screen with synthetic records and working demo forms", Icons.Outlined.ChildCare, Accent.PRIMARY, tag = "nav-Feeding preview") { lab.open(LabRoute.FEEDING_PREVIEW) } }
            row { NavRow("Component comparison", "Current versus Native Expressive components", Icons.Outlined.AutoAwesome, Accent.ALT, tag = "nav-Component comparison") { lab.open(LabRoute.EXPRESSIVE) } }
        }
    }
}

internal fun syncSummary(d: LabDemo) = when {
    d.unpaired -> "Not paired"
    !d.syncEnabled -> "Off"
    d.paused -> "Paused"
    d.syncing -> "Syncing…"
    d.pending > 0 -> "${d.pending} changes waiting to send"
    else -> "Synced ${if (d.lastSyncedAgoMinutes == 0) "just now" else "${d.lastSyncedAgoMinutes} min ago"}"
}

/** The one shared component-style selection (Current / Native Expressive). */
@Composable
internal fun ComponentStyleChoice(lab: LabState, tag: String = "components") {
    SegmentedChoice(LabComponentStyle.entries, lab.components, { it.label }, { lab.components = it }, tag = tag, tagKey = { it.name })
}

/** Lab-only controls: always first on the root page, visually separate from the simulated settings. */
@Composable
private fun LabControls(lab: LabState) {
    Surface(Modifier.fillMaxWidth().testTag("lab-controls"), shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Tune, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Compare styles", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                }
                LabTextButton("Reset demo", { lab.resetDemo() }, Icons.Outlined.RestartAlt)
            }
            Text("Component style", style = MaterialTheme.typography.labelLarge)
            ComponentStyleChoice(lab)
            Text("Layout", style = MaterialTheme.typography.labelLarge)
            SegmentedChoice(LabLayout.entries, lab.layout, { it.label }, { lab.layout = it }, tag = "layout", tagKey = { it.short })
            Text("${lab.layout.label}: ${lab.layout.summary}", style = MaterialTheme.typography.bodySmall,
                color = LocalLabRoles.current.supporting, modifier = Modifier.testTag("layout-summary"))
            // Palette, theme and density stay one tap away so the simulated settings remain visible below.
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                .clickable(onClickLabel = if (lab.moreStyles) "Hide" else "Show") { lab.moreStyles = !lab.moreStyles }
                .padding(vertical = 6.dp).testTag("more-styles"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (lab.moreStyles) "Hide palette, theme, light surface and density" else "Palette, theme, light surface and density",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    if (!lab.moreStyles) Text("${lab.palette.label} · ${lab.mode.label} · ${lab.lightSurface.label} light · ${lab.density.label}",
                        style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
                }
                Icon(if (lab.moreStyles) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null,
                    tint = MaterialTheme.colorScheme.primary)
            }
            if (lab.moreStyles) {
                Text("Palette", style = MaterialTheme.typography.labelLarge)
                SegmentedChoice(LabPalette.entries, lab.palette, { it.label }, { lab.palette = it }, tag = "palette")
                Text("Theme", style = MaterialTheme.typography.labelLarge)
                SegmentedChoice(LabMode.entries, lab.mode, { it.label }, { lab.mode = it }, tag = "mode")
                Text("Light surface", style = MaterialTheme.typography.labelLarge)
                SegmentedChoice(LabLightSurface.entries, lab.lightSurface, { it.label }, { lab.lightSurface = it }, tag = "light")
                Text(lab.lightSurface.summary + if (LocalLabRoles.current.dark) " · applies when the theme is light" else "",
                    style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
                Text("Density", style = MaterialTheme.typography.labelLarge)
                SegmentedChoice(LabDensity.entries, lab.density, { it.label }, { lab.density = it }, tag = "density")
            }
            Text("These choices affect only this lab. The app's own Dark Mode and settings are unchanged.",
                style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
        }
    }
}

/* ---------- Appearance ---------- */

@Composable
private fun AppearancePage(lab: LabState, back: () -> Unit) {
    LabPage("Appearance", lab.scroll(LabRoute.APPEARANCE), back) {
        LabGroup("Theme") {
            row(leading = false) { RadioRows(LabMode.entries.map { it.label to when (it) {
                LabMode.SYSTEM -> "Follow Android's setting"; LabMode.LIGHT -> null; LabMode.DARK -> null } },
                lab.mode.label) { label -> lab.mode = LabMode.entries.first { it.label == label } } }
        }
        LabGroup("Light surface", footer = "Used whenever the theme is light. Dark mode keeps its current surfaces.") {
            row(leading = false) { RadioRows(LabLightSurface.entries.map { it.label to it.summary }, lab.lightSurface.label) { label ->
                lab.lightSurface = LabLightSurface.entries.first { it.label == label } } }
        }
        LabGroup("Components", footer = "Design-lab comparison only. The same choice applies on every lab page, in the previews and in the log forms.") {
            row(leading = false) { ChoiceRow("Component style", lab.components.summary) { ComponentStyleChoice(lab, tag = "appearance-components") } }
        }
        LabGroup("Accent color", footer = "The product default is chosen at build time; this lab can preview the others.") {
            row(leading = false) { RadioRows(LabPalette.entries.map { it.label to if (it == LabProductTheme.DEFAULT) "Product default" else null },
                lab.palette.label) { label -> lab.palette = LabPalette.entries.first { it.label == label } } }
        }
        LabGroup("Layout") {
            row(leading = false) { ChoiceRow("Settings layout", lab.layout.summary) {
                SegmentedChoice(LabLayout.entries, lab.layout, { it.label }, { lab.layout = it }, tag = "appearance-layout", tagKey = { it.short }) } }
            row(leading = false) { ChoiceRow("Density") {
                SegmentedChoice(LabDensity.entries, lab.density, { it.label }, { lab.density = it }, tag = "appearance-density") } }
        }
    }
}

/* ---------- Tracking & units ---------- */

@Composable
private fun TrackingPage(lab: LabState, back: () -> Unit) {
    val d = lab.demo
    LabPage("Tracking & units", lab.scroll(LabRoute.TRACKING), back) {
        LabGroup("Units", footer = "Changing units never changes saved amounts.") {
            row { ChoiceRow("Display units", "Used in history, stash and statistics", Icons.Outlined.Straighten) {
                SegmentedChoice(listOf("oz", "mL"), d.displayUnit, { it }, { d.displayUnit = it }, tag = "display-unit") } }
            row { ChoiceRow("Pumping input", "Units for new pumping entries", Icons.Outlined.WaterDrop) {
                SegmentedChoice(listOf("oz", "mL"), d.pumpingInput, { it }, { d.pumpingInput = it }, tag = "pumping-unit") } }
        }
        LabGroup("Time") {
            row { SwitchRow("24-hour clock", d.clock24, { d.clock24 = it }, if (d.clock24) "13:45" else "1:45 PM", Icons.Outlined.Schedule) }
            row(leading = false) { RadioRows(listOf("Start" to "Group and remind from when a session starts",
                "End" to "Group and remind from when a session ends"), d.reference) { d.reference = it } }
        }
        LabGroup("Stash and history") {
            row { SwitchRow("Deep freezer", d.deepFreezer, { d.deepFreezer = it }, "Offer a long-term storage location", Icons.Outlined.AcUnit, Accent.ALT) }
            row { SwitchRow("Time between pumps", d.intervals, { d.intervals = it }, "Show gaps in history", Icons.Outlined.Timelapse) }
        }
    }
}

/* ---------- Reminders ---------- */

@Composable
private fun RemindersPage(lab: LabState, back: () -> Unit) {
    val d = lab.demo
    LabPage("Reminders", lab.scroll(LabRoute.REMINDERS), back) {
        LabGroup("Pumping") {
            row { SwitchRow("Pumping reminders", d.reminders, { d.reminders = it }, "Notify when the next session is due", Icons.Outlined.NotificationsNone, Accent.WARNING) }
            row(leading = false) { ChoiceRow("Interval") {
                SegmentedChoice(listOf("2 h", "2.5 h", "3 h", "4 h"), d.reminderHours, { it }, { d.reminderHours = it }, tag = "interval") } }
            row { SwitchRow("Exact timing", d.exactAlarms, { d.exactAlarms = it },
                if (d.exactAlarms) "Reminders arrive on the minute" else "Reminders may arrive a few minutes late",
                Icons.Outlined.AlarmOn, enabled = d.reminders,
                reason = "Turn on Pumping reminders first.", resolveLabel = "Turn on reminders", resolve = { d.reminders = true }) }
        }
        LabGroup("Feeding") {
            row { SwitchRow("Feeding reminders", d.feedingReminders, { d.feedingReminders = it }, "Remind from the last feed", Icons.Outlined.ChildCare) }
        }
        StatusBanner(StatusKind.INFO, "Demo", "Reminder changes here never schedule notifications or ask for permissions.")
    }
}

/* ---------- Backup & data ---------- */

@Composable
private fun BackupPage(lab: LabState, back: () -> Unit) {
    val d = lab.demo
    var confirm by remember { mutableStateOf(false) }
    var confirmFinal by remember { mutableStateOf(false) }
    LabPage("Backup & data", lab.scroll(LabRoute.BACKUP), back) {
        LabGroup("Backup") {
            row { InfoRow("Last backup", "${d.lastBackupDays} days ago", Icons.Outlined.History) }
            row { SwitchRow("Remind me to back up", d.autoBackup, { d.autoBackup = it }, "Weekly reminder", Icons.Outlined.Backup, Accent.SUCCESS) }
            row(leading = false) { ContentRow {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabPrimaryButton("Back up now", { d.lastBackupDays = 0; d.lastOutcome = "Backup simulated." }, icon = Icons.Outlined.Save)
                    LabSecondaryButton("Restore…", { d.lastOutcome = "Restore picker simulated." }, icon = Icons.Outlined.Restore)
                }
            } }
        }
        DangerZone {
            row(leading = false) { ContentRow {
                Text("Restore and replace all records", style = MaterialTheme.typography.bodyLarge)
                Text("Replaces this device's records with a backup file. A safety backup of the current records is written first. " +
                    "To delete individual records, open them from Pump or Feeding history.",
                    style = MaterialTheme.typography.bodyMedium, color = LocalLabRoles.current.supporting)
                LabDestructiveButton("Restore and replace…", { confirm = true })
            } }
        }
    }
    if (confirm) LabDialog("Replace all records?", { confirm = false }, listOf(
        DialogAction("Cancel", ActionKind.TEXT) { confirm = false },
        DialogAction("Continue", ActionKind.SECONDARY) { confirm = false; confirmFinal = true },
    ), icon = Icons.Outlined.WarningAmber, iconTint = LocalLabRoles.current.destructive, tag = "replace-step-1") {
        Text("Every record on this device will be replaced by the backup's records. A safety backup is saved first.")
    }
    if (confirmFinal) LabDialog("Replace with the backup?", { confirmFinal = false }, listOf(
        DialogAction("Keep current records", ActionKind.SECONDARY) { confirmFinal = false },
        DialogAction("Replace records", ActionKind.DESTRUCTIVE) { confirmFinal = false; d.deleteRequests++
            d.lastOutcome = "Replace simulated. No file was read and your real records were not touched." },
    ), icon = Icons.Outlined.Restore, iconTint = LocalLabRoles.current.destructive, tag = "replace-step-2") {
        Text("Safety backup: written before replacing (demo). Last backup: ${d.lastBackupDays} days ago.")
    }
}

/** Separated destructive section: warning icon, heading text and spacing, not only red. */
@Composable
internal fun DangerZone(content: LabGroupScope.() -> Unit) {
    Spacer(Modifier.height(4.dp))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
        Icon(Icons.Outlined.WarningAmber, null, tint = LocalLabRoles.current.destructive, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text("Danger zone", style = MaterialTheme.typography.titleSmall, color = LocalLabRoles.current.destructive,
            modifier = Modifier.semantics { heading() }.testTag("danger-zone"))
    }
    LabGroup(content = content)
}

/* ---------- Terms & Privacy and documents ---------- */

@Composable
private fun LegalPage(lab: LabState, back: () -> Unit) {
    LabPage("Terms & Privacy", lab.scroll(LabRoute.LEGAL), back) {
        StatusBanner(StatusKind.INFO, "Mock documents", "The app's actual Terms & Privacy reader in Profile is unchanged.")
        LabGroup {
            row { NavRow("Terms of Service", null, Icons.AutoMirrored.Outlined.Article, Accent.NEUTRAL) { lab.open(LabRoute.DOC_TERMS) } }
            row { NavRow("Privacy Policy", null, Icons.Outlined.PrivacyTip, Accent.NEUTRAL) { lab.open(LabRoute.DOC_PRIVACY) } }
            row { NavRow("Consumer Health Data Privacy Policy", null, Icons.Outlined.HealthAndSafety, Accent.NEUTRAL) { lab.open(LabRoute.DOC_HEALTH) } }
        }
    }
}

@Composable
private fun DocumentPage(lab: LabState, route: LabRoute, back: () -> Unit) {
    LabPage(route.title, lab.scroll(route), back, subtitle = "Mock document") {
        StatusBanner(StatusKind.WARNING, "Placeholder text",
            "This is not the legal document. The real reader and the approved drafts are unchanged." +
                if (lab.demo.reopenDisclosure) " Back returns to the authorization you were reviewing." else "")
        repeat(4) { i ->
            Text("Section ${i + 1}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text("Placeholder paragraph used to judge reading width, line spacing and Back navigation in the lab. " +
                "The real documents are reviewed and published separately.", style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/* ---------- About ---------- */

@Composable
private fun AboutPage(lab: LabState, back: () -> Unit) {
    LabPage("About Pumping", lab.scroll(LabRoute.ABOUT), back) {
        LabGroup {
            row { InfoRow("Version", BuildConfig.VERSION_NAME, Icons.Outlined.Info) }
            row { InfoRow("Build", "GUI development · ${BuildConfig.VERSION_CODE}", Icons.Outlined.Build) }
            row { InfoRow("Product palette", LabProductTheme.DEFAULT.label, Icons.Outlined.Palette) }
        }
        Text("Local-first: your records stay on this device unless you turn on synchronization.",
            style = MaterialTheme.typography.bodyMedium, color = LocalLabRoles.current.supporting)
    }
}
