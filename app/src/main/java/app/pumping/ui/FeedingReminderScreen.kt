package app.pumping.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import app.pumping.PumpViewModel
import app.pumping.data.*
import app.pumping.domain.*
import kotlinx.coroutines.flow.first

/** A standalone one-time action. Automatic preferences are intentionally not edited here. */
@Composable
fun FeedingReminderScreen(vm:PumpViewModel,s:Settings,permission:()->Unit,close:()->Unit) {
    val alarm by vm.feedingAlarm.collectAsState()
    var time by rememberSaveable{mutableLongStateOf(0)}
    var initial by rememberSaveable{mutableLongStateOf(0)}
    var loaded by rememberSaveable{mutableStateOf(false)}
    var picker by rememberSaveable{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)};var discard by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(Unit){if(!loaded){val a=vm.store.feedingAlarm.first();time=a.snoozeAt.takeIf{it>0} ?: a.due.takeIf{it>0} ?: nextReminder(System.currentTimeMillis(),s.feedingMinutes);initial=time;loaded=true}}
    fun requestClose(){if(time==initial)close() else discard=true}
    BackHandler{if(picker)picker=false else requestClose()}
    EditorLayout("Set feeding reminder",{requestClose()},{
        if(time<=System.currentTimeMillis())error="Choose a future reminder time" else {
            busy=true;vm.launch{try{vm.app.feedingReminders.manual(vm.app,time);permission();close()}finally{busy=false}}
        }
    },enabled=loaded && !busy && !picker,customizationStore=vm.store) {
        CardBlock {
            val pending=alarm.snoozeAt.takeIf{it>0} ?: alarm.due
            Text(if(pending>0)"Scheduled: ${dateTime(pending,s)}${if(alarm.automatic)" · automatic" else " · one-time"}" else "No feeding reminder scheduled")
            SessionTimestamp("Reminder",time,s,picker,loaded && !busy,{picker=false},{picker=!picker},{picker=false}){time=it}
            Text("One notification. Saving replaces the pending feeding reminder. With Automatic enabled, the next feeding can replace this time.",style=MaterialTheme.typography.bodySmall)
            if(pending>0)TextButton({vm.launch{vm.app.feedingReminders.manual(vm.app,0);close()}}){Text("Cancel scheduled feeding reminder")}
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
        CardBlock {ReminderDeliverySettings(vm,permission,feeding=true)}
    }
    if(discard)Confirm("Discard feeding reminder changes?","Unsaved reminder time will be lost.",{discard=false},close)
}

@Composable internal fun FeedingAutomaticControls(enabled:Boolean,change:(Boolean)->Unit,minutes:String,changeMinutes:(String)->Unit,start:Long?,s:Settings) {
    Text("Automatic feeding reminder",style=MaterialTheme.typography.titleMedium)
    Toggle("Automatic feeding reminders",enabled,change)
    Field("Minutes after feeding starts",minutes,changeMinutes,true)
    Text("One reminder after the latest feeding starts. Another feeding schedules the next reminder.",style=MaterialTheme.typography.bodySmall)
    val interval=minutes.toIntOrNull()?.takeIf{it in 1..10080}
    if(enabled && start!=null && interval!=null) {
        val due=start+interval*60000L
        Text(if(due>System.currentTimeMillis())"From latest Start: ${dateTime(due,s)}" else "This feeding's reminder time has passed.")
    }
}

@Composable fun FeedingAutomaticSettingsScreen(vm:PumpViewModel,s:Settings,permission:()->Unit,close:()->Unit) {
    val records by vm.feedings.collectAsState()
    var minutes by rememberSaveable{mutableStateOf(s.feedingMinutes.toString())}
    var automatic by rememberSaveable{mutableStateOf(s.feedingAutomatic)}
    val initial=remember{EditorSnapshot(listOf(minutes,automatic.toString()))}
    var discard by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    fun requestClose(){if(EditorSnapshot(listOf(minutes.toIntOrNull()?.toString() ?: minutes,automatic.toString()))==initial)close() else discard=true}
    BackHandler{requestClose()}
    EditorLayout("Feeding reminders",{requestClose()},{
        val interval=minutes.toIntOrNull()?.takeIf{it in 1..10080}
        if(interval==null)error="Choose an interval of 1–10080 minutes" else vm.launch{vm.app.feedingReminders.options(vm.app,interval,s.feedingReference,automatic);if(automatic)permission();close()}
    },customizationStore=vm.store) {
        CardBlock{FeedingAutomaticControls(automatic,{automatic=it},minutes,{minutes=it},latestFeeding(records,System.currentTimeMillis())?.start,s);error?.let{Text(it,color=MaterialTheme.colorScheme.error)}}
        CardBlock{ReminderDeliverySettings(vm,permission,feeding=true)}
    }
    if(discard)Confirm("Discard feeding reminder changes?","Unsaved reminder options will be lost.",{discard=false},close)
}
