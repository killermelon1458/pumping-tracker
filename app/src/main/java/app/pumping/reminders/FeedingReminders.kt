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

/** Uses shared OS scheduling capability, with wholly separate state, tokens, actions and channel. */
class FeedingReminders(private val context: Context) {
    private val mutex=Mutex()
    private fun basis(s: Settings, rows: List<Feeding>): String {
        val last=latestFeeding(rows,System.currentTimeMillis())
        return "${last?.id.orEmpty()}:${last?.start ?: 0}:${last?.end ?: 0}:${s.feedingMinutes}:${s.feedingReference.name}:${s.feedingAutomatic}"
    }
    private fun cancelVisible()=context.getSystemService(NotificationManager::class.java).cancel("feeding".hashCode())
    private fun arm(app:PumpingApp,state:FeedingAlarmState) {
        app.reminders.schedule("feeding",if(state.enabled)state.due else 0,state.token)
        app.reminders.schedule("feeding-snooze",if(state.enabled)state.snoozeAt else 0,state.snoozeToken)
    }
    private suspend fun reconcile(app:PumpingApp,force:Boolean=false) {
        val s=app.settings.settings.first();val rows=app.repository.feeding.allFeedings();val signature=basis(s,rows)
        val before=app.settings.feedingAlarm.first();var state=before
        if(force || state.basis!=signature) {
            if(s.feedingAutomatic) {
                val at=latestFeeding(rows,System.currentTimeMillis())?.let{feedingReferenceTime(it,s.feedingReference)}
                state=FeedingAlarmState(enabled=at!=null,automatic=true,due=at?.let{nextAutomaticPump(it,s.feedingMinutes,System.currentTimeMillis())} ?: 0,
                    token=if(at!=null)newId() else "",basis=signature)
                cancelVisible()
            } else if(state.automatic) {state=FeedingAlarmState(basis=signature);cancelVisible()}
        }
        if(state.automatic && state.due>0 && System.currentTimeMillis()-state.due>s.feedingMinutes*60000L) {
            state=state.copy(due=nextAutomaticPump(state.due,s.feedingMinutes,System.currentTimeMillis()),token=newId(),snoozeAt=0,snoozeToken="",visibleToken="")
            cancelVisible()
        }
        state=state.copy(basis=signature)
        if(state!=before)app.settings.saveFeedingAlarm(state)
        arm(app,state)
    }
    suspend fun restore(app:PumpingApp)=mutex.withLock{reconcile(app)}
    suspend fun options(app:PumpingApp,minutes:Int,reference:PumpReference,automatic:Boolean)=mutex.withLock {
        val old=app.settings.settings.first()
        app.settings.feedingOptions(minutes,reference,automatic)
        reconcile(app,old.feedingMinutes!=minutes || old.feedingReference!=reference || old.feedingAutomatic!=automatic)
    }
    suspend fun manual(app:PumpingApp,time:Long)=mutex.withLock {
        val signature=basis(app.settings.settings.first(),app.repository.feeding.allFeedings())
        val state=FeedingAlarmState(enabled=time>0,due=time.coerceAtLeast(0),token=if(time>0)newId() else "",basis=signature)
        app.settings.saveFeedingAlarm(state);cancelVisible();arm(app,state)
    }
    suspend fun receive(app:PumpingApp,intent:Intent,now:Long)=mutex.withLock {
        reconcile(app)
        val state=app.settings.feedingAlarm.first();val token=intent.getStringExtra("token").orEmpty();val kind=intent.action
        if(kind==Reminders.FEED_SNOOZE || kind==Reminders.FEED_DISMISS) {
            if(token.isEmpty() || token!=state.visibleToken)return@withLock
            val next=if(kind==Reminders.FEED_SNOOZE && state.enabled)state.copy(visibleToken="",snoozeAt=now+300000,snoozeToken=newId()) else state.copy(visibleToken="")
            app.settings.saveFeedingAlarm(next);cancelVisible();arm(app,next);return@withLock
        }
        val snooze=kind=="feeding-snooze";val due=if(snooze)state.snoozeAt else state.due;val expected=if(snooze)state.snoozeToken else state.token
        if(!state.enabled || token.isEmpty() || token!=expected || due<=0 || intent.getLongExtra("due",-1)!=due || now+1000<due)return@withLock
        val s=app.settings.settings.first()
        val next=if(snooze)state.copy(snoozeAt=0,snoozeToken="",visibleToken=token)
            else state.copy(due=if(state.automatic)nextAutomaticPump(due,s.feedingMinutes,now) else 0,token=newId(),visibleToken=token)
        app.settings.saveFeedingAlarm(next);arm(app,next)
        if(!app.reminders.notify("feeding","It's time to feed",feedingNotificationText(app.repository.feeding.allFeedings(),s.feedingReference,now),token))app.settings.saveFeedingAlarm(next.copy(visibleToken=""))
    }
}
