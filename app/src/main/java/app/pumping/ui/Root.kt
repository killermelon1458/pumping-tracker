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
    val reviewRecord: (String) -> Unit = { reviewFocus = it; sheet = "sync" }
    fun closeRecord(){sheet=if(resolutionId!=null)"sync" else "";resolutionId=null}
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
    val showSync = BuildConfig.TRACKING_SYNC && (syncStatus.enabled || syncStatus.paired)
    val controls: (@Composable () -> Unit)? =
        if (showSync || conflicts.isNotEmpty()) {
            { CompactSyncControls(syncStatus, showSync, conflicts.size, now, s,
                { context.startActivity(trackingSyncIntent(context)) },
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
        ShellDestination(DESTINATION_PROFILE, "Profile", { Icon(Icons.Outlined.Person, "Profile") }) { scope ->
            Column {
                conflictsOnly()
                Box(Modifier.weight(1f)) {
                    ProfileScreen(vm, s, requestNotification, { sheet = it }, headerTrailing = { scope.SettingsAction() },
                        openAppearance = { scope.openSettings(APPEARANCE_PAGE) })
                }
            }
        },
    )
    val settingsSections = pumpingSettingsSections(s, { sheet = it }, { shell.select(DESTINATION_PROFILE) },
        if (designLabAvailable) ({ entry: String -> designLab = entry }) else null,
        // The same activity, controller and authorization as Profile's Synchronization button (followup 16 CP4).
        SettingsSyncRows(BuildConfig.TRACKING_SYNC, compactSyncLabel(syncStatus, now, s), conflicts.size) { context.startActivity(trackingSyncIntent(context)) })
    AppShell(PUMPING_IDENTITY, destinations, shell, appearance, settingsSections) {
        if (sheet.isNotEmpty())
            Dialog(
                onDismissRequest = { if (sheet !in listOf("session", "bag", "use", "feeding", "feedingManual", "feedingReminder")) sheet = "" },
                properties =
                    DialogProperties(
                        usePlatformDefaultWidth = false,
                        decorFitsSystemWindows = false,
                    ),
            ) {
                Surface(Modifier.fillMaxSize().systemBarsPadding()) {
                    when (sheet) {
                        "sync" -> SyncReviewScreen(vm, s, { sheet=""; reviewFocus=null }, reviewFocus) { table,id,conflict->
                            val exists=if(table=="sessions")sessions.any{it.id==id} else feedings.any{it.id==id}
                            if(exists){resolutionId=conflict;editId=id;sheet=if(table=="sessions")"session" else "feeding"}
                            else vm.error.value="Select a recorded version first, then correct its details."
                        }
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
                        "feedingReminder" -> FeedingAutomaticSettingsScreen(vm,s,requestNotification,{sheet=""})
                        "formulas" -> FormulaManager(vm,{sheet=""})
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
                        "pumps" -> PumpManager(vm, { sheet = "" })
                        "goal" -> GoalEditor(vm, s, { sheet = "" })
                        else -> SettingsDetail(vm, s, sheet, requestNotification, { sheet = "" })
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


const val DESTINATION_PUMP = "pump"
const val DESTINATION_FEEDING = "feeding"
const val DESTINATION_STASH = "stash"
const val DESTINATION_STATS = "stats"
const val DESTINATION_PROFILE = "profile"

/**
 * Synchronization entry points, shared with Profile: [runtime] is true when the build includes the tracking
 * synchronization activity ([openActivity] starts it); otherwise only conflict review exists. [status] is the same real
 * label as the header pill (null before the runtime reports), never an invented metric.
 */
class SettingsSyncRows(val runtime: Boolean, val status: String?, val conflicts: Int, val openActivity: () -> Unit)

/**
 * Pumping's Settings rows (the shell adds Display → Appearance first). Rows lead only to features that exist today;
 * [open] opens one of the existing sheets. Synchronization opens the same activity and sheet as Profile.
 */
fun pumpingSettingsSections(
    s: Settings, open: (String) -> Unit, profile: () -> Unit, designLab: ((String) -> Unit)?, sync: SettingsSyncRows? = null,
) = buildList {
    add(SettingsSection("Tracking", listOf(
        SettingsEntry("reminders", "Pumping reminders", "Every ${s.reminderMinutes} min", Icons.Outlined.Notifications, action = { open("reminderSettings") }),
        SettingsEntry("feeding-reminders", "Feeding reminders", "Automatic feeding reminder options", Icons.Outlined.Alarm, action = { open("feedingReminder") }),
        SettingsEntry("storage", "Storage durations", "Fridge ${s.fridgeDays} d · Freezer ${s.freezerDays} d", Icons.Outlined.AcUnit, Accent.ALT, action = { open("storage") }),
        SettingsEntry("profile", "Units, time format and more", "Opens the Profile tab", Icons.Outlined.Person, action = profile),
    )))
    add(SettingsSection("Equipment", listOf(
        SettingsEntry("pumps", "My pumps", null, Icons.Outlined.WaterDrop, action = { open("pumps") }),
        SettingsEntry("formulas", "My formulas", null, Icons.Outlined.LocalDrink, action = { open("formulas") }),
        SettingsEntry("parts", "Pump parts reminder", null, Icons.Outlined.Build, action = { open("parts") }),
    )))
    if (sync != null) add(SettingsSection("Synchronization", if (sync.runtime) listOf(
        SettingsEntry("sync", "Synchronization", sync.status ?: "Pairing, connections and relay", Icons.Outlined.Sync, Accent.INFO,
            action = sync.openActivity),
        SettingsEntry("sync-review", "Conflict review",
            if (sync.conflicts > 0) "${sync.conflicts} to review" else "Recent synchronized changes", Icons.Outlined.RuleFolder,
            if (sync.conflicts > 0) Accent.WARNING else Accent.INFO, action = { open("sync") }),
    ) else listOf(
        SettingsEntry("sync-review", "Synchronization · conflict review",
            if (sync.conflicts > 0) "${sync.conflicts} to review" else null, Icons.Outlined.RuleFolder,
            if (sync.conflicts > 0) Accent.WARNING else Accent.INFO, action = { open("sync") }),
    )))
    add(SettingsSection("About", listOf(
        SettingsEntry("privacy", "Privacy & About", null, Icons.Outlined.PrivacyTip, Accent.NEUTRAL, action = { open("privacy") }),
    )))
    if (designLab != null) add(SettingsSection("Development", listOf(
        SettingsEntry("gallery", "Component gallery", "Every shared component and state, in the current appearance",
            Icons.Outlined.Widgets, Accent.INFO, action = { designLab("gallery") }),
        SettingsEntry("playground", "Tracking playground (simulated)", "Real Pump and Feeding screens over synthetic records. Changes nothing.",
            Icons.Outlined.Science, Accent.WARNING, action = { designLab("playground") }),
    ), footer = "GUI development builds only."))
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

internal fun trackingSyncIntent(context: Context) = Intent().setClassName(
    context.packageName, "app.pumping.sync.preview.TrackingSynchronizationActivity",
)
