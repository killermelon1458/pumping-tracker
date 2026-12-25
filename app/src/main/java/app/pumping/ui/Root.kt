package app.pumping.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pumping.*
import app.pumping.R
import app.pumping.data.*
import app.pumping.sync.TrackingSyncStatusStore
import app.pumping.ui.foundation.Accent
import app.pumping.ui.foundation.GroupLayout
import app.pumping.ui.foundation.IconStyle
import app.pumping.ui.foundation.LightSurface
import app.pumping.ui.foundation.ProductPalette
import app.pumping.ui.foundation.ThemeMode
import app.pumping.ui.shell.*
import app.pumping.sync.saveSharedJourney
import androidx.compose.foundation.isSystemInDarkTheme
import kotlinx.coroutines.delay

@Composable
fun PumpingRoot(vm: PumpViewModel) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val conflicts by vm.syncConflicts.collectAsStateWithLifecycle()
    val syncStatus by TrackingSyncStatusStore.status.collectAsStateWithLifecycle()
    val feedings by vm.feedings.collectAsStateWithLifecycle()
    val openFeeding by vm.openFeeding.collectAsStateWithLifecycle()
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val pumps by vm.pumps.collectAsStateWithLifecycle()
    val phases by vm.phases.collectAsStateWithLifecycle()
    val detailedSessionIds by vm.detailedSessionIds.collectAsStateWithLifecycle()
    val bags by vm.bags.collectAsStateWithLifecycle()
    val movements by vm.movements.collectAsStateWithLifecycle()
    val timer by vm.timer.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val shell = rememberShellState(DESTINATION_PUMP)
    var sheet by rememberSaveable { mutableStateOf("") }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var resolutionId by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewFocus by rememberSaveable { mutableStateOf<String?>(null) }
    val affectedRecords = remember(conflicts) { conflicts.recordConflictIds() }
    // A correction started from Settings → Conflict review returns to that page (still shown under the editor).
    var reviewInSettings by rememberSaveable { mutableStateOf(false) }
    val reviewRecord: (String) -> Unit = { reviewFocus = it; sheet = "sync" }
    fun closeRecord(){sheet=if(resolutionId!=null && !reviewInSettings)"sync" else "";resolutionId=null;reviewInSettings=false}
    var bagId by rememberSaveable { mutableStateOf<String?>(null) }
    var designLab by rememberSaveable { mutableStateOf("") } // "", "gallery" or "playground" (GUI development builds)
    LaunchedEffect(openFeeding) { if(openFeeding) {shell.select(DESTINATION_FEEDING);vm.openFeeding.value=false} }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val context = LocalContext.current
    val syncPage = remember(context) { syncSettingsPageSource(context) }
    var permissionNotice by remember { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionNotice = !granted
        }
    val requestNotification: () -> Unit = {
        if (
            Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
        )
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val appearance = AppearanceController(
        appearanceOf(s),
        setMode = { m -> vm.launch { vm.store.saveThemeMode(m.name.lowercase()) } },
        setLayout = { l -> vm.launch { vm.store.saveAppearance(GROUP_LAYOUT_KEY, l.name) } },
        setLight = { l -> vm.launch { vm.store.saveAppearance(LIGHT_SURFACE_KEY, l.name) } },
        setPalette = { p -> vm.launch { vm.store.saveAppearance(PALETTE_KEY, p.name) } },
        setIcons = { i -> vm.launch { vm.store.saveAppearance(ICON_STYLE_KEY, i.name) } },
    )
    // A synthetic scenario (docs/gui/SYNTHETIC_SCENARIOS.md) has no synchronization runtime, only its own conflict review.
    val scenario = vm.app.scenario != null
    val showSync = BuildConfig.TRACKING_SYNC && !scenario && (syncStatus.enabled || syncStatus.paired)
    val controls: (@Composable () -> Unit)? =
        if (showSync || conflicts.isNotEmpty()) {
            { CompactSyncControls(syncStatus, showSync, conflicts.size, now, s,
                // The one Synchronization destination: Settings → Synchronization (followup 17 CP8).
                { if (syncPage != null) shell.openSettings("sync") else context.startActivity(trackingSyncIntent(context)) },
                { reviewFocus = null; sheet = "sync" }) }
        } else null
    @Composable fun conflictsOnly() {
        if (conflicts.isNotEmpty()) Box(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            CompactSyncControls(syncStatus, false, conflicts.size, now, s, {}, { reviewFocus = null; sheet = "sync" })
        }
    }
    // Destinations in their existing order. IDs are stable (saved navigation; future visibility and order settings).
    val destinations = listOf(
        ShellDestination(DESTINATION_PUMP, "Pump", { Icon(Icons.Outlined.WaterDrop, "Pump") }) { scope ->
            PumpScreen(
                sessions, s, now, timer,
                { sheet = "reminder" },
                { sheet = "timer" },
                { editId = null; sheet = "session" },
                { editId = it.id; sheet = "session" },
                stashedSessionIds = bags.mapNotNull { it.bag.sourceSession }.toSet(),
                detailedSessionIds = detailedSessionIds.toSet(),
                conflicts = affectedRecords, review = reviewRecord, headerControls = controls,
                headerTrailing = { scope.SettingsAction() },
            )
        },
        ShellDestination(DESTINATION_FEEDING, "Feeding", { Icon(painterResource(R.drawable.ic_feeding_bottle), "Feeding", Modifier.size(24.dp)) }) { scope ->
            FeedingScreen(feedings,s,now,{editId=null;sheet="feeding"},{editId=it.id;sheet="feeding"},{sheet="feedingManual"}, affectedRecords, reviewRecord, controls) { scope.SettingsAction() }
        },
        ShellDestination(DESTINATION_STASH, "Stash", { Icon(Icons.Outlined.AcUnit, "Stash") }, DestinationAccent.SECONDARY) { scope ->
            StashScreen(
                bags, movements, s, now,
                { sheet = "bag" },
                { bagId = null; sheet = "use" },
                { bagId = it; sheet = "detail" },
                conflicts = affectedRecords, review = reviewRecord, headerControls = controls,
                headerTrailing = { scope.SettingsAction() },
            )
        },
        ShellDestination(DESTINATION_STATS, "Stats", { Icon(Icons.Outlined.BarChart, "Stats") }) { scope ->
            Column {
                conflictsOnly()
                Box(Modifier.weight(1f)) {
                    StatsScreen(sessions, bags, movements, s, now, { sheet = "goal" }, pumps, phases, feedings, headerTrailing = { scope.SettingsAction() })
                }
            }
        },
    )
    // Read the once-a-second clock only through a derived label: reading `now` here directly recomposed the whole root
    // (shell, tabs and Settings sections) every second, which showed as scroll jank (followup 16 CP7 bisect).
    val syncLabel by remember { derivedStateOf { compactSyncLabel(syncStatus, now, s) } }
    val prefs = remember(vm) { PreferenceActions(vm.store, vm::launch) }
    val devTools = remember(context) { developmentLaunchers(context).map { (label, intent) -> label to { context.startActivity(intent) } } }
    val deviceName = remember(context) { syncDeviceNameSource(context) }
    val consent = remember(context) { app.pumping.legal.syncConsentSource(context) }
    /** Corrects a conflicted record in its editor (an existing sheet), as conflict review always has. */
    fun resolveManually(table: String, id: String, conflict: String, fromSettings: Boolean) {
        val exists = if (table == "sessions") sessions.any { it.id == id } else feedings.any { it.id == id }
        if (exists) { reviewInSettings = fromSettings; resolutionId = conflict; editId = id; sheet = if (table == "sessions") "session" else "feeding" }
        else vm.error.value = "Select a recorded version first, then correct its details."
    }
    val settingsHooks = PumpingSettingsHooks(
        open = { sheet = it },
        // Settings rows host these sheets as pages (detail pane on wide windows), not as a full-window overlay.
        sheet = { id, close -> SettingsSheet(vm, s, id, requestNotification, close) },
        prefs = prefs,
        backupPage = { onBack -> BackupPage(vm, { shell.openSettings("sync-review") }, onBack) },
        diagnosticsPage = { onBack -> DiagnosticsPage(vm, onBack) },
        share = { context.startActivity(shareIntent()) },
        legal = { context.startActivity(legalDocumentsIntent(context)) },
        devTools = devTools,
        designLab = if (designLabAvailable && !scenario) ({ entry: String -> designLab = entry }) else null,
        // The same activity, controller and authorization as the former Profile Synchronization button (followup 16 CP4).
        sync = SettingsSyncRows(BuildConfig.TRACKING_SYNC && !scenario, syncLabel, conflicts.size,
            openActivity = { context.startActivity(trackingSyncIntent(context)) },
            // Followup 17 CP8: the runtime's own screen as a Settings page; the invitation rule follows the page.
            page = syncPage?.let { source -> { onBack -> source.Page(onBack) { !(shell.settingsOpen && shell.settingsPage == "sync") } } },
            reviewPage = { onBack ->
                SyncReviewScreen(vm, s, null, onBack) { table, id, conflict ->
                    resolveManually(table, id, conflict, fromSettings = true)
                }
            },
        ),
        legalPage = { onBack -> app.pumping.legal.LegalPage(onBack, consent) },
        storagePage = { close -> StoragePage(storageActions(vm, requestNotification), s, close) },
        savingsPage = { close -> SavingsPage(savingsActions(vm), s, close) },
        profilePage = { onBack -> ProfilePage(JourneyActions(vm::launch) { vm.repo.saveSharedJourney(it) }, s, deviceName, onBack) },
    )
    AppShell(PUMPING_IDENTITY, destinations, shell, appearance, pumpingSettingsSections(s, settingsHooks),
        leadSettings = pumpingLeadSections(s, settingsHooks)) {
        if (sheet.isNotEmpty())
            Dialog(
                onDismissRequest = { if (sheet !in listOf("session", "bag", "use", "feeding", "feedingManual", "feedingReminder", "goal")) sheet = "" },
                properties =
                    DialogProperties(
                        usePlatformDefaultWidth = false,
                        decorFitsSystemWindows = false,
                    ),
            ) {
                Surface(Modifier.fillMaxSize().systemBarsPadding()) {
                    when (sheet) {
                        "sync" -> PumpingFoundationTheme(s) { SyncReviewScreen(vm, s, reviewFocus, { sheet=""; reviewFocus=null }) { table,id,conflict->
                            resolveManually(table, id, conflict, fromSettings = false)
                        } }
                        "session" ->
                            if (editId != timer.id || timer.draftEnd > 0)
                                SessionEditor(
                                    vm,
                                    s,
                                    sessions.find { it.id == editId },
                                    if (editId == timer.id) timer else null,
                                    requestNotification,
                                    { closeRecord() },
                                    resolutionId=resolutionId,
                                )
                        "timer" ->
                            TimerScreen(
                                vm,
                                timer,
                                s,
                                requestNotification,
                                { sheet = "" },
                                {
                                    editId = it
                                    sheet = "session"
                                },
                            )
                        "reminder" ->
                            ReminderScreen(
                                vm,
                                s,
                                now,
                                requestNotification,
                                { sheet = "" },
                                { sheet = "reminderSettings" },
                            )
                        "feeding" -> if(editId==null || feedings.any{it.id==editId}) FeedingEditor(vm,s,feedings.find{it.id==editId},requestNotification,{closeRecord()},resolutionId=resolutionId) else Text("Loading feeding…")
                        "feedingManual" -> FeedingReminderScreen(vm,s,requestNotification,{sheet=""})
                        "bag" -> BagEditor(vm, s, { sheet = "" })
                        "use" -> UsageEditor(vm, s, bags, bagId, { sheet = "" })
                        "detail" ->
                            BagDetail(
                                vm,
                                s,
                                bags.find { it.bag.id == bagId },
                                movements,
                                { sheet = "" },
                                { sheet = "use" },
                            )
                        // Settings sheets: the same content Settings hosts in its detail pane (other entry points).
                        else -> SettingsSheet(vm, s, sheet, requestNotification) { sheet = "" }
                    }
                }
            }
        if (designLabAvailable && designLab.isNotEmpty())
            Dialog(
                onDismissRequest = { designLab = "" },
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                val a = appearanceOf(s)
                DesignLabScreen(designLab, a, a.palette(PUMPING_IDENTITY), s.darkTheme(isSystemInDarkTheme())) { designLab = "" }
            }
        if (error != null)
            AlertDialog(
                onDismissRequest = { vm.error.value = null },
                title = { Text("Unable to complete action") },
                text = { Text(error!!) },
                confirmButton = { TextButton({ vm.error.value = null }) { Text("OK") } },
            )
        if (permissionNotice)
            AlertDialog(
                onDismissRequest = { permissionNotice = false },
                title = { Text("Notifications are off") },
                text = {
                    Text(
                        "Records and timer still work. Enable notifications in Android app settings to receive reminders."
                    )
                },
                confirmButton = { TextButton({ permissionNotice = false }) { Text("OK") } },
            )
    }
}


