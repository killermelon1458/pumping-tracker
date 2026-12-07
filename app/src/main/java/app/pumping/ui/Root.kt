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
                    if (BuildConfig.SYNC_INTERFACE_TEST_DATA && tab in listOf(0, 1, 4)) {
                        Text("Synthetic test data only", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    }
                    val showSync = BuildConfig.SYNC_INTERFACE_TEST_DATA && syncStatus.enabled && !syncStatus.paused &&
                        tab in listOf(0, 1, 4)
                    if (showSync || conflicts.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            if (showSync) {
                                val last = syncStatus.lastSynced?.takeIf { it <= now }
                                val label = when {
                                    syncStatus.transferring -> "Syncing…"
                                    syncStatus.pending > syncStatus.custody -> "Changes pending"
                                    syncStatus.custody > 0 -> "Awaiting device"
                                    syncStatus.actionable != null -> "Sync unavailable"
                                    syncStatus.awaitingApproval -> "Review shared history"
                                    !syncStatus.paired -> "Pair a device"
                                    last == null -> "Waiting for sync"
                                    now - last < 60_000 -> "Synced"
                                    else -> "Last synced ${dateTime(last, s)}"
                                }
                                FilledTonalButton({ context.startActivity(trackingSyncIntent(context)) },
                                    Modifier.testTag("tracking-sync-status")) {
                                    if (syncStatus.transferring) {
                                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(label)
                                }
                            }
                            if (conflicts.isNotEmpty()) {
                                TextButton({ reviewFocus = null; sheet = "sync" }, Modifier.testTag("sync-conflict-banner")) {
                                    Icon(Icons.Outlined.Warning, null, tint = MaterialTheme.colorScheme.error)
                                    Spacer(Modifier.width(4.dp))
                                    Text("${conflicts.size} unresolved ${if (conflicts.size == 1) "conflict" else "conflicts"}")
                                }
                            }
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
                                conflicts = affectedRecords, review = reviewRecord,
                            )
                        4 -> FeedingScreen(feedings,s,now,{editId=null;sheet="feeding"},{editId=it.id;sheet="feeding"},{sheet="feedingManual"}, affectedRecords, reviewRecord)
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
                                conflicts = affectedRecords, review = reviewRecord,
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
