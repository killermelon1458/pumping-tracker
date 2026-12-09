package app.pumping

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.data.*
import app.pumping.domain.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*

class FeedingStabilizationWorkflowTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private fun app()=compose.activity.application as SyntheticTestApplication
    @Before fun reset()=runBlocking {
        if(android.os.Build.VERSION.SDK_INT>=33) InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("pm grant ${app().packageName} android.permission.POST_NOTIFICATIONS").use{android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()}
        app().db.clearAllTables();app().settings.bool("24h",false);app().settings.bool("dark",true);app().settings.string("unit","mL")
        app().settings.feedingOptions(180,PumpReference.START,false);app().feedingReminders.manual(app(),0)
    }
    private fun tab(name:String)=compose.onNodeWithText(name,substring=false).performClick()
    private fun snapshot(name:String) {
        compose.waitForIdle();Thread.sleep(300)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/Download/pumping153-$name.png").use{android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()}
    }
    @Test fun comparableLightDarkEmptyAndPopulatedScreens() {
        for(populated in listOf(false,true)) {
            if(populated)runBlocking {
                val now=System.currentTimeMillis()
                app().repository.saveSession(Session(start=now-3600000,end=now-2400000,activeSeconds=1200,volume=90000,notes="Synthetic morning record"))
                app().repository.saveSession(Session(start=now-14400000,end=now-13200000,activeSeconds=1200,volume=60000))
                app().repository.saveFeeding(Feeding(start=now-3600000,total=90000,source=FeedingSource.MIXED,breastMilk=60000,formula=30000,notes="Synthetic morning record"))
                app().repository.saveFeeding(Feeding(start=now-14400000,total=0,breastfeeding=true))
            }
            for(dark in listOf(true,false)) {
                runBlocking{app().settings.bool("dark",dark)}
                compose.waitUntil(10000){runBlocking{app().settings.settings.first().dark==dark}}
                tab("Pump");compose.onNodeWithText("Last pump", substring = false).assertExists();snapshot("${if(dark)"dark" else "light"}-${if(populated)"populated" else "empty"}-pump")
                tab("Feeding");compose.onNodeWithText("Last feed", substring = false).assertExists()
                val a=compose.onNodeWithTag("set-feeding-reminder").fetchSemanticsNode().boundsInRoot
                val b=compose.onNodeWithTag("log-feeding").fetchSemanticsNode().boundsInRoot
                assertEquals(a.top,b.top,1f);assertEquals(a.width,b.width,1f);assertEquals(a.height,b.height,1f)
                compose.onNodeWithText("My Formulas",substring=false).assertDoesNotExist();compose.onNodeWithTag("feeding-daily-volume").assertDoesNotExist()
                snapshot("${if(dark)"dark" else "light"}-${if(populated)"populated" else "empty"}-feeding")
            }
        }
    }
    @Test fun standaloneManualCreateEditCancelAndRestartNeverCreatesARecord() {
        tab("Feeding");compose.onNodeWithTag("set-feeding-reminder").performClick()
        compose.onNodeWithText("Set feeding reminder",substring=false).assertExists()
        compose.onNodeWithTag("Automatic feeding reminders").assertDoesNotExist()
        compose.onNodeWithText("Save",substring=false).performClick()
        compose.waitUntil(10000){runBlocking{app().settings.feedingAlarm.first().due>0}}
        compose.waitUntil(10000){compose.onAllNodesWithText("Save",substring=false).fetchSemanticsNodes().isEmpty()}
        val before=runBlocking{app().settings.feedingAlarm.first()}
        compose.activityRule.scenario.recreate();compose.onNodeWithTag("set-feeding-reminder").performClick()
        compose.onNodeWithText("Scheduled:",substring=true).assertExists()
        val displayed=java.time.Instant.ofEpochMilli(before.due).atZone(java.time.ZoneId.systemDefault())
        val changedMinute=(displayed.minute+1)%60
        runBlocking{app().settings.saveTimePickerStyle(TimePickerStyle.SCROLL_WHEELS)}
        chooseSessionTime(compose,"Reminder",displayed.hour,changedMinute)
        val draft=compose.onNodeWithTag("timestamp-reminder").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription]
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("timestamp-reminder").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription,draft))
        compose.onNodeWithText("Save",substring=false).performClick()
        compose.waitUntil(10000){runBlocking{app().settings.feedingAlarm.first().token!=before.token}}
        assertNotEquals(before.due,runBlocking{app().settings.feedingAlarm.first().due})
        compose.waitUntil(10000){compose.onAllNodesWithText("Save",substring=false).fetchSemanticsNodes().isEmpty()}
        compose.onNodeWithTag("set-feeding-reminder").performClick()
        compose.onNodeWithText("Cancel scheduled feeding reminder",substring=false).performScrollTo().performClick()
        compose.waitUntil(10000){runBlocking{app().settings.feedingAlarm.first().due==0L}}
        runBlocking{assertTrue(app().repository.feeding.allFeedings().isEmpty());assertFalse(app().settings.settings.first().feedingAutomatic)}
    }
    @Test fun statsRetainUnknownNursingAndMeasuredQuantities() {
        runBlocking{app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-1000,total=50000,source=FeedingSource.FORMULA,breastfeeding=true))}
        tab("Stats");compose.onNode(hasText("Feeding",substring=false) and hasAnyAncestor(hasTestTag("stats-list"))).performScrollTo().performClick()
        compose.onNodeWithTag("stats-list").performScrollToNode(hasTestTag("stats-feeding-summary"))
        compose.onNodeWithTag("feeding-daily-volume").assertTextContains("50 mL",substring=true)
        compose.onNodeWithText("Breastfeeding amount unknown: 1 feeding").assertExists()
    }
}