/**
 * The Settings sheets (journey, reminders, storage, equipment, savings, About) with their existing implementations.
 * Settings hosts them as pages; the Pump reminder and Stats goal entry points still open them as overlays.
 */
@Composable
fun SettingsSheet(vm: PumpViewModel, s: Settings, id: String, notification: () -> Unit, close: () -> Unit) {
    when (id) {
        "feedingReminder" -> FeedingAutomaticSettingsScreen(vm, s, notification, close)
        "formulas" -> FormulaManager(vm, close)
        "pumps" -> PumpManager(vm, close)
        "storage" -> StoragePage(storageActions(vm, notification), s, close)
        "savings" -> SavingsPage(savingsActions(vm), s, close)
        "privacy" -> AboutPage(close)
        "goal" -> JourneyForm(JourneyActions(vm::launch) { vm.repo.saveSharedJourney(it) }, s, close, close)
        else -> SettingsDetail(vm, s, id, notification, close)
    }
}

/** The former sheet's writes, unchanged: the three durations, expiry alerts (asking for notifications), then reschedule. */
fun storageActions(vm: PumpViewModel, notification: () -> Unit) = FormActions<StorageDurations>(vm::launch) { v ->
    vm.store.int("fridge", v.fridge)
    vm.store.int("freezer", v.freezer)
    vm.store.int("deepDays", v.deep)
    vm.store.bool("expiryAlerts", v.alerts)
    if (v.alerts) notification()
    vm.app.reminders.restore(vm.app)
}

