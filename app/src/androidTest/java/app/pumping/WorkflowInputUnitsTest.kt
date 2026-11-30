package app.pumping

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pumping.data.*
import app.pumping.domain.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Exercises real navigation and persistent settings, using only the isolated synthetic test app. */
@RunWith(AndroidJUnit4::class)
class WorkflowInputUnitsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun app() = compose.activity.application as SyntheticTestApplication
    @Before fun reset() = runBlocking {
        app().db.clearAllTables()
        app().settings.string("unit", "oz")
        for (kind in EditorKind.entries) app().settings.saveEditorLayout(kind, EditorArrangement.default(kind))
    }
    private fun units(pump:String, feed:String, stash:String, display:String="oz") = runBlocking {
        val s = app().settings.settings.first()
        assertEquals(pump,s.pumpingInputUnit); assertEquals(feed,s.feedingInputUnit)
        assertEquals(stash,s.stashInputUnit); assertEquals(display,s.displayUnit)
    }
    private fun current(unit:String) {
        compose.onNodeWithContentDescription("Input units").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,unit))
    }
    private fun toggle(unit:String) {
        compose.onNodeWithContentDescription("Input units").performClick()
        compose.waitUntil(10000) { compose.onAllNodes(hasContentDescription("Input units") and
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,unit)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }
    private fun cancel(dirty:Boolean=false) {
        compose.onNodeWithTag("editor-cancel").performClick()
        if(dirty) compose.onNodeWithText("Confirm",substring=false).performClick()
    }
    private fun feed() { compose.onNodeWithTag("tab-feeding").performClick(); compose.onNodeWithTag("log-feeding").performClick() }
    private fun bag() { compose.onNodeWithText("Stash",substring=false).performClick();compose.onNodeWithText("+",substring=false).performClick() }
    private fun save() {
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitUntil(10000) { compose.onAllNodesWithTag("editor-header").fetchSemanticsNodes().isEmpty() }
    }
    @Test fun threeEditorsKeepIndependentUnitsAcrossNavigationAndActivityRecreation() {
        compose.onNodeWithText("Quick Log",substring=false).performClick();toggle("mL");cancel()
        feed();current("oz");cancel()
        bag();current("oz");toggle("mL");cancel()
        units("mL","oz","mL")
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Pump",substring=false).performClick();compose.onNodeWithText("Quick Log",substring=false).performClick();current("mL");cancel()
        feed();current("oz");cancel();bag();current("mL");cancel()
        units("mL","oz","mL")
    }
    @Test fun profileChoicesSynchronizeOnlyTheirOwnWorkflowAndKeepDisplayIndependent() {
        compose.onNodeWithText("Profile",substring=false).performClick()
        fun choose(tag:String,unit:String) {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tag))
            compose.onNode(hasText(unit,substring=false) and hasAnyAncestor(hasTestTag(tag))).performClick()
            compose.waitForIdle()
        }
        choose("pumpingInputUnit","mL");choose("stashInputUnit","mL");choose("display-units","mL")
        units("mL","oz","mL","mL")
        choose("feedingInputUnit","mL");choose("pumpingInputUnit","oz")
        units("oz","mL","mL","mL")
        compose.onNodeWithText("Pump",substring=false).performClick();compose.onNodeWithText("Quick Log",substring=false).performClick();current("oz");cancel()
        feed();current("mL");toggle("oz");cancel();units("oz","oz","mL","mL")
    }
    @Test fun feedingEditRecreationAndUnitSwitchPreserveCanonicalMixedQuantities() {
        val record=runBlocking {app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-60000,total=100000,source=FeedingSource.MIXED,breastMilk=30000,formula=70000,breastfeeding=true,breastfeedingVolume=12345))}
        compose.onNodeWithTag("tab-feeding").performClick()
        compose.onNodeWithTag("feeding-history").performScrollToNode(hasTestTag("feeding-${record.id}"))
        compose.onNodeWithTag("feeding-${record.id}").performClick();current("oz")
        repeat(3){toggle("mL");toggle("oz")};toggle("mL")
        compose.activityRule.scenario.recreate();current("mL")
        save()
        runBlocking {assertEquals(record,app().repository.feeding.allFeedings().single())}
        units("oz","mL","oz")
    }
    @Test fun pumpStashAllocationAndStandaloneUseMilkNeverChangeFeedingUnits() {
        compose.onNodeWithText("Quick Log",substring=false).performClick()
        compose.onNodeWithTag("Volume (oz)").performTextInput("2")
        toggle("mL");compose.onNodeWithTag("Stash It").performScrollTo().performClick();save()
        val stored=runBlocking{app().repository.dao.allBags().single()}
        units("mL","oz","oz")
        compose.onNodeWithText("Stash",substring=false).performClick()
        compose.onNodeWithText("Show all bag records",substring=false).performScrollTo().performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("bag-record-${stored.id}"))
        compose.onNodeWithTag("bag-record-${stored.id}").performClick()
        compose.onNodeWithText("Use milk",substring=false).performScrollTo().performClick();current("oz")
        toggle("mL");compose.onNodeWithTag("Use quantity (mL)").performScrollTo().performTextReplacement("10")
        save();units("mL","oz","mL")
        runBlocking {
            assertEquals(Volume.parse("2","oz")-10000,app().repository.dao.balances().first().single().remaining)
            assertEquals(Volume.parse("2","oz"),app().repository.dao.allSessions().single().volume)
        }
    }

    @Test fun feedingLinkedWithdrawalsUseParentUnitsAndNeverWriteStashPreference() {
        val bag = runBlocking {
            app().repository.addBag(Allocation(100000,"Fridge",4),System.currentTimeMillis()-60000)
            app().repository.dao.allBags().single()
        }
        feed();compose.onNodeWithTag("Total consumed (oz)").performTextInput("1")
        compose.onNodeWithText("Add bag withdrawal",substring=false).performScrollTo().performClick()
        val bagTag = "feeding-bag-${bag.id}"
        compose.waitUntil(10000) { compose.onAllNodesWithTag(bagTag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(bagTag).performClick()
        compose.onNodeWithTag("Withdraw bag #${bag.number} (oz)").performScrollTo().performTextReplacement("2")
        toggle("mL")
        compose.onNodeWithTag("Withdraw bag #${bag.number} (mL)").performScrollTo().assertTextContains(Volume.format(Volume.parse("2","oz"),"mL",5))
        save();units("oz","mL","oz")
        runBlocking {
            assertEquals(Volume.parse("1","oz"),app().repository.feeding.allFeedings().single().total)
            assertEquals(100000-Volume.parse("2","oz"),app().repository.dao.remaining(bag.id))
        }
    }
    @Test fun correspondingPreferenceUpdateConvertsOpenPumpDraftWithoutChangingQuantity() {
        compose.onNodeWithText("Quick Log",substring=false).performClick()
        compose.onNodeWithTag("Volume (oz)").performTextInput("1")
        runBlocking {app().settings.string("pumpingInputUnit","mL")}
        compose.waitUntil(10000){compose.onAllNodesWithTag("Volume (mL)").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("Volume (mL)").assertTextContains(Volume.format(Volume.parse("1","oz"),"mL",5))
        runBlocking {app().settings.string("feedingInputUnit","mL");app().settings.string("displayUnit","mL")}
        current("mL");save();units("mL","mL","oz","mL")
        runBlocking {assertEquals(Volume.parse("1","oz"),app().repository.dao.allSessions().single().volume)}
    }
}
