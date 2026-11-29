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

class DailyHistoryWorkflowTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private fun app()=compose.activity.application as SyntheticTestApplication
    @Before fun seed():Unit=runBlocking {
        app().db.clearAllTables();app().settings.string("unit","mL")
        val now=System.currentTimeMillis();val start=dayStart(dayOf(now))+3600000
        app().repository.saveSession(Session(start=start,end=start+3600000,activeSeconds=2400,volume=90000))
        app().repository.saveSession(Session(start=start+7200000,end=start+7260000,activeSeconds=60,volume=0))
        app().repository.saveFeeding(Feeding(start=start,end=start+1800000,total=100000,source=FeedingSource.MIXED,breastMilk=60000,formula=40000,breastfeeding=true))
        app().repository.saveFeeding(Feeding(start=start+3600000,total=0,breastfeeding=true))
        app().repository.saveFeeding(Feeding(start=start-86400000,total=0,breastfeeding=true))
        Unit
    }
    private fun capture(name:String) {
        compose.waitForIdle();Thread.sleep(250)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/Download/pumping155-$name.png").use{android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()}
    }
    @Test fun integratedHeadersUseDayGroupsUnitsAndSavedTotalsInBothThemes() {
        val day=dayOf(System.currentTimeMillis())
        for(dark in listOf(true,false)) {
            runBlocking{app().settings.bool("dark",dark)};compose.waitForIdle()
            compose.onNodeWithText("Pump",substring=false).performClick()
            compose.onNodeWithTag("daily-header-pump-$day-count").assertTextEquals("2 pumps")
            compose.onNodeWithTag("daily-header-pump-$day-duration").assertTextEquals("41 min")
            compose.onNodeWithTag("daily-header-pump-$day-volume").assertTextEquals("90 mL")
            capture("${if(dark)"dark" else "light"}-pump")
            compose.onNodeWithTag("tab-feeding").performClick()
            compose.onNodeWithTag("daily-header-feeding-$day-count").assertTextEquals("2 feeds")
            compose.onNodeWithTag("daily-header-feeding-$day-duration").assertTextEquals("30+ min")
            compose.onNodeWithTag("daily-header-feeding-$day-volume").assertTextEquals("100+ mL")
            capture("${if(dark)"dark" else "light"}-feeding")
        }
        compose.onNodeWithTag("feeding-history").performScrollToNode(hasTestTag("daily-header-feeding-${day.minusDays(1)}"))
        compose.onNodeWithTag("daily-header-feeding-${day.minusDays(1)}-duration").assertTextEquals("— min")
        compose.onNodeWithTag("daily-header-feeding-${day.minusDays(1)}-volume").assertTextEquals("— mL")
        runBlocking{app().settings.string("displayUnit","oz")}
        compose.waitUntil(10000){runBlocking{app().settings.settings.first().displayUnit=="oz"}}
        compose.onNodeWithTag("daily-header-feeding-${day.minusDays(1)}-volume").assertTextEquals("— oz")
        runBlocking{assertEquals(2,app().repository.dao.allSessions().size);assertEquals(3,app().repository.feeding.allFeedings().size)}
    }
}
