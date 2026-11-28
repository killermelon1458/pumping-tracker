package app.pumping.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import app.pumping.PumpViewModel
import app.pumping.data.*
import app.pumping.domain.*

@Composable
fun FeedingReminderScreen(vm:PumpViewModel,s:Settings,permission:()->Unit,close:()->Unit) {
    var minutes by rememberSaveable{mutableStateOf(s.feedingMinutes.toString())}
    var reference by rememberSaveable{mutableStateOf(s.feedingReference.name)}
    var automatic by rememberSaveable{mutableStateOf(s.feedingAutomatic)}
    var manual by rememberSaveable{mutableStateOf(false)}
    var time by rememberSaveable{mutableLongStateOf(nextReminder(System.currentTimeMillis(),s.feedingMinutes))}
    var picker by rememberSaveable{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var discard by remember{mutableStateOf(false)}
    val initial=remember{EditorSnapshot(listOf(minutes,reference,automatic.toString(),"no-manual"))}
    fun current()=EditorSnapshot(listOf(minutes.toIntOrNull()?.toString() ?: "draft:$minutes",reference,automatic.toString(),if(manual)time.toString() else "no-manual"))
    fun requestClose(){if(current()==initial)close() else discard=true}
    BackHandler{if(picker)picker=false else requestClose()}
    EditorLayout("Next Feeding",{requestClose()},{
        busy=true;vm.launch{try{
            val interval=minutes.toIntOrNull()?.takeIf{it in 1..10080} ?: error("Choose an interval of 1–10080 minutes")
            if(manual)require(time>System.currentTimeMillis()){ "Choose a future reminder time" }
            vm.app.feedingReminders.options(vm.app,interval,PumpReference.valueOf(reference),automatic)
            if(manual)vm.app.feedingReminders.manual(vm.app,time)
            if(automatic || manual)permission()
            close()
        }finally{busy=false}}
    },enabled=!busy && !picker,customizationStore=vm.store) {
        CardBlock {
            Text("Choose your own feeding reminder interval. No age-based schedule is generated.")
            Field("Feeding interval (minutes)",minutes,{minutes=it},true)
            Choices(listOf("Start of last feeding","End when recorded"),if(reference=="START")"Start of last feeding" else "End when recorded"){reference=if(it=="Start of last feeding")"START" else "END"}
            Text("If an end was not recorded, Start is used.")
            Toggle("Automatic feeding reminders",automatic,{automatic=it},"After a saved feeding, use your chosen interval. This is not a feeding recommendation.")
            Toggle("Set next feeding time",manual,{manual=it})
            if(manual)SessionTimestamp("Next feeding",time,s,picker,!busy,{picker=false},{picker=!picker},{picker=false}){time=it}
            TextButton({vm.launch{vm.app.feedingReminders.manual(vm.app,0)}}){Text("Cancel scheduled feeding reminder")}
        }
        CardBlock {ReminderDeliverySettings(vm,permission,feeding=true)}
    }
    if(discard)Confirm("Discard feeding reminder changes?","Unsaved reminder options will be lost.",{discard=false},close)
}