/** The former sheet's write, unchanged: the rate as plain decimal text under "savings". */
fun savingsActions(vm: PumpViewModel) = FormActions<java.math.BigDecimal>(vm::launch) { vm.store.string("savings", it.toPlainString()) }

const val DESTINATION_PUMP = "pump"
const val DESTINATION_FEEDING = "feeding"
const val DESTINATION_STASH = "stash"
const val DESTINATION_STATS = "stats"
/**
 * Retired destination ID (followup 17 CP3): the Profile tab was removed and its functions live in Settings → Profile
 * and the other Settings pages. Never reuse this ID. A saved selection of it falls back to the first destination (Pump).
 */
const val RETIRED_DESTINATION_PROFILE = "profile"


/**
 * Everything the Settings rows need from the app, so the section builder stays a plain function (tests pass fakes).
 * Every handler is the one the former Profile tab used (followup 16 parity; the tab was retired in followup 17).
 */
class PumpingSettingsHooks(
    val open: (String) -> Unit = {},
    /** Renders an existing Settings sheet as a Settings page; null (tests) opens it through [open] instead. */
    val sheet: (@Composable (id: String, close: () -> Unit) -> Unit)? = null,
    val prefs: PreferenceActions? = null,
    val backupPage: (@Composable (onBack: (() -> Unit)?) -> Unit)? = null,
    val diagnosticsPage: (@Composable (onBack: (() -> Unit)?) -> Unit)? = null,
    val share: () -> Unit = {},
    val legal: () -> Unit = {},
    val devTools: List<Pair<String, () -> Unit>> = emptyList(),
    val designLab: ((String) -> Unit)? = null,
    val sync: SettingsSyncRows? = null,
    /** Settings → Profile (journey and goal, device name); listed first, above Display. */
    val profilePage: (@Composable (onBack: (() -> Unit)?) -> Unit)? = null,
    /** Settings → Storage durations and Savings assumptions as shared pages (followup 17 CP4); null: the sheet route. */
    val storagePage: (@Composable (onBack: () -> Unit) -> Unit)? = null,
    val savingsPage: (@Composable (onBack: () -> Unit) -> Unit)? = null,
    /** About footer; tests pass a fixed text so references do not depend on the version name. */
    val footer: String = aboutFooter(),
    /** Settings → Terms & Privacy as a page owning both panes when wide (followup 17 CP7); null: the activity ([legal]). */
    val legalPage: (@Composable (onBack: (() -> Unit)?) -> Unit)? = null,
    /** Version shown on Privacy & About; tests pass a fixed value. */
    val version: String = BuildConfig.VERSION_NAME,
)

