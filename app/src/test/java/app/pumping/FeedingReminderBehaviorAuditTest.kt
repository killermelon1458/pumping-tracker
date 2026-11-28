package app.pumping

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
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

/** Approved event-based behavior, superseding the 1.5.2 recurring-cadence characterization. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=ReminderTestApplication::class)
class FeedingReminderBehaviorAuditTest {
    private lateinit var app:ReminderTestApplication
    private val now get()=System.currentTimeMillis()
    @Before fun setup(){app=ApplicationProvider.getApplicationContext();shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)}
    @After fun cleanup()=runBlocking{app.job.cancelAndJoin();app.db.close();app.preferenceFile.delete();Unit}
    private suspend fun seed()=app.repository.saveFeeding(Feeding(start=now-60000,total=100000))
    private suspend fun state()=app.settings.feedingAlarm.first()
    private fun alarm(s:FeedingAlarmState,snooze:Boolean=false)=Intent(if(snooze)"feeding-snooze" else "feeding").putExtra("token",if(snooze)s.snoozeToken else s.token).putExtra("due",if(snooze)s.snoozeAt else s.due)
    private suspend fun auto(minutes:Int=180):Feeding{val f=seed();app.feedingReminders.options(app,minutes,PumpReference.START,true);return f}
    @Test fun automaticIsExactlyOneOccurrence()=runBlocking {
        val f=auto(170);val a=state();assertEquals(f.start+170*60000L,a.due)
        app.feedingReminders.receive(app,alarm(a),a.due);assertEquals(0L,state().due)
        app.feedingReminders.restore(app);assertEquals(0L,state().due)
        app.feedingReminders.receive(app,alarm(a),a.due+170*60000L);assertEquals(0L,state().due)
    }
    @Test fun dismissAndSettingsChangesCannotResurrectDeliveredEvent()=runBlocking {
        auto();val a=state();app.feedingReminders.receive(app,alarm(a),a.due)
        app.feedingReminders.receive(app,Intent(Reminders.FEED_DISMISS).putExtra("token",state().visibleToken),a.due)
        app.feedingReminders.options(app,200,PumpReference.END,true);assertEquals(0L,state().due)
        app.feedingReminders.options(app,200,PumpReference.END,false);app.feedingReminders.options(app,200,PumpReference.START,true)
        assertEquals(0L,state().due)
    }
    @Test fun correctingStartAfterDeliveryDoesNotResurrectSameFeeding()=runBlocking {
        val f=auto();val a=state();app.feedingReminders.receive(app,alarm(a),a.due)
        app.repository.saveFeeding(f.copy(start=f.start+30000));app.feedingReminders.restore(app)
        assertEquals(0L,state().due);assertTrue(f.id in state().handledEvents)
    }
    @Test fun newLatestFeedReplacesAutomaticAndRejectsOldToken()=runBlocking {
        auto();val a=state();val f=app.repository.saveFeeding(Feeding(start=now-1000,total=0,breastfeeding=true))
        app.feedingReminders.restore(app);val b=state();assertEquals(f.start+180*60000L,b.due);assertNotEquals(a.token,b.token)
        app.feedingReminders.receive(app,alarm(a),a.due);assertEquals(b,state())
    }
    @Test fun retroactiveEntryAndEndOrNotesEditsLeavePendingOccurrenceIntact()=runBlocking {
        val f=auto();val a=state();app.repository.saveFeeding(Feeding(start=f.start-60000,total=30000));app.feedingReminders.restore(app);assertEquals(a,state())
        app.repository.saveFeeding(f.copy(end=f.start+20000,notes="Synthetic edit"));app.feedingReminders.restore(app);assertEquals(a,state())
    }
    @Test fun startEditReplacesEventAndDeleteReconcilesSafely()=runBlocking {
        val f=auto();val old=state();val changed=app.repository.saveFeeding(f.copy(start=f.start+10000))
        app.feedingReminders.restore(app);assertEquals(changed.start+180*60000L,state().due);assertNotEquals(old.token,state().token)
        app.repository.deleteFeeding(f.id);app.feedingReminders.restore(app);assertEquals(0L,state().due);assertTrue(app.settings.settings.first().feedingAutomatic)
    }
    @Test fun deletingLatestDoesNotResurrectPreviouslyConsumedRecord()=runBlocking {
        auto();val first=state();app.feedingReminders.receive(app,alarm(first),first.due)
        val newer=app.repository.saveFeeding(Feeding(start=now-1000,total=40000));app.feedingReminders.restore(app);assertTrue(state().due>0)
        app.repository.deleteFeeding(newer.id);app.feedingReminders.restore(app);assertEquals(0L,state().due)
    }
    @Test fun snoozePostponesOnlyOccurrenceAndSurvivesRestore()=runBlocking {
        auto(2);val a=state();app.feedingReminders.receive(app,alarm(a),a.due)
        app.feedingReminders.receive(app,Intent(Reminders.FEED_SNOOZE).putExtra("token",state().visibleToken),a.due)
        val b=state();assertEquals(a.due+300000,b.snoozeAt);assertEquals(0L,b.due)
        FeedingReminders(app).restore(app);assertEquals(b,state())
        app.feedingReminders.receive(app,alarm(b,true),b.snoozeAt);assertEquals(0L,state().due);assertEquals(0L,state().snoozeAt)
    }
    @Test fun manualOverrideKeepsAutomaticPreferenceForNextFeeding()=runBlocking {
        auto();app.feedingReminders.manual(app,now+600000);val m=state();assertFalse(m.automatic);assertTrue(app.settings.settings.first().feedingAutomatic)
        app.feedingReminders.receive(app,alarm(m),m.due);app.feedingReminders.restore(app);assertEquals(0L,state().due)
        val f=app.repository.saveFeeding(Feeding(start=now-1000,total=50000));app.feedingReminders.restore(app)
        assertTrue(state().automatic);assertEquals(f.start+180*60000L,state().due)
    }
    @Test fun latestFeedingReplacesManualWhileAutomaticOn()=runBlocking {
        auto();app.feedingReminders.manual(app,now+600000);val m=state()
        val f=app.repository.saveFeeding(Feeding(start=now-1000,total=50000));app.feedingReminders.restore(app)
        assertEquals(f.start+180*60000L,state().due);assertNotEquals(m.token,state().token)
    }
    @Test fun manualWithoutAutomaticSurvivesRecordAndOptionChanges()=runBlocking {
        seed();app.feedingReminders.manual(app,now+600000);val a=state()
        app.repository.saveFeeding(Feeding(start=now-1000,total=40000));app.feedingReminders.options(app,60,PumpReference.END,false)
        assertEquals(a.due,state().due);assertEquals(a.token,state().token)
    }
    @Test fun cancellationDoesNotDisableAutomaticOrRestoreCurrentEvent()=runBlocking {
        auto();app.feedingReminders.manual(app,0);app.feedingReminders.restore(app);assertEquals(0L,state().due)
        assertTrue(app.settings.settings.first().feedingAutomatic)
        app.repository.saveFeeding(Feeding(start=now-1000,total=30000));app.feedingReminders.restore(app);assertTrue(state().due>now)
    }
    @Test fun alreadyArmedOverdueAutomaticDeliversOnceAndDoesNotAdvanceCadence()=runBlocking {
        auto(60);val a=state().copy(due=now-121*60000);app.settings.saveFeedingAlarm(a)
        app.feedingReminders.receive(app,alarm(a),now);assertEquals(0L,state().due);assertEquals(a.token,state().visibleToken)
        app.feedingReminders.restore(app);assertEquals(0L,state().due)
    }
    @Test fun newlyEnabledAutomaticSkipsExpiredHistoricalEvent()=runBlocking {
        app.repository.saveFeeding(Feeding(start=now-300*60000,total=100000));app.feedingReminders.options(app,180,PumpReference.START,true)
        assertEquals(0L,state().due);assertFalse(state().enabled)
    }
    @Test fun overdueManualDeliversOnce()=runBlocking {
        app.feedingReminders.manual(app,now-180*60000);val a=state();app.feedingReminders.receive(app,alarm(a),now)
        assertEquals(0L,state().due);assertEquals(a.token,state().visibleToken)
    }
    @Test fun allSourcesQualifyAndFutureStartsAreExcluded() {
        val rows=FeedingSource.entries.mapIndexed{i,source->Feeding(id="f$i",start=100+i.toLong(),total=100000,source=source)}
        rows.forEach{assertEquals(it,latestFeeding(listOf(it),500))}
        val nursing=Feeding(start=200,total=0,breastfeeding=true)
        assertEquals(nursing,latestFeeding(rows+nursing+nursing.copy(id="future",start=1000),500))
    }
    @Test fun legacyRecurringGenerationIsRetiredWithoutEnablingPreferences()=runBlocking {
        val f=seed();app.settings.feedingOptions(180,PumpReference.END,true)
        app.settings.saveFeedingAlarm(FeedingAlarmState(version=0,enabled=true,automatic=true,due=f.start+360*60000L,token="old",basis="old-basis"))
        app.feedingReminders.restore(app);assertEquals(2,state().version);assertEquals(0L,state().due);assertTrue(app.settings.settings.first().feedingAutomatic)
        app.feedingReminders.restore(app);assertEquals(0L,state().due)
    }
    @Test fun legacyFirstOccurrenceReanchorsToStartAndManualTimeIsPreserved()=runBlocking {
        val f=seed();val withEnd=app.repository.saveFeeding(f.copy(end=f.start+20000));app.settings.feedingOptions(180,PumpReference.END,true)
        app.settings.saveFeedingAlarm(FeedingAlarmState(version=0,enabled=true,automatic=true,due=withEnd.end!!+180*60000L,token="old"))
        app.feedingReminders.restore(app);assertEquals(f.start+180*60000L,state().due)
        app.settings.saveFeedingAlarm(FeedingAlarmState(version=0,enabled=true,due=now+600000,token="manual"));val due=state().due
        app.feedingReminders.restore(app);assertEquals(due,state().due);assertEquals("manual",state().token)
    }
    @Test fun legacyDisabledRemindersStayDisabled()=runBlocking {
        seed();app.settings.saveFeedingAlarm(FeedingAlarmState(version=0));app.feedingReminders.restore(app)
        assertFalse(app.settings.settings.first().feedingAutomatic);assertEquals(0L,state().due)
    }
}
