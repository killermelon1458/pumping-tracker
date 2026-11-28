package app.pumping

import android.Manifest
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

/** Characterizes current behavior for owner review; deliberately does not propose scheduler changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=ReminderTestApplication::class)
class FeedingReminderBehaviorAuditTest {
    private lateinit var app:ReminderTestApplication
    private val now get()=System.currentTimeMillis()
    @Before fun setup(){app=ApplicationProvider.getApplicationContext();shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)}
    @After fun cleanup()=runBlocking{app.job.cancelAndJoin();app.db.close();app.preferenceFile.delete();Unit}
    private suspend fun seed()=app.repository.saveFeeding(Feeding(start=now-60000,total=100000))
    private suspend fun state()=app.settings.feedingAlarm.first()
    private fun alarm(s:FeedingAlarmState)=Intent("feeding").putExtra("token",s.token).putExtra("due",s.due)

    @Test fun automaticRepeatsWithoutAnotherFeeding()=runBlocking {
        val f=seed();app.feedingReminders.options(app,180,PumpReference.START,true)
        val a=state();app.feedingReminders.receive(app,alarm(a),a.due)
        val b=state();assertEquals(a.due+180*60000L,b.due)
        app.feedingReminders.receive(app,alarm(b),b.due)
        assertEquals(b.due+180*60000L,state().due);assertEquals(listOf(f),app.repository.feeding.allFeedings())
    }
    @Test fun manualOverrideDoesNotResumeAutomaticDespiteEnabledPreference()=runBlocking {
        seed();app.feedingReminders.options(app,180,PumpReference.START,true)
        app.feedingReminders.manual(app,now+60000);val manual=state();assertFalse(manual.automatic)
        app.feedingReminders.receive(app,alarm(manual),manual.due);app.feedingReminders.restore(app)
        assertEquals(0L,state().due);assertTrue(app.settings.settings.first().feedingAutomatic)
    }
    @Test fun cancellationPersistsUntilBasisChangesEvenWithAutomaticPreferenceOn()=runBlocking {
        val f=seed();app.feedingReminders.options(app,180,PumpReference.START,true)
        app.feedingReminders.manual(app,0);app.feedingReminders.restore(app)
        assertEquals(0L,state().due);assertTrue(app.settings.settings.first().feedingAutomatic)
        app.repository.saveFeeding(f.copy(notes="Synthetic audit note"));app.feedingReminders.restore(app)
        assertEquals(0L,state().due)
        app.repository.saveFeeding(app.repository.feeding.feeding(f.id)!!.copy(end=f.start+30000))
        app.feedingReminders.restore(app)
        assertEquals(f.start+180*60000L,state().due)
    }
    @Test fun snoozeLeavesShorterRecurringDeadlineIntact()=runBlocking {
        seed();app.feedingReminders.options(app,2,PumpReference.START,true)
        val a=state();app.feedingReminders.receive(app,alarm(a),a.due)
        val b=state();app.feedingReminders.receive(app,Intent(Reminders.FEED_SNOOZE).putExtra("token",b.visibleToken),a.due)
        val c=state();assertEquals(a.due+300000,c.snoozeAt);assertEquals(a.due+120000,c.due)
        app.feedingReminders.receive(app,alarm(c),c.due)
        assertEquals(c.snoozeAt,state().snoozeAt);assertEquals(c.due+120000,state().due)
    }
    @Test fun manualWithoutAutomaticSurvivesNewFeedAndChangedOptions()=runBlocking {
        seed();app.feedingReminders.manual(app,now+600000);val a=state()
        app.repository.saveFeeding(Feeding(start=now,total=100000))
        app.feedingReminders.options(app,60,PumpReference.END,false)
        assertEquals(a.due,state().due);assertEquals(a.token,state().token)
    }
    @Test fun latestUsesStartNotEndAndIgnoresFutureStarts() {
        val a=Feeding(id="a",start=100,end=900,total=100000)
        val b=Feeding(id="b",start=200,end=300,total=100000)
        val future=Feeding(id="c",start=1000,total=100000)
        assertEquals(b,latestFeeding(listOf(a,b,future),500));assertEquals(300L,feedingReferenceTime(b,PumpReference.END))
        assertEquals(200L,feedingReferenceTime(b.copy(end=null),PumpReference.END))
        assertEquals("Last feeding 0m ago",feedingNotificationText(listOf(b.copy(breastfeeding=true,total=0)),PumpReference.START,500))
    }
    @Test fun automaticMoreThanOneIntervalOverdueSkipsStaleGeneration()=runBlocking {
        seed();app.feedingReminders.options(app,60,PumpReference.START,true)
        val a=state().copy(due=now-121*60000)
        app.settings.saveFeedingAlarm(a);app.feedingReminders.receive(app,alarm(a),now)
        assertTrue(state().due>now);assertNotEquals(a.token,state().token);assertEquals("",state().visibleToken)
    }
    @Test fun automaticLessThanOneIntervalLateDeliversOnceThenUsesCadence()=runBlocking {
        seed();app.feedingReminders.options(app,60,PumpReference.START,true)
        val a=state().copy(due=now-30*60000)
        app.settings.saveFeedingAlarm(a);app.feedingReminders.receive(app,alarm(a),now)
        assertEquals(a.due+60*60000L,state().due);assertEquals(a.token,state().visibleToken)
    }
    @Test fun overdueManualIsDeliveredOnceRatherThanSkipped()=runBlocking {
        app.feedingReminders.manual(app,now-180*60000);val a=state()
        app.feedingReminders.receive(app,alarm(a),now)
        assertEquals(0L,state().due);assertEquals(a.token,state().visibleToken)
    }
}