/**
 * Synchronization entry points (formerly also on the Profile tab): [runtime] is true when the build includes the tracking
 * synchronization activity ([openActivity] starts it); otherwise only conflict review exists. [status] is the same real
 * label as the header pill (null before the runtime reports), never an invented metric.
 */
class SettingsSyncRows(
    val runtime: Boolean, val status: String?, val conflicts: Int,
    /** Synchronization as a Settings page (followup 17 CP8); null: the row starts the activity. */
    val page: (@Composable (onBack: (() -> Unit)?) -> Unit)? = null,
    /** Conflict review as a Settings page (followup 17 CP8); null: the row opens the review sheet. */
    val reviewPage: (@Composable (onBack: (() -> Unit)?) -> Unit)? = null,
    val openActivity: () -> Unit,
)

/** Compatibility overload for callers that predate [PumpingSettingsHooks]. */
fun pumpingSettingsSections(s: Settings, open: (String) -> Unit, designLab: ((String) -> Unit)?,
                            sync: SettingsSyncRows? = null) =
    pumpingSettingsSections(s, PumpingSettingsHooks(open, designLab = designLab, sync = sync))

/**
 * Pumping's Settings rows (the shell adds Display → Appearance first): every Profile feature, grouped by purpose
 * (followup 16; docs/gui/SETTINGS_MIGRATION.md §3). Rows lead only to features that exist; sheets are the existing ones.
 */
