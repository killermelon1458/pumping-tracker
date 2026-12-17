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
    val tabState = rememberSaveableStateHolder()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var sheet by rememberSaveable { mutableStateOf("") }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var resolutionId by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewFocus by rememberSaveable { mutableStateOf<String?>(null) }
    val affectedRecords = remember(conflicts) { conflicts.recordConflictIds() }
    val reviewRecord: (String) -> Unit = { reviewFocus = it; sheet = "sync" }
    fun closeRecord(){sheet=if(resolutionId!=null)"sync" else "";resolutionId=null}
    var bagId by rememberSaveable { mutableStateOf<String?>(null) }
    var designLab by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(openFeeding) { if(openFeeding) {tab=4;vm.openFeeding.value=false} }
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
    SideEffect {
        (context as? Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars =
                !s.dark
        }
    }
    PumpingTheme(s.dark) {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    val labels = listOf("Pump", "Feeding", "Stash", "Stats", "Profile")
                    // Keep existing saved navigation identities; Feeding gets a new stable ID.
                    val routes = listOf(0,4,1,2,3)
                    val icons =
                        listOf(
                            Icons.Outlined.WaterDrop,
                            Icons.Outlined.ChildCare,
                            Icons.Outlined.AcUnit,
                            Icons.Outlined.BarChart,
                            Icons.Outlined.Person,
                        )
                    labels.forEachIndexed { i, label ->
                        NavigationBarItem(
                            modifier = Modifier.testTag("tab-${label.lowercase()}"),
                            selected = tab == routes[i],
                            onClick = { tab = routes[i] },
                            icon = { if(routes[i]==4) Icon(painterResource(R.drawable.ic_feeding_bottle),label,Modifier.size(24.dp)) else Icon(icons[i], label) },
                            label = { Text(label,maxLines=1,overflow=TextOverflow.Ellipsis) },
                            colors =
                                NavigationBarItemDefaults.colors(
                                    indicatorColor =
                                        (if (routes[i] == 1) MaterialTheme.colorScheme.secondary
                                            else MaterialTheme.colorScheme.primary)
                                            .copy(alpha = 0.15f),
                                    selectedIconColor =
                                        if (routes[i] == 1) MaterialTheme.colorScheme.secondary
                                        else MaterialTheme.colorScheme.primary,
                                    selectedTextColor =
                                        if (routes[i] == 1) MaterialTheme.colorScheme.secondary
                                        else MaterialTheme.colorScheme.primary,
                                ),
                        )
                    }
                }
            }
        ) { padding ->
            Box(Modifier.padding(padding)) {
                Column {
                    // GUI development build only: entry to the simulated Settings design laboratory. Pump and Feeding
                    // place it at the end of their "Last …" header row; the other tabs keep it in its own row.
                    val labEntry: (@Composable () -> Unit)? = if (designLabAvailable) { {
                        IconButton({ designLab = true }, Modifier.testTag("design-lab-entry")) {
                            Icon(Icons.Outlined.Settings, "Settings (design lab)")
                        }
                    } } else null
                    if (labEntry != null && tab != 0 && tab != 4) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { labEntry() }
                    val showSync = BuildConfig.TRACKING_SYNC && (syncStatus.enabled || syncStatus.paired)
                    val controls: (@Composable () -> Unit)? =
                        if (showSync || conflicts.isNotEmpty()) {
                            { CompactSyncControls(syncStatus, showSync, conflicts.size, now, s,
                                { context.startActivity(trackingSyncIntent(context)) },
                                { reviewFocus = null; sheet = "sync" }) }
                        } else null
                    if (tab == 2 || tab == 3) {
                        if (conflicts.isNotEmpty()) Box(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                            CompactSyncControls(syncStatus, false, conflicts.size, now, s, {},
                                { reviewFocus = null; sheet = "sync" })
                        }
                    }
                    Box(Modifier.weight(1f)) {
                tabState.SaveableStateProvider(tab) {
                    when (tab) {
                        0 ->
                            PumpScreen(
                                sessions,
                                s,
                                now,
                                timer,
                                { sheet = "reminder" },
                                { sheet = "timer" },
                                {
                                    editId = null
                                    sheet = "session"
                                },
                                {
                                    editId = it.id
                                    sheet = "session"
                                },
                                stashedSessionIds = bags.mapNotNull { it.bag.sourceSession }.toSet(),
                                detailedSessionIds = detailedSessionIds.toSet(),
                                conflicts = affectedRecords, review = reviewRecord, headerControls = controls,
                                headerTrailing = labEntry,
                            )
                        4 -> FeedingScreen(feedings,s,now,{editId=null;sheet="feeding"},{editId=it.id;sheet="feeding"},{sheet="feedingManual"}, affectedRecords, reviewRecord, controls, labEntry)
                        1 ->
                            StashScreen(
                                bags,
                                movements,
                                s,
                                now,
                                { sheet = "bag" },
                                {
                                    bagId = null
                                    sheet = "use"
                                },
                                {
                                    bagId = it
                                    sheet = "detail"
                                },
                                conflicts = affectedRecords, review = reviewRecord, headerControls = controls,
                            )
                        2 -> StatsScreen(sessions, bags, movements, s, now, { sheet = "goal" }, pumps, phases, feedings)
                        3 -> ProfileScreen(vm, s, requestNotification, { sheet = it })
                    }
                }
                    }
                }
            }
        }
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
        if (designLabAvailable && designLab)
            Dialog(
                onDismissRequest = { designLab = false },
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) { DesignLabScreen(s.dark) { designLab = false } }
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


internal fun trackingSyncIntent(context: Context) = Intent().setClassName(
    context.packageName, "app.pumping.sync.preview.TrackingSynchronizationActivity",
)
