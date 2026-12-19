package app.pumping.reminders

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import app.pumping.PumpingApp
import app.pumping.data.*
import app.pumping.domain.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One pending occurrence, independent of Pump. Automatic delivery consumes a feeding event. */
/** [systemEffects]: as in [Reminders]; false only in the synthetic scenario process. */
class FeedingReminders(private val context:Context, private val systemEffects:Boolean=true) {
    private val mutex=Mutex()
    private fun key(f:Feeding?)=f?.let{"${it.id}:${it.start}"}.orEmpty()
    private fun recordKey(event:String)=event.substringBeforeLast(':',event)
    private fun cancelVisible(){if(systemEffects)context.getSystemService(NotificationManager::class.java).cancel("feeding".hashCode())}
    private fun arm(app:PumpingApp,state:FeedingAlarmState) {
        app.reminders.schedule("feeding",if(state.enabled)state.due else 0,state.token)
        app.reminders.schedule("feeding-snooze",if(state.enabled)state.snoozeAt else 0,state.snoozeToken)
    }
    private suspend fun reconcile(app:PumpingApp,optionsChanged:Boolean=false) {
        val s=app.settings.settings.first();val now=System.currentTimeMillis()
        val last=latestFeeding(app.repository.feeding.allFeedings(),now);val event=key(last)
        val before=app.settings.feedingAlarm.first();var state=before
        if(state.version<2) {
            // Preserve a chosen time. Retire old recurring slots, retaining an explicit snooze.
            val legacyFirst=last?.let{feedingReferenceTime(it,s.feedingReference)+s.feedingMinutes*60000L}
            val consumed=state.visibleToken.isNotEmpty() || (state.automatic && state.due>0 && state.due!=legacyFirst) || (!state.enabled && s.feedingAutomatic)
            state=state.copy(version=2,basis=event,handledEvents=state.handledEvents+if(consumed || (!state.automatic && state.enabled))listOfNotNull(last?.id) else emptyList())
            if(state.automatic)state=if(consumed)state.copy(due=0,token="") else state.copy(due=last?.let{it.start+s.feedingMinutes*60000L} ?: 0,token=newId())
        }
        val eventChanged=state.basis!=event
        if(s.feedingAutomatic && (eventChanged || (optionsChanged && (state.automatic || !state.enabled)))) {
            val handled=state.handledEvents
            val due=last?.let{it.start+s.feedingMinutes*60000L} ?: 0
            val eligible=event.isNotEmpty() && last?.id !in handled && due>now
            state=FeedingAlarmState(handledEvents=if(!eligible && event.isNotEmpty())handled+last!!.id else handled,
                automatic=true,enabled=eligible,due=if(eligible)due else 0,token=if(eligible)newId() else "",basis=event)
            cancelVisible()
        } else if(!s.feedingAutomatic && state.automatic) {
            state=FeedingAlarmState(handledEvents=state.handledEvents,basis=event);cancelVisible()
        } else if(eventChanged)state=state.copy(basis=event)
        // An already armed overdue occurrence stays armed for one late delivery. Never advance it.
        if(state!=before)app.settings.saveFeedingAlarm(state)
        arm(app,state)
    }
    suspend fun restore(app:PumpingApp)=mutex.withLock{reconcile(app)}
    suspend fun options(app:PumpingApp,minutes:Int,reference:PumpReference,automatic:Boolean)=mutex.withLock {
        reconcile(app)
        val old=app.settings.settings.first()
        // Retain the old reference preference for backup compatibility; interim scheduling uses Start.
        app.settings.feedingOptions(minutes,reference,automatic)
        reconcile(app,old.feedingMinutes!=minutes || old.feedingAutomatic!=automatic)
    }
    suspend fun manual(app:PumpingApp,time:Long)=mutex.withLock {
        reconcile(app)
        val before=app.settings.feedingAlarm.first();val event=key(latestFeeding(app.repository.feeding.allFeedings(),System.currentTimeMillis()))
        val state=FeedingAlarmState(handledEvents=before.handledEvents+listOfNotNull(event.takeIf{it.isNotEmpty()}?.let(::recordKey)),
            enabled=time>0,due=time.coerceAtLeast(0),token=if(time>0)newId() else "",basis=event)
        app.settings.saveFeedingAlarm(state);cancelVisible();arm(app,state)
    }
    suspend fun receive(app:PumpingApp,intent:Intent,now:Long)=mutex.withLock {
        reconcile(app)
        val state=app.settings.feedingAlarm.first();val token=intent.getStringExtra("token").orEmpty();val kind=intent.action
        if(kind==Reminders.FEED_SNOOZE || kind==Reminders.FEED_DISMISS) {
            if(token.isEmpty() || token!=state.visibleToken)return@withLock
            val next=if(kind==Reminders.FEED_SNOOZE && state.enabled)state.copy(visibleToken="",due=0,token="",snoozeAt=now+300000,snoozeToken=newId()) else state.copy(visibleToken="")
            app.settings.saveFeedingAlarm(next);cancelVisible();arm(app,next);return@withLock
        }
        val snooze=kind=="feeding-snooze";val due=if(snooze)state.snoozeAt else state.due;val expected=if(snooze)state.snoozeToken else state.token
        if(!state.enabled || token.isEmpty() || token!=expected || due<=0 || intent.getLongExtra("due",-1)!=due || now+1000<due)return@withLock
        val next=state.copy(due=0,token="",snoozeAt=0,snoozeToken="",visibleToken=token,
            handledEvents=state.handledEvents+listOfNotNull(state.basis.takeIf{state.automatic && it.isNotEmpty()}?.let(::recordKey)))
        app.settings.saveFeedingAlarm(next);arm(app,next)
        if(!app.reminders.notify("feeding","It's time to feed",feedingNotificationText(app.repository.feeding.allFeedings(),PumpReference.START,now),token))app.settings.saveFeedingAlarm(next.copy(visibleToken=""))
    }
}