fun pumpingSettingsSections(s: Settings, h: PumpingSettingsHooks) = buildList {
    val open = h.open
    /** A row for an existing sheet: a hosted page when the app supplies [PumpingSettingsHooks.sheet], else an action. */
    fun sheetRow(id: String, sheet: String, title: String, summary: String?, icon: androidx.compose.ui.graphics.vector.ImageVector,
                 accent: Accent = Accent.PRIMARY): SettingsEntry {
        val host = h.sheet
        return if (host != null) SettingsEntry(id, title, summary, icon, accent, page = { _ -> HostedSheetPage(sheet) { close -> host(sheet, close) } })
        else SettingsEntry(id, title, summary, icon, accent, action = { open(sheet) })
    }
    /** A shared form page (followup 17): closing returns to the list, or to the default page beside it. */
    fun formRow(id: String, form: (@Composable (onBack: () -> Unit) -> Unit)?, title: String, summary: String?,
                icon: androidx.compose.ui.graphics.vector.ImageVector, accent: Accent): SettingsEntry =
        if (form != null) SettingsEntry(id, title, summary, icon, accent, page = { _ ->
            val page = app.pumping.ui.shell.LocalSettingsPage.current
            form { page?.done() }
        }) else sheetRow(id, id, title, summary, icon, accent)
    add(SettingsSection("Tracking", listOfNotNull(
        h.prefs?.let { prefs -> SettingsEntry("units", "Units & time format",
            "Entry ${s.pumpingInputUnit} · display ${s.displayUnit} · ${if (s.clock24) "24h" else "12h"}", Icons.Outlined.Straighten,
            page = { onBack -> UnitsPage(s, prefs, onBack) }) },
        sheetRow("reminders", "reminderSettings", "Pumping reminders", "Every ${s.reminderMinutes} min", Icons.Outlined.Notifications),
        sheetRow("feeding-reminders", "feedingReminder", "Feeding reminders", "Automatic feeding reminder options", Icons.Outlined.Alarm),
    )))
    add(SettingsSection("Stash", listOfNotNull(
        formRow("storage", h.storagePage, "Storage durations",
            "Fridge ${s.fridgeDays} d · Freezer ${s.freezerDays} d" + if (s.deep) " · Deep ${s.deepDays} d" else "", Icons.Outlined.AcUnit, Accent.ALT),
        h.prefs?.let { SettingsEntry("deep", "Deep freezer", "Enable long-term storage location", Icons.Outlined.Kitchen, Accent.ALT,
            checked = s.deep, onCheckedChange = it::deepFreezer) },
    )))
    add(SettingsSection("Equipment", listOf(
        sheetRow("pumps", "pumps", "My pumps", null, Icons.Outlined.WaterDrop),
        sheetRow("formulas", "formulas", "My formulas", null, Icons.Outlined.LocalDrink),
        sheetRow("parts", "parts", "Pump parts reminder", null, Icons.Outlined.Build),
    )))
    add(SettingsSection("Statistics", listOf(
        formRow("savings", h.savingsPage, "Savings assumptions", "Formula cost used for savings", Icons.Outlined.Savings, Accent.SUCCESS),
    )))
    val sync = h.sync
    if (sync != null) add(SettingsSection("Synchronization", if (sync.runtime) listOf(
        sync.page?.let { SettingsEntry("sync", "Synchronization", sync.status ?: "Pairing, connections and relay", Icons.Outlined.Sync,
            Accent.INFO, page = it) }
            ?: SettingsEntry("sync", "Synchronization", sync.status ?: "Pairing, connections and relay", Icons.Outlined.Sync, Accent.INFO,
                action = sync.openActivity),
        reviewEntry(sync, "Conflict review", "Recent synchronized changes", open),
    ) else listOf(
        reviewEntry(sync, "Synchronization · conflict review", null, open),
    )))
    h.backupPage?.let { add(SettingsSection("Data", listOf(
        SettingsEntry("backup", "Backup & restore", "Import and export your records", Icons.Outlined.SettingsBackupRestore, Accent.SUCCESS, page = it),
    ))) }
    h.diagnosticsPage?.let { add(SettingsSection("Diagnostics", listOf(
        SettingsEntry("diagnostics", "Diagnostics", "Local logs for troubleshooting", Icons.Outlined.BugReport, Accent.NEUTRAL, page = it),
    ))) }
    add(SettingsSection("About", listOf(
        SettingsEntry("privacy", "Privacy & About", null, Icons.Outlined.PrivacyTip, Accent.NEUTRAL, page = { onBack -> AboutPage(onBack, h.version) }),
        h.legalPage?.let { SettingsEntry("legal", "Terms & Privacy", "Terms of Service and Privacy Policy", Icons.Outlined.Gavel, Accent.NEUTRAL,
            page = it, ownsPanes = true) }
            ?: SettingsEntry("legal", "Terms & Privacy", "Terms of Service and Privacy Policy", Icons.Outlined.Gavel, Accent.NEUTRAL, action = h.legal),
        SettingsEntry("share", "Share Pumping", null, Icons.Outlined.Share, Accent.NEUTRAL, action = h.share),
    ), footer = h.footer))
    val dev = buildList {
        h.designLab?.let { lab ->
            add(SettingsEntry("gallery", "Component gallery", "Every shared component and state, in the current appearance",
                Icons.Outlined.Widgets, Accent.INFO, action = { lab("gallery") }))
            add(SettingsEntry("playground", "Tracking playground (simulated)", "Real Pump and Feeding screens over synthetic records. Changes nothing.",
                Icons.Outlined.Science, Accent.WARNING, action = { lab("playground") }))
        }
        h.devTools.forEach { (label, launch) ->
            add(SettingsEntry("dev-" + label.lowercase().replace(' ', '-'), label, "Debug tool", Icons.Outlined.Construction, Accent.WARNING, action = launch))
        }
    }
    if (dev.isNotEmpty()) add(SettingsSection("Development", dev,
        footer = if (h.designLab != null) "GUI development builds only." else "Debug builds only."))
}

