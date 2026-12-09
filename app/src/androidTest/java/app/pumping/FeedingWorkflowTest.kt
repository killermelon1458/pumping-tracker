package app.pumping

import android.app.NotificationManager
import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.compose.runtime.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import app.pumping.ui.dateTime
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.espresso.Espresso
import androidx.test.espresso.ViewAction
import androidx.test.espresso.UiController
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.espresso.action.ViewActions
import android.view.View
import android.widget.DatePicker
import org.hamcrest.Matcher
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.data.*
import app.pumping.domain.*
import app.pumping.reminders.Reminders
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedingWorkflowTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private fun app()=compose.activity.application as SyntheticTestApplication
    @Before fun reset()=runBlocking {
        app().db.clearAllTables();app().settings.string("unit","mL");app().settings.bool("24h",false)
        app().settings.bool("feedingRecordEnd",false);app().settings.feedingOptions(180,PumpReference.START,false);app().feedingReminders.manual(app(),0)
        app().settings.saveTimePickerStyle(TimePickerStyle.SCROLL_WHEELS)
        for(kind in EditorKind.entries)app().settings.saveEditorLayout(kind,EditorArrangement.default(kind))
        if(Build.VERSION.SDK_INT>=33) InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("pm grant ${app().packageName} android.permission.POST_NOTIFICATIONS").use{android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()}
    }
    private fun tab(){compose.onNodeWithTag("tab-feeding").performClick()}
    private fun open(){tab();compose.onNodeWithTag("log-feeding").performClick();compose.waitUntil(10000){compose.onAllNodesWithTag("Total consumed (mL)").fetchSemanticsNodes().isNotEmpty()}}
    private fun feedingStats(){compose.onNodeWithText("Stats",substring=false).performClick();compose.onNode(hasText("Feeding",substring=false) and hasAnyAncestor(hasTestTag("stats-list"))).performScrollTo().performClick();compose.onNodeWithTag("stats-list").performScrollToNode(hasTestTag("stats-feeding-summary"))}
    private fun field(label:String,value:String){compose.onNodeWithTag(label).performScrollTo().performTextReplacement(value)}
    private fun save(){compose.waitForIdle();compose.onNodeWithText("Save",substring=false).performClick();compose.waitForIdle();if(compose.onAllNodesWithText("Save anyway",substring=false).fetchSemanticsNodes().isNotEmpty())compose.onNodeWithText("Save anyway",substring=false).performClick();compose.waitUntil(15000){compose.onAllNodesWithText("Save",substring=false).fetchSemanticsNodes().isEmpty()}}
    private fun chooseSource(label:String){if(label=="Breast milk + Formula"){chooseSource("Breast milk");chooseSource("Formula");return};compose.onNode(hasText(label,substring=false) and hasAnyAncestor(hasTestTag("section-feeding-source"))).performScrollTo().performClick()}
    private fun stored()=runBlocking{app().repository.feeding.allFeedings()}
    private fun edit(f:Feeding){tab();compose.onNodeWithTag("feeding-history").performScrollToNode(hasTestTag("feeding-${f.id}"));compose.onNodeWithTag("feeding-${f.id}").performClick();compose.waitUntil(10000){compose.onAllNodesWithTag("section-feeding-details").fetchSemanticsNodes().isNotEmpty()}}
    private fun cleanCancel(){compose.waitForIdle();compose.onNodeWithTag("editor-cancel").performClick();compose.onNodeWithText("Discard feeding changes?").assertDoesNotExist()}
    @Test fun fiveTabsAndEmptyStandaloneFeedingAreUsable(){
        for(label in listOf("Pump","Feeding","Stash","Stats","Profile"))compose.onNodeWithText(label,substring=false).assertExists()
        tab();compose.onNodeWithText("Record your first feed").assertExists();feedingStats();compose.onNodeWithTag("feeding-daily-volume").assertTextContains("0 mL",substring=true);compose.onNodeWithTag("feeding-daily-count").assertTextContains("0 feedings")
        tab();compose.onNodeWithTag("log-feeding").performClick();compose.onNodeWithTag("Total consumed (mL)").assertExists();cleanCancel()
    }
    @Test fun unknownAndKnownSingleSourcesSaveWithoutPumpBagOrProfile(){
        for(source in listOf(FeedingSource.UNKNOWN,FeedingSource.BREAST_MILK,FeedingSource.FORMULA)) {
            open();if(source!=FeedingSource.UNKNOWN)chooseSource(source.label)
            field("Total consumed (mL)","100");save()
        }
        val rows=stored();assertEquals(3,rows.size);assertEquals(300000L,rows.sumOf{it.total})
        assertEquals(FeedingSource.entries.take(3).toSet(),rows.map{it.source}.toSet())
        runBlocking{assertTrue(app().repository.dao.allSessions().isEmpty());assertTrue(app().repository.dao.allBags().isEmpty())}
        feedingStats();compose.onNodeWithTag("feeding-daily-volume").assertTextContains("300 mL",substring=true)
    }
    @Test fun mixedNeedsPositiveComponentsAndConservedTotal(){
        open();field("Total consumed (mL)","100");chooseSource("Breast milk + Formula")
        field("Breast milk consumed (mL)","130");Espresso.closeSoftKeyboard();compose.onNodeWithTag("editor-save").performClick()
        compose.onNodeWithTag("feeding-validation").assertExists();assertTrue(stored().isEmpty())
        field("Breast milk consumed (mL)","30");field("Formula consumed (mL)","70");save();val f=stored().single();assertEquals(30000L,f.breastMilk);assertEquals(70000L,f.formula);assertEquals(100000L,f.total)
    }
    @Test fun actualAndIncompleteEditsWarnAndReversionClearsDirty(){
        open();field("Total consumed (mL)",".");Espresso.closeSoftKeyboard();compose.onNodeWithTag("editor-cancel").performClick()
        compose.onNodeWithText("Discard feeding changes?").assertExists();compose.onNodeWithTag("confirm-cancel").performClick()
        field("Total consumed (mL)","");cleanCancel()
        open();Espresso.pressBack();compose.onNodeWithText("Discard feeding changes?").assertDoesNotExist()
    }
    @Test fun existingRecordEditingAndDeletionHavePersistentHistory(){
        val f=runBlocking{app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-60000,total=100000,notes="Synthetic original"))}
        edit(f);cleanCancel();assertEquals(f,stored().single())
        edit(f);field("Total consumed (mL)","80");save();assertEquals(80000L,stored().single().total)
        edit(stored().single());compose.onNodeWithText("Delete feeding",substring=false).performScrollTo().performClick();compose.onNodeWithTag("confirm-cancel").performClick();assertEquals(1,stored().size)
        compose.onNodeWithText("Delete feeding",substring=false).performClick();compose.onNodeWithText("Confirm",substring=false).performClick()
        compose.waitUntil(10000){stored().isEmpty()};runBlocking{assertTrue(app().repository.dao.isDeleted("feeding",f.id))}
    }
    @Test fun formulaHistorySurvivesManagementRenameArchiveAndEditing(){
        compose.onNodeWithText("Profile",substring=false).performClick();compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("My Formulas",substring=false));compose.onNodeWithText("My Formulas",substring=false).performClick();compose.onNodeWithText("Add formula").performClick()
        field("Formula name","Synthetic first formula");compose.onNodeWithText("Save",substring=false).performClick()
        compose.waitUntil(10000){runBlocking{app().repository.feeding.allFormulas().size==1} && compose.onAllNodesWithText("Add formula",substring=false).fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("Back",substring=false).performClick();open()
        chooseSource("Formula")
        val p=runBlocking{app().repository.feeding.allFormulas().single()}
        compose.onNodeWithTag("formula-selector").performScrollTo().performClick();compose.onNodeWithTag("formula-option-${p.id}").performClick();field("Total consumed (mL)","90");save()
        runBlocking{app().repository.saveFormula(p.copy(name="Synthetic renamed"));app().repository.archiveFormula(p.id,true)}
        edit(stored().single());compose.onNodeWithText("Recorded formula: Synthetic first formula").assertExists();compose.onNodeWithTag("formula-selector").assertTextContains("archived",substring=true);cleanCancel()
        assertEquals("Synthetic first formula",stored().single().formulaName)
    }
    @Test fun newFormulaFeedingDefaultsToLastActiveSelection(){
        val p=FormulaProfile(name="Synthetic repeated formula")
        runBlocking{app().repository.saveFormula(p);app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-60000,total=50000,source=FeedingSource.FORMULA,formulaProfileId=p.id))}
        open();chooseSource("Formula");compose.onNodeWithTag("formula-selector").performScrollTo().assertTextContains(p.name)
        field("Total consumed (mL)","60");save();assertEquals(2,stored().count{it.formulaProfileId==p.id})
    }
    @Test fun layoutPreferencesAreIndependentAndDoNotDirtyFeeding(){
        runBlocking{app().settings.saveEditorLayout(EditorKind.PUMP,EditorArrangement.default(EditorKind.PUMP).visible(EditorKind.PUMP,"notes",false))}
        open();compose.onNodeWithTag("section-feeding-notes").assertExists();compose.onNodeWithTag("edit-layout").performScrollTo().performClick()
        compose.onNodeWithTag("layout-show-details").assertIsOn().assertIsNotEnabled();compose.onNodeWithTag("layout-show-source").assertIsNotEnabled()
        compose.onNodeWithTag("layout-show-notes").performScrollTo().performClick();compose.onNodeWithTag("layout-up-reminder").performScrollTo().performClick();compose.onNodeWithTag("layout-done").performClick()
        compose.waitUntil(10000){compose.onAllNodesWithTag("edit-layout").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("section-feeding-notes").assertDoesNotExist();compose.activityRule.scenario.recreate();compose.onNodeWithTag("section-feeding-notes").assertDoesNotExist();cleanCancel()
        runBlocking{assertTrue("notes" in app().settings.editorLayout(EditorKind.PUMP).first().hidden);assertEquals(EditorArrangement.default(EditorKind.BAG),app().settings.editorLayout(EditorKind.BAG).first())}
    }
    @Test fun bothPickerStylesAndCancelPreserveExistingData(){
        val f=runBlocking{app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-86400000,total=100000))}
        edit(f);compose.onNodeWithTag("start-time").performClick();compose.onNodeWithTag("time-wheels").assertExists();compose.onNodeWithTag("time-cancel").performClick()
        compose.onNodeWithTag("time-picker-style").performScrollTo().performClick();compose.onNodeWithTag("picker-style-CLOCK_FACE").performClick()
        compose.onNodeWithTag("start-time").performScrollTo().performClick();clockTime(clock24=false);closeClock(false);cleanCancel();assertEquals(f,stored().single())
    }
    @Test fun inputUnitsToggleKeepsIntakeAndDisplayPreferenceIndependent(){
        open();field("Total consumed (mL)","100");compose.onNodeWithContentDescription("Input units").performClick()
        compose.onNodeWithTag("Total consumed (oz)").assertExists();save();assertEquals(100000L,stored().single().total)
        runBlocking{assertEquals("oz",app().settings.settings.first().feedingInputUnit);assertEquals("mL",app().settings.settings.first().displayUnit)}
    }
    @Test fun feedingReminderActionsCannotReplacePumpingReminder()=runBlocking {
        val now=System.currentTimeMillis();app().reminders.setPumpReminder(app(),now+600000);val pump=app().settings.pumpAlarm.first()
        app().feedingReminders.manual(app(),now+1000);val f=app().settings.feedingAlarm.first()
        app().reminders.receive(app(),Intent("feeding").putExtra("token",f.token).putExtra("due",f.due),f.due)
        val manager=app().getSystemService(NotificationManager::class.java)
        compose.waitUntil(10000){manager.activeNotifications.any{it.id=="feeding".hashCode()}}
        val notification=manager.activeNotifications.single{it.id=="feeding".hashCode()}.notification
        notification.actions[0].actionIntent.send()
        compose.waitUntil(10000){runBlocking{app().settings.feedingAlarm.first().snoozeAt>0} && manager.activeNotifications.none{it.id=="feeding".hashCode()}}
        assertEquals(pump,app().settings.pumpAlarm.first());assertTrue(manager.activeNotifications.none{it.id=="feeding".hashCode()})
        val snoozed=app().settings.feedingAlarm.first();app().reminders.receive(app(),Intent("feeding-snooze").putExtra("token",snoozed.snoozeToken).putExtra("due",snoozed.snoozeAt),snoozed.snoozeAt)
        compose.waitUntil(10000){manager.activeNotifications.any{it.id=="feeding".hashCode()}}
        manager.activeNotifications.single{it.id=="feeding".hashCode()}.notification.actions[1].actionIntent.send()
        compose.waitUntil(10000){runBlocking{app().settings.feedingAlarm.first().visibleToken.isEmpty()} && manager.activeNotifications.none{it.id=="feeding".hashCode()}};assertEquals(pump,app().settings.pumpAlarm.first())
    }
    private fun seedBags()=runBlocking {
        repeat(2){app().repository.addBag(Allocation(100000,"Fridge",4),System.currentTimeMillis()-3600000)}
        app().repository.dao.allBags().sortedBy{it.number}
    }
    private fun addWithdrawal(bag:Bag,amount:String) {
        Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Add bag withdrawal",substring=false).performScrollTo().performClick()
        compose.waitUntil(10000){compose.onAllNodesWithTag("feeding-bag-${bag.id}").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("feeding-bag-${bag.id}").performClick()
        field("Withdraw bag #${bag.number} (mL)",amount)
    }
    @Test fun multiBagStockRemovalAndIntakeRemainIndependentAcrossEditAndRestart() {
        val bags=seedBags();open();field("Total consumed (mL)","45");chooseSource("Breast milk")
        addWithdrawal(bags[0],"30");addWithdrawal(bags[1],"25");save()
        val f=stored().single();assertEquals(45000L,f.total)
        runBlocking{assertEquals(70000L,app().repository.dao.remaining(bags[0].id));assertEquals(75000L,app().repository.dao.remaining(bags[1].id));assertEquals(2,app().repository.feeding.allWithdrawals().size)}
        edit(f);field("Total consumed (mL)","40");save();compose.activityRule.scenario.recreate()
        assertEquals(40000L,stored().single().total)
        runBlocking{assertEquals(70000L,app().repository.dao.remaining(bags[0].id));assertEquals(75000L,app().repository.dao.remaining(bags[1].id))}
    }
    @Test fun insufficientWithdrawalRejectsWholeSaveAndKeepsDraft() {
        val bag=seedBags().first();open();field("Total consumed (mL)","50");addWithdrawal(bag,"101")
        Espresso.closeSoftKeyboard();compose.onNodeWithTag("editor-save").performClick()
        compose.waitUntil(10000){compose.onAllNodesWithText("Unable to complete action").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("Withdrawal exceeds available milk in bag #${bag.number}").assertExists();compose.onNodeWithText("OK",substring=false).performClick()
        assertTrue(stored().isEmpty());runBlocking{assertEquals(100000L,app().repository.dao.remaining(bag.id));assertTrue(app().repository.feeding.allWithdrawals().isEmpty())}
        compose.onNodeWithTag("Withdraw bag #${bag.number} (mL)").assertTextContains("101")
        field("Withdraw bag #${bag.number} (mL)","75");save();assertEquals(50000L,stored().single().total)
    }
    @Test fun feedingDeletionNeverRestoresStockAndExplicitReversalDoes() {
        val bag=seedBags().first();val f=runBlocking{app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-60000,total=20000),listOf(FeedingWithdrawalRequest(bagId=bag.id,amount=30000)))}
        edit(f);compose.onNodeWithText("Reverse withdrawal",substring=false).performScrollTo().performClick();compose.onNodeWithTag("confirm-cancel").performClick()
        runBlocking{assertEquals(70000L,app().repository.dao.remaining(bag.id))}
        compose.onNodeWithText("Reverse withdrawal",substring=false).performClick();compose.onNodeWithText("Confirm",substring=false).performClick()
        compose.waitUntil(10000){runBlocking{app().repository.dao.remaining(bag.id)==100000L}}
        assertEquals(20000L,stored().single().total)
        compose.onNodeWithText("Delete feeding",substring=false).performScrollTo().performClick();compose.onNodeWithText("Confirm",substring=false).performClick()
        compose.waitUntil(10000){stored().isEmpty()};runBlocking{assertEquals(100000L,app().repository.dao.remaining(bag.id));assertEquals(1,app().repository.feeding.allWithdrawals().size)}
    }
    @Test fun withdrawalDraftSurvivesActivityRecreationWithoutPrematureDeduction() {
        val bag=seedBags().first();open();field("Total consumed (mL)","25");addWithdrawal(bag,"30");Espresso.closeSoftKeyboard()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("Withdraw bag #${bag.number} (mL)").performScrollTo().assertTextContains("30")
        runBlocking{assertEquals(100000L,app().repository.dao.remaining(bag.id));assertTrue(app().repository.feeding.allWithdrawals().isEmpty())}
        save();assertEquals(25000L,stored().single().total);runBlocking{assertEquals(70000L,app().repository.dao.remaining(bag.id))}
    }

    @Test fun formulaRenameAndArchiveThroughUiKeepHistoricalLabel() {
        val p=FormulaProfile(name="Synthetic UI formula")
        runBlocking{app().repository.saveFormula(p);app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-60000,total=30000,source=FeedingSource.FORMULA,formulaProfileId=p.id))}
        compose.onNodeWithText("Profile",substring=false).performClick();compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("My Formulas",substring=false));compose.onNodeWithText("My Formulas",substring=false).performClick();compose.onNodeWithText("Edit",substring=false).performClick()
        field("Formula name","Synthetic UI renamed");compose.onNodeWithText("Save",substring=false).performClick()
        compose.waitUntil(10000){compose.onAllNodesWithTag("formula-profile-${p.id}").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("formula-profile-${p.id}").assertTextContains("Synthetic UI renamed")
        compose.onNodeWithTag("formula-archive-${p.id}").performClick()
        compose.waitUntil(10000){runBlocking{app().repository.feeding.formula(p.id)!!.archived} && compose.onAllNodesWithText("Archived formulas").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("Archived formulas").assertExists();assertEquals("Synthetic UI formula",stored().single().formulaName)
    }
    @Test fun feedingReminderUiPersistsStartIntervalAndIsolatesPump() {
        val f=runBlocking{app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-600000,end=System.currentTimeMillis()-300000,total=30000))}
        val pump=runBlocking{app().settings.pumpAlarm.first()}
        fun openReminderSettings() {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Feeding reminders", substring = false))
            compose.onNodeWithText("Feeding reminders", substring = false).performClick()
        }
        compose.onNodeWithText("Profile",substring=false).performClick()
        openReminderSettings()
        field("Minutes after feeding starts","195")
        compose.onNodeWithTag("Automatic feeding reminders").performScrollTo().performClick();save()
        runBlocking{val settings=app().settings.settings.first();assertEquals(195,settings.feedingMinutes);assertTrue(settings.feedingAutomatic);assertEquals(f.start+195*60000,app().settings.feedingAlarm.first().due);assertEquals(pump,app().settings.pumpAlarm.first())}
        compose.activityRule.scenario.recreate()
        openReminderSettings()
        compose.onNodeWithTag("Minutes after feeding starts").assertTextContains("195");compose.onNodeWithTag("Automatic feeding reminders").assertIsOn();compose.onNodeWithText("Cancel",substring=false).performClick();compose.onNodeWithText("Discard feeding reminder changes?").assertDoesNotExist()
    }

    @Test fun breastfeedingOnlySavesUnknownAmountWithoutEndFormulaOrStock() {
        open();chooseSource("Breastfeeding")
        compose.onNodeWithTag("Total consumed (mL)").assertDoesNotExist();compose.onNodeWithTag("end-time").assertDoesNotExist()
        compose.onNodeWithTag("Duration (minutes)").assertDoesNotExist();compose.onNodeWithTag("section-feeding-formula").assertDoesNotExist();compose.onNodeWithTag("section-feeding-stash").assertDoesNotExist()
        save();val f=stored().single();assertTrue(f.breastfeeding);assertNull(f.breastfeedingVolume);assertNull(f.end);assertEquals(0L,f.total)
        runBlocking{assertTrue(app().repository.dao.allMovements().isEmpty());assertTrue(app().repository.dao.allSessions().isEmpty())}
        feedingStats();compose.onNodeWithText("Breastfeeding amount unknown: 1 feeding").assertExists()
    }
    @Test fun allEightSourceCombinationsAreSaveableAndUnspecifiedExclusive() {
        for(mask in 0..7) {
            open();if(mask and 1!=0)chooseSource("Breast milk");if(mask and 2!=0)chooseSource("Breastfeeding");if(mask and 4!=0)chooseSource("Formula")
            if(mask and 5==5){field("Breast milk consumed (mL)","10");field("Formula consumed (mL)","20")}
            else if(mask!=2)field(if(mask and 2!=0)"Total bottle consumed (mL)" else "Total consumed (mL)","20")
            save()
        }
        assertEquals(8,stored().size);assertEquals(4,stored().count{it.breastfeeding});assertEquals(2,stored().count{it.source==FeedingSource.MIXED})
        open();chooseSource("Breast milk");chooseSource("Breastfeeding");chooseSource("Not specified")
        compose.onNodeWithTag("feeding-source-Not specified").assertIsSelected();compose.onNodeWithTag("feeding-source-Breast milk").assertIsNotSelected();compose.onNodeWithTag("feeding-source-Breastfeeding").assertIsNotSelected();cleanCancel()
    }
    @Test fun measuredNursingZeroAndPositiveAreDistinctFromUnknown() {
        for(v in listOf("0","12.345")){open();chooseSource("Breastfeeding");field("Measured breastfeeding (mL, optional)",v);save()}
        assertEquals(setOf(0L,12345L),stored().map{it.breastfeedingVolume}.toSet());assertTrue(stored().all{it.total==0L})
        feedingStats();compose.onNodeWithTag("feeding-daily-volume").assertTextContains("12.35 mL",substring=true)
    }
    @Test fun mixedArithmeticUpdatesImmediatelyUsingLastDistinctInputs() {
        open();field("Total consumed (mL)","30");chooseSource("Breast milk + Formula");field("Breast milk consumed (mL)","15")
        compose.onNodeWithTag("Formula consumed (mL)").assertTextContains("15")
        field("Formula consumed (mL)","10");compose.onNodeWithTag("Total consumed (mL)").assertTextContains("25")
        field("Total consumed (mL)","40");compose.onNodeWithTag("Breast milk consumed (mL)").assertTextContains("30");compose.onNodeWithTag("Formula consumed (mL)").assertTextContains("10")
        save();val f=stored().single();assertEquals(40000L,f.total);assertEquals(30000L,f.breastMilk);assertEquals(10000L,f.formula)
    }
    @Test fun formulaTileIsConditionalDiscoverableAndDeselectConfirmationKeepsDraft() {
        open();compose.onNodeWithTag("section-feeding-formula").assertDoesNotExist();compose.onNodeWithTag("edit-layout").performScrollTo().performClick()
        compose.onNodeWithTag("layout-row-formula").performScrollTo().assertExists();compose.onNodeWithTag("layout-cancel").performClick()
        chooseSource("Formula");field("Total consumed (mL)","50");compose.onNodeWithTag("section-feeding-formula").assertExists()
        chooseSource("Formula");compose.onNodeWithText("Remove formula from feeding?").assertExists();compose.onNodeWithTag("confirm-cancel").performClick();compose.onNodeWithTag("feeding-source-Formula").assertIsSelected()
        chooseSource("Formula");compose.onNodeWithText("Confirm",substring=false).performClick();compose.onNodeWithTag("section-feeding-formula").assertDoesNotExist()
        chooseSource("Formula");compose.onNodeWithTag("Total consumed (mL)").assertTextContains("50");save();assertEquals(50000L,stored().single().total)
    }
    @Test fun endTogglePreferenceDoesNotFabricateDurationOrOverrideExistingRecords() {
        open();chooseSource("Breastfeeding");compose.onNodeWithTag("Record end time").performScrollTo().performClick()
        compose.onNodeWithTag("timestamp-end").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Not recorded"))
        assertEquals("",compose.onNodeWithTag("Duration (minutes)").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        save();val f=stored().single();assertNull(f.end)
        open();compose.onNodeWithTag("Record end time").assertIsOn();cleanCancel()
        edit(f);compose.onNodeWithTag("Record end time").assertIsOff();cleanCancel()
        runBlocking{assertTrue(app().settings.settings.first().feedingRecordEnd)}
    }
    @Test fun durationImmediatelyMovesStartForExistingTwoKnownTimes() {
        val f=runBlocking{app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-7200000,end=System.currentTimeMillis()-3600000,total=0,breastfeeding=true))}
        edit(f);field("Duration (minutes)","90")
        compose.onNodeWithTag("timestamp-start").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,dateTime(f.end!!-5400000,Settings())))
        save();assertEquals(f.end!!-5400000,stored().single().start);assertEquals(f.end,stored().single().end)
    }
    @Test fun breastfeedingDraftAndTimingSurviveRecreationAndInvalidTextCannotSave() {
        open();chooseSource("Breastfeeding");field("Measured breastfeeding (mL, optional)",".")
        compose.onNodeWithTag("editor-save").performClick();compose.onNodeWithTag("feeding-validation").assertExists();assertTrue(stored().isEmpty())
        compose.activityRule.scenario.recreate();compose.onNodeWithTag("feeding-source-Breastfeeding").assertIsSelected();compose.onNodeWithTag("Measured breastfeeding (mL, optional)").performScrollTo().assertTextContains(".")
        field("Measured breastfeeding (mL, optional)","");save();assertNull(stored().single().breastfeedingVolume)
    }
    @Test fun timeAndConsumptionLiveInSeparateRequiredTiles() {
        open();compose.onNode(hasTestTag("start-time") and hasAnyAncestor(hasTestTag("section-feeding-details"))).assertExists()
        compose.onNode(hasTestTag("Total consumed (mL)") and hasAnyAncestor(hasTestTag("section-feeding-source"))).assertExists();cleanCancel()
    }
    @Test fun profileGroupsEquipmentAndKeepsPartsIndependent() {
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Equipment and Supplies",substring=false))
        compose.onNode(hasText("My Pumps",substring=false) and hasAnyAncestor(hasTestTag("equipment-supplies"))).performScrollTo().assertExists()
        compose.onNode(hasText("My Formulas",substring=false) and hasAnyAncestor(hasTestTag("equipment-supplies"))).assertExists()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Pump Parts Reminder",substring=false))
        compose.onNode(hasText("Pump Parts Reminder",substring=false) and hasAnyAncestor(hasTestTag("pump-parts"))).performScrollTo().assertExists()
    }
    @Test fun managePumpsCreatesAndRefreshesWithoutLosingPumpDraft() {
        compose.onNodeWithTag("tab-pump").performClick();compose.onNodeWithText("Quick Log",substring=false).performClick()
        field("Volume (mL)","70");field("Notes (optional)","Synthetic pump draft retained")
        compose.onNodeWithText("Manage Pumps",substring=false).performScrollTo().performClick();compose.onNodeWithText("Add pump",substring=false).performClick();field("Nickname","Synthetic inline pump")
        compose.onNode(hasText("Save",substring=false) and hasAnyAncestor(hasTestTag("pump-manager"))).performClick();compose.waitUntil(10000){runBlocking{app().repository.dao.allPumpProfiles().size==1}}
        compose.onNodeWithText("Back",substring=false).performClick();compose.onNodeWithTag("Notes (optional)").performScrollTo().assertTextContains("Synthetic pump draft retained")
        compose.onNodeWithTag("pump-selector").performScrollTo().performClick();val p=runBlocking{app().repository.dao.allPumpProfiles().single()};compose.onNodeWithTag("pump-option-${p.id}").performClick()
        compose.onNodeWithTag("Volume (mL)").performScrollTo().assertTextContains("70")
        compose.onNodeWithText("Save",substring=false).performClick();compose.waitUntil(10000){runBlocking{app().repository.dao.allSessions().size==1}}
        runBlocking{val saved=app().repository.dao.allSessions().single();assertEquals(70000L,saved.volume);assertEquals(p.id,saved.pumpProfileId);assertEquals("Synthetic pump draft retained",saved.notes)}
    }

    @Test fun endFirstThenDurationDerivesStartWithoutPreset() {
        open();chooseSource("Breastfeeding");compose.onNodeWithTag("Record end time").performScrollTo().performClick()
        chooseSessionTime(compose,"End",10,15);field("Duration (minutes)","20");save()
        val f=stored().single();assertEquals(1200000L,f.end!!-f.start);assertEquals(10,java.time.Instant.ofEpochMilli(f.end).atZone(java.time.ZoneId.systemDefault()).hour)
        edit(f);compose.onNodeWithTag("Duration (minutes)").assertTextContains("20.0");cleanCancel()
    }
    @Test fun manageFormulasReturnsToCompleteDraftAndSelectsNewProfile() {
        open();chooseSource("Formula");field("Total consumed (mL)","80");field("Feeding notes","Synthetic formula draft retained")
        compose.onNodeWithText("Manage formulas",substring=false).performScrollTo().performClick();compose.onNodeWithText("Add formula",substring=false).performClick();field("Formula name","Synthetic inline formula")
        compose.onNode(hasText("Save",substring=false) and hasAnyAncestor(hasTestTag("formula-manager"))).performClick()
        compose.waitUntil(10000){compose.onAllNodesWithText("Use",substring=false).fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("Use",substring=false).performClick();compose.onNodeWithTag("Total consumed (mL)").performScrollTo().assertTextContains("80");compose.onNodeWithTag("Feeding notes").performScrollTo().assertTextContains("Synthetic formula draft retained")
        save();assertEquals("Synthetic inline formula",stored().single().formulaName)
    }
    @Test fun incompleteDurationNeverSavesStaleExistingEnd() {
        val now=System.currentTimeMillis()
        val f=runBlocking{app().repository.saveFeeding(Feeding(start=now-7200000,end=now-3600000,total=0,breastfeeding=true))}
        edit(f);field("Duration (minutes)",".");compose.onNodeWithTag("editor-save").performClick();compose.onNodeWithTag("feeding-validation").assertExists();assertEquals(f,stored().single())
        field("Duration (minutes)","60");cleanCancel()
    }

    @Test fun newEndDateAloneDoesNotInventTimeAndMidnightCompletesExplicitly() {
        open();chooseSource("Breastfeeding");compose.onNodeWithTag("Record end time").performScrollTo().performClick()
        val day=java.time.LocalDate.now().minusDays(1)
        compose.onNodeWithTag("end-date").performScrollTo().performClick()
        Espresso.onView(isAssignableFrom(DatePicker::class.java)).perform(object:ViewAction {
            override fun getConstraints():Matcher<View> = isAssignableFrom(DatePicker::class.java)
            override fun getDescription()="Synthetic unknown End date"
            override fun perform(controller:UiController,view:View){(view as DatePicker).updateDate(day.year,day.monthValue-1,day.dayOfMonth);controller.loopMainThreadUntilIdle()}
        });Espresso.onView(withId(android.R.id.button1)).perform(ViewActions.click())
        compose.onNodeWithTag("timestamp-end").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Not recorded"))
        compose.onNodeWithTag("editor-save").performClick();compose.onNodeWithTag("feeding-validation").assertTextContains("Choose an End time",substring=true);assertTrue(stored().isEmpty())
        chooseSessionTime(compose,"End",0,10);field("Duration (minutes)","20");save()
        val f=stored().single();assertEquals(day,dayOf(f.end!!));assertEquals(day.minusDays(1),dayOf(f.start));assertEquals(1200000L,f.end-f.start)
    }

    @Test fun endToggleWithoutTimingIsOnlyAPreferenceAndCancelsCleanly() {
        open();compose.onNodeWithTag("Record end time").performScrollTo().performClick();cleanCancel()
        open();compose.onNodeWithTag("Record end time").assertIsOn();compose.onNodeWithTag("Record end time").performClick();cleanCancel()
        assertTrue(stored().isEmpty())
    }

    @Test fun unchangedOldSingleSourceSavePreservesNullableComponentsAndMetadata() {
        val f=runBlocking{app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-60000,total=30000,source=FeedingSource.BREAST_MILK))}
        edit(f);save();assertEquals(f,stored().single())
    }

    @Test fun switchingSourcesRetainsMeasuredBottleQuantityAndAuthority() {
        open();chooseSource("Formula");field("Total consumed (mL)","50");chooseSource("Not specified");compose.onNodeWithText("Confirm",substring=false).performClick()
        compose.onNodeWithTag("Total consumed (mL)").assertTextContains("50")
        field("Total consumed (mL)","60");chooseSource("Breastfeeding");chooseSource("Breast milk");chooseSource("Formula")
        compose.onNodeWithTag("Total bottle consumed (mL)").assertTextContains("60");compose.onNodeWithTag("Breast milk consumed (mL)").assertTextContains("10");compose.onNodeWithTag("Formula consumed (mL)").assertTextContains("50")
        save();val f=stored().single();assertTrue(f.breastfeeding);assertEquals(60000L,f.total);assertEquals(10000L,f.breastMilk);assertEquals(50000L,f.formula)
    }

    @Test fun historicalZeroBottleRequiresPositiveAmountWhenAddingBreastfeeding() {
        val f=Feeding(start=System.currentTimeMillis()-60000,total=0,source=FeedingSource.FORMULA)
        runBlocking{app().repository.feeding.insertFeeding(f)}
        edit(f);chooseSource("Breastfeeding");compose.onNodeWithTag("editor-save").performClick()
        compose.onNodeWithTag("feeding-validation").assertTextContains("positive",substring=true);assertEquals(f,stored().single())
        field("Total bottle consumed (mL)","20");save();assertTrue(stored().single().breastfeeding);assertEquals(20000L,stored().single().total)
    }

    @Test fun savedNursingMeasurementSurvivesLateSettingsAndUnitToggle() {
        val f=runBlocking{app().repository.saveFeeding(Feeding(start=System.currentTimeMillis()-60000,total=0,breastfeeding=true,breastfeedingVolume=12345))}
        compose.runOnUiThread {
            val vm=ViewModelProvider(compose.activity)[PumpViewModel::class.java]
            compose.activity.setContent {
                var opening by remember{mutableStateOf(true)};var shown by remember{mutableStateOf(true)}
                val real by vm.settings.collectAsState()
                LaunchedEffect(Unit){delay(1000);opening=false}
                MaterialTheme {if(shown)app.pumping.ui.FeedingEditor(vm,if(opening)real.copy(feedingInputUnit="oz") else real,f,{},{shown=false})}
            }
        }
        compose.waitUntil(10000){compose.onAllNodesWithTag("Measured breastfeeding (mL, optional)").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("Measured breastfeeding (mL, optional)").performScrollTo().assertTextContains("12.35", substring = false)
        compose.waitUntil(10000){runBlocking{app().settings.settings.first().feedingInputUnit=="mL"}}
        compose.onNodeWithContentDescription("Input units").performClick();compose.onNodeWithTag("Measured breastfeeding (oz, optional)").assertExists()
        save();assertEquals(f,stored().single());runBlocking{assertEquals("oz",app().settings.settings.first().feedingInputUnit);assertEquals("mL",app().settings.settings.first().displayUnit)}
    }

    @Test fun timeTileKeepsToggleAtBottomInBothModesAndPreservesDraftOnRecreation() {
        open()
        fun top(tag:String)=compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top
        assertTrue(top("timestamp-start")<top("Record end time"))
        compose.onNodeWithTag("Duration (minutes)").assertDoesNotExist();compose.onNodeWithTag("timestamp-end").assertDoesNotExist()
        val originalStart=compose.onNodeWithTag("timestamp-start").fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        compose.onNodeWithTag("Record end time").performScrollTo().performClick()
        assertTrue(top("Duration (minutes)")<top("timestamp-start"));assertTrue(top("timestamp-start")<top("timestamp-end"));assertTrue(top("timestamp-end")<top("Record end time"))
        assertEquals(originalStart,compose.onNodeWithTag("timestamp-start").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals("",compose.onNodeWithTag("Duration (minutes)").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.onNodeWithTag("timestamp-end").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Not recorded"))
        chooseSource("Breastfeeding");field("Duration (minutes)","25");compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("Duration (minutes)").performScrollTo().assertTextContains("25")
        assertTrue(top("Duration (minutes)")<top("timestamp-start"));save()
        val f=stored().single();assertTrue(f.breastfeeding);assertEquals(1500000L,f.end!!-f.start)
    }
    @Test fun cleanedLabelsDoNotMakeOptionalFieldsRequired() {
        open();compose.onNodeWithText("Stash removal",substring=false).performScrollTo().assertExists()
        compose.onNodeWithText("Optional stock removal").assertDoesNotExist()
        compose.onNodeWithTag("Feeding notes").performScrollTo().assertExists()
        chooseSource("Breastfeeding");save();val f=stored().single()
        assertNull(f.end);assertEquals("",f.notes);assertNull(f.breastfeedingVolume)
        runBlocking{assertTrue(app().repository.feeding.allWithdrawals().isEmpty())}
    }

}
