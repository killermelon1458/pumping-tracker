package app.pumping

import android.Manifest
import android.app.*
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import app.pumping.domain.*
import app.pumping.reminders.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[26,31,33,35],application=ReminderTestApplication::class)
class FeedingRemindersTest {
    private lateinit var app:ReminderTestApplication
    private val manager get()=app.getSystemService(NotificationManager::class.java)
    private val now get()=System.currentTimeMillis()
    @Before fun setup(){app=ApplicationProvider.getApplicationContext();if(Build.VERSION.SDK_INT>=33)shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)}
    @After fun cleanup()=runBlocking{app.job.cancelAndJoin();app.db.close();app.preferenceFile.delete();Unit}
    private suspend fun seed():Feeding=app.repository.saveFeeding(Feeding(start=now-200*60000,end=now-180*60000,total=100000))
    private fun alarm(kind:String,s:FeedingAlarmState)=Intent(kind).putExtra("token",if(kind=="feeding-snooze")s.snoozeToken else s.token).putExtra("due",if(kind=="feeding-snooze")s.snoozeAt else s.due)
    @Test fun deliveryAndActionsNeverModifyPumpAlarmOrNotification()=runBlocking {
        seed();app.reminders.setPumpReminder(app,now+60000);val pump=app.settings.pumpAlarm.first()
        app.feedingReminders.manual(app,now+1000);val state=app.settings.feedingAlarm.first()
        app.reminders.receive(app,alarm("feeding",state),state.due)
        val n=manager.activeNotifications.single{it.id=="feeding".hashCode()}.notification
        assertEquals("It's time to feed",n.extras.getString(Notification.EXTRA_TITLE));assertTrue(n.extras.getString(Notification.EXTRA_TEXT)!!.startsWith("Last feeding 3h 20m"))
        assertEquals(listOf("Snooze 5 min","Dismiss"),n.actions.map{it.title.toString()})
        assertEquals(pump,app.settings.pumpAlarm.first())
        val shown=app.settings.feedingAlarm.first();app.reminders.receive(app,Intent(Reminders.FEED_SNOOZE).putExtra("token",shown.visibleToken),state.due)
        val snoozed=app.settings.feedingAlarm.first();assertEquals(state.due+300000,snoozed.snoozeAt);assertEquals(pump,app.settings.pumpAlarm.first());assertTrue(manager.activeNotifications.none{it.id=="feeding".hashCode()})
        app.reminders.receive(app,alarm("feeding-snooze",snoozed),snoozed.snoozeAt)
        val after=app.settings.feedingAlarm.first();app.reminders.receive(app,Intent(Reminders.FEED_DISMISS).putExtra("token",after.visibleToken),snoozed.snoozeAt)
        assertEquals("",app.settings.feedingAlarm.first().visibleToken);assertEquals(pump,app.settings.pumpAlarm.first());assertEquals(1,app.repository.feeding.allFeedings().size)
    }
    @Test fun automaticUsesReferenceAndReplacesAfterTimingEdits()=runBlocking {
        val f=seed();app.feedingReminders.options(app,240,PumpReference.START,true)
        val a=app.settings.feedingAlarm.first();assertEquals(f.start+240*60000,a.due)
        app.feedingReminders.options(app,240,PumpReference.END,true);val b=app.settings.feedingAlarm.first();assertEquals(f.end!!+240*60000,b.due);assertNotEquals(a.token,b.token)
        app.repository.saveFeeding(f.copy(end=f.end+600000));app.feedingReminders.restore(app);assertEquals(f.end+600000+240*60000,app.settings.feedingAlarm.first().due)
        app.repository.saveFeeding(app.repository.feeding.feeding(f.id)!!.copy(end=null));app.feedingReminders.restore(app);assertEquals(f.start+240*60000,app.settings.feedingAlarm.first().due)
        app.repository.deleteFeeding(f.id);app.feedingReminders.restore(app);assertEquals(0,app.settings.feedingAlarm.first().due)
    }
    @Test fun replayAndStaleNotificationActionsCannotDuplicateOrReplaceNewReminder()=runBlocking {
        seed();app.feedingReminders.manual(app,now+1000);val state=app.settings.feedingAlarm.first()
        app.reminders.receive(app,alarm("feeding",state),state.due);val handled=app.settings.feedingAlarm.first()
        app.reminders.receive(app,alarm("feeding",state),state.due);assertEquals(handled,app.settings.feedingAlarm.first());assertEquals(1,manager.activeNotifications.count{it.id=="feeding".hashCode()})
        app.feedingReminders.manual(app,now+900000);val replacement=app.settings.feedingAlarm.first()
        app.reminders.receive(app,Intent(Reminders.FEED_SNOOZE).putExtra("token",handled.visibleToken),state.due);assertEquals(replacement,app.settings.feedingAlarm.first())
    }
    @Test fun defaultIsDisabledAndManualWorksWithoutPreviousFeeding()=runBlocking {
        assertFalse(app.settings.settings.first().feedingAutomatic);app.feedingReminders.restore(app);assertFalse(app.settings.feedingAlarm.first().enabled)
        app.feedingReminders.manual(app,now+1000);val s=app.settings.feedingAlarm.first();app.reminders.receive(app,alarm("feeding",s),s.due)
        assertEquals("No previous feeding recorded.",manager.activeNotifications.single{it.id=="feeding".hashCode()}.notification.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(0,app.settings.feedingAlarm.first().due)
    }
    @Test fun restoreRetainsDurableGenerationAndDismissKeepsAutomaticFuture()=runBlocking {
        seed();app.feedingReminders.options(app,240,PumpReference.START,true);val state=app.settings.feedingAlarm.first()
        FeedingReminders(app).restore(app);assertEquals(state,app.settings.feedingAlarm.first())
        app.reminders.receive(app,alarm("feeding",state),state.due);val displayed=app.settings.feedingAlarm.first();assertTrue(displayed.due>state.due)
        app.reminders.receive(app,Intent(Reminders.FEED_DISMISS).putExtra("token",displayed.visibleToken),state.due)
        assertEquals(displayed.due,app.settings.feedingAlarm.first().due);assertTrue(app.settings.feedingAlarm.first().enabled)
    }
    @Test fun notificationDenialConsumesGenerationWithoutAffectingPump()=runBlocking {
        if(Build.VERSION.SDK_INT>=33)shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS) else manager.getNotificationChannel(Reminders.FEED_CHANNEL).let{manager.createNotificationChannel(NotificationChannel(Reminders.FEED_CHANNEL,"Feeding reminders",NotificationManager.IMPORTANCE_NONE))}
        app.reminders.setPumpReminder(app,now+60000);val pump=app.settings.pumpAlarm.first()
        app.feedingReminders.manual(app,now+1000);val state=app.settings.feedingAlarm.first();app.reminders.receive(app,alarm("feeding",state),state.due)
        assertTrue(manager.activeNotifications.none{it.id=="feeding".hashCode()});assertEquals("",app.settings.feedingAlarm.first().visibleToken);assertEquals(pump,app.settings.pumpAlarm.first())
    }
    @Test fun exactAlarmFallbackAndExistingChannelRestrictionsAreRespected()=runBlocking {
        if(Build.VERSION.SDK_INT>=31)ShadowAlarmManager.setCanScheduleExactAlarms(false)
        app.feedingReminders.manual(app,now+5000)
        assertTrue(shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.any{shadowOf(it.operation).savedIntent.action=="feeding"})
        manager.createNotificationChannel(NotificationChannel(Reminders.FEED_CHANNEL,"Feeding reminders",NotificationManager.IMPORTANCE_NONE))
        app.reminders.createChannels();assertEquals(NotificationManager.IMPORTANCE_NONE,manager.getNotificationChannel(Reminders.FEED_CHANNEL).importance)
        assertEquals(Reminders.FEED_CHANNEL,app.reminders.feedingChannelSettingsIntent().getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID))
        assertNotEquals(app.reminders.channelSettingsIntent().getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID),Reminders.FEED_CHANNEL)
    }
    @Test fun backupRestoresIntervalReferenceButNeverEnablesLiveReminder()=runBlocking {
        app.settings.feedingOptions(195,PumpReference.END,false);val backup=Backup(app.repository,app.settings);val text=backup.export()
        app.settings.feedingOptions(60,PumpReference.START,false);backup.import(text,applyLegacySettings=true)
        val s=app.settings.settings.first();assertEquals(195,s.feedingMinutes);assertEquals(PumpReference.END,s.feedingReference);assertFalse(s.feedingAutomatic);assertFalse(app.settings.feedingAlarm.first().enabled)
    }
}