/**
 * Sections listed above the shell's Display section: Profile, at the very top of Settings (owner, 2026-12-18). Its
 * page holds the journey and goal and this device's synchronization name. Without a profile page (tests that do not
 * supply one) the journey stays reachable as its sheet.
 */
fun pumpingLeadSections(s: Settings, h: PumpingSettingsHooks): List<SettingsSection> {
    val journey = listOfNotNull(s.child.ifBlank { null }, s.goalEnd.ifBlank { null }?.let { "Goal $it" }).joinToString(" · ")
    val page = h.profilePage
    return listOf(SettingsSection("Profile", listOf(
        if (page != null) SettingsEntry("profile", "Profile", journey.ifBlank { "Journey, goal and device name" }, Icons.Outlined.Person,
            Accent.ALT, page = page)
        else SettingsEntry("profile", "Profile", journey.ifBlank { "Journey and goal" }, Icons.Outlined.Person, Accent.ALT,
            action = { h.open("goal") }),
    )))
}

/** Pumping's product identity: its name and build-time default palette (another product configures its own). */
val PUMPING_IDENTITY = ShellIdentity("Pumping", ProductPalette.PINK)

/**
 * The appearance choices stored in [Settings]. Unknown stored names (for example from a newer version) read as defaults;
 * an absent or unknown palette is null, meaning the product default.
 */
fun appearanceOf(s: Settings) = AppearanceChoice(
    mode = when { s.followSystemTheme -> ThemeMode.SYSTEM; s.dark -> ThemeMode.DARK; else -> ThemeMode.LIGHT },
    layout = GroupLayout.entries.firstOrNull { it.name == s.groupLayout } ?: GroupLayout.HYBRID,
    light = LightSurface.entries.firstOrNull { it.name == s.lightSurface } ?: LightSurface.STANDARD,
    palette = ProductPalette.entries.firstOrNull { it.name == s.palette },
    icons = IconStyle.entries.firstOrNull { it.name == s.iconStyle } ?: IconStyle.COLORFUL,
)

private fun reviewEntry(sync: SettingsSyncRows, title: String, idle: String?, open: (String) -> Unit): SettingsEntry {
    val summary = if (sync.conflicts > 0) "${sync.conflicts} to review" else idle
    val accent = if (sync.conflicts > 0) Accent.WARNING else Accent.INFO
    val page = sync.reviewPage
    return if (page != null) SettingsEntry("sync-review", title, summary, Icons.Outlined.RuleFolder, accent, page = page, ownsPanes = true)
    else SettingsEntry("sync-review", title, summary, Icons.Outlined.RuleFolder, accent, action = { open("sync") })
}

internal fun trackingSyncIntent(context: Context) = Intent().setClassName(
    context.packageName, "app.pumping.sync.preview.TrackingSynchronizationActivity",
)
