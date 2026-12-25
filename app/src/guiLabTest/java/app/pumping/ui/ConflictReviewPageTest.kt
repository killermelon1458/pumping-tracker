package app.pumping.ui

import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import app.pumping.data.*
import app.pumping.scenario.ConflictScenarios
import app.pumping.scenario.ReviewStores
import app.pumping.sync.*
import app.pumping.ui.foundation.*
import app.pumping.ui.review.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Conflict review as a person uses it, over the engine's own reviews (followup 21). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], qualifiers = "w411dp-h891dp-xhdpi")
class ConflictReviewPageTest {
    @get:Rule val compose = createComposeRule()
    private val stores = ReviewStores()
    private var closed = 0
    private var corrected: Triple<String, String, String>? = null
    @After fun close() = stores.close()

    private fun conflicts(a: Repository) = runBlocking { a.db.syncDao().allConflicts() }
    private fun scenario(set: ConflictScenarios.Set) = runBlocking { stores.scenario(set).first }
    private fun records(a: Repository) = runBlocking { a.readReviews().records.mapValues { it.value.value } }

    private fun show(a: Repository, focus: String? = null): StateRestorationTester {
        val tester = StateRestorationTester(compose)
        tester.setContent {
            val live by a.db.syncDao().conflicts().collectAsState(conflicts(a))
            AppTheme(PUMPING_IDENTITY.defaultPalette, true, GroupLayout.HYBRID) {
                ConflictReviewPage(live, Settings(displayUnit = "mL", stashInputUnit = "mL"), null,
                    ReviewSource(a::readReviews, a::previewReview, a::resolveReview) { t, i, r -> corrected = Triple(t, i, r) }, focus) { closed++ }
            }
        }
        return tester
    }
    private fun await(m: SemanticsMatcher) { compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle() }
    private fun pump(a: Repository, id: String) = conflicts(a).first { id in it.data }.id
    private fun choose(text: String) {
        await(hasTestTag("choice") and hasText(text)); compose.onNode(hasTestTag("choice") and hasText(text)).performScrollTo().performClick()
        await(hasTestTag("outcome-Kept") or hasTestTag("outcome-Removed"))
    }
    private fun confirm(text: String) = compose.onNode(hasText(text) and hasClickAction() and hasAnyAncestor(hasTestTag("outcome-dialog"))).performClick()

    @Test fun decidingLaterAndLeavingChangeNothing() {
        val a = scenario(ConflictScenarios.Set.RECORDS); val before = records(a); val open = conflicts(a).map { it.id }.toSet()
        show(a); await(hasText("7 to review"))
        val id = pump(a, "fx2-c1-pump")
        compose.onNodeWithTag("conflict-$id").performScrollTo().performClick()
        choose("Keep 130 mL"); compose.onNodeWithText("Not now").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("decide-later").performScrollTo().performClick()
        await(hasText("7 to review"))
        compose.onNodeWithTag("conflicts-back").performClick(); compose.waitForIdle()
        assertEquals(1, closed); assertEquals(before, records(a)); assertEquals(open, conflicts(a).map { it.id }.toSet())
    }

    @Test fun confirmingStoresTheChoiceAndReturnsToTheList() {
        val a = scenario(ConflictScenarios.Set.RECORDS)
        val restoration = show(a); await(hasText("7 to review"))
        val id = pump(a, "fx2-c1-pump")
        compose.onNodeWithTag("conflict-$id").performScrollTo().performClick()
        await(hasText("Your choice"))
        restoration.emulateSavedInstanceStateRestore()
        choose("Keep 125 mL")
        compose.onNodeWithTag("outcome-Not kept").assert(hasAnyDescendant(hasText("130 mL", substring = true)))
        confirm("Keep 125 mL")
        await(hasText("6 to review")); compose.onNodeWithText("Done").assertExists()
        assertEquals(125_000L, runBlocking { a.dao.session("fx2-c1-pump")!!.volume })
        assertTrue(conflicts(a).none { it.id == id })
    }

    /** Storing removes the review from the page before the result is reported; the result still arrives. */
    @Test fun theResultIsReportedEvenWhenTheReviewDisappearsFirst() {
        val a = scenario(ConflictScenarios.Set.RECORDS); val id = pump(a, "fx2-c1-pump")
        val live = mutableStateOf(conflicts(a)); val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val source = ReviewSource(a::readReviews, a::previewReview, { r, action, shown -> a.resolveReview(r, action, shown); live.value = conflicts(a); gate.await() }) { _, _, _ -> }
        compose.setContent { AppTheme(PUMPING_IDENTITY.defaultPalette, true, GroupLayout.HYBRID) {
            ConflictReviewPage(live.value, Settings(displayUnit = "mL", stashInputUnit = "mL"), null, source, id) { closed++ } } }
        choose("Keep 125 mL"); confirm("Keep 125 mL")
        await(hasText("This item is settled")); gate.complete(Unit)
        await(hasText("6 to review")); compose.onNodeWithText("Done").assertExists()
    }

    @Test fun deletingNeedsAConfirmationThatNamesTheRecord() {
        val a = scenario(ConflictScenarios.Set.RECORDS)
        show(a, pump(a, "fx2-c2-pump"))
        choose("Delete the pump")
        compose.onNodeWithTag("outcome-Removed").assert(hasAnyDescendant(hasText("100 mL", substring = true)))
        assertNotNull(runBlocking { a.dao.session("fx2-c2-pump") })
        confirm("Delete the pump"); compose.waitUntil(15_000) { runBlocking { a.dao.session("fx2-c2-pump") } == null }
    }

    /** A record's badge opens its review directly, and Back returns to where the badge was. */
    @Test fun focusOpensOneReviewAndBackLeaves() {
        val a = scenario(ConflictScenarios.Set.RECORDS)
        show(a, pump(a, "fx2-c1-pump")); await(hasText("Your choice"))
        compose.onNodeWithTag("review-back").performClick(); compose.waitForIdle()
        assertEquals(1, closed)
    }

    @Test fun aReviewSettledElsewhereSaysSo() {
        val a = scenario(ConflictScenarios.Set.RECORDS); val id = pump(a, "fx2-c1-pump")
        show(a, id); await(hasText("Your choice"))
        val group = conflicts(a).first { it.id == id }.let { org.json.JSONObject(it.data).getJSONArray("groups").getString(0) }
        runBlocking { a.sync.selectVersion(id, group) }
        await(hasText("This item is settled"))
        compose.onNodeWithTag("choice").assertDoesNotExist()
    }

    /** The records change between reading the outcome and confirming: nothing is stored and the new outcome is shown. */
    @Test fun aChangedOutcomeIsShownAgainBeforeAnythingIsStored() {
        val a = scenario(ConflictScenarios.Set.RECORDS); val id = pump(a, "fx2-c1-pump"); val other = pump(a, "fx2-c2-pump")
        val source = ReviewSource(a::readReviews, a::previewReview, { r, action, shown ->
            // Another choice arrives at the last moment, once.
            if (conflicts(a).any { it.id == other }) runBlocking {
                a.sync.selectVersion(other, org.json.JSONObject(conflicts(a).first { it.id == other }.data).getJSONArray("groups").getString(0)) }
            a.resolveReview(r, action, shown)
        }) { _, _, _ -> }
        val fixed = conflicts(a)
        compose.setContent { AppTheme(PUMPING_IDENTITY.defaultPalette, true, GroupLayout.HYBRID) {
            ConflictReviewPage(fixed, Settings(displayUnit = "mL", stashInputUnit = "mL"), null, source, id) { closed++ } } }
        choose("Keep 125 mL"); confirm("Keep 125 mL")
        await(hasText("The records changed"))
        assertTrue(conflicts(a).any { it.id == id }); assertEquals(120_000L, runBlocking { a.dao.session("fx2-c1-pump")!!.volume })
        await(hasTestTag("outcome-Kept")); confirm("Keep 125 mL")
        compose.waitUntil(15_000) { conflicts(a).none { it.id == id } }
        assertEquals(125_000L, runBlocking { a.dao.session("fx2-c1-pump")!!.volume })
    }

    @Test fun overdrawnBagIsSettledByCorrectingOneWithdrawal() {
        val a = scenario(ConflictScenarios.Set.STASH); val id = conflicts(a).first { it.kind == "INVENTORY" }.id
        val bag = org.json.JSONObject(conflicts(a).first { it.id == id }.data).getString("bagId")
        show(a, id); await(hasTestTag("review-correction"))
        compose.onNodeWithTag("missing-choice").performScrollTo().assert(hasText("Keep both is not possible", substring = true))
        compose.onNodeWithTag("review-correction").performScrollTo().performClick(); await(hasTestTag("outcome-Kept"))
        confirm("Save the correction"); await(hasText("4 to review"))
        assertEquals(0L, runBlocking { a.dao.remaining(bag) })
        assertFalse(runBlocking { a.db.syncDao().held(bag) })
    }

    @Test fun correctingByHandOpensTheEditorWithoutStoring() {
        val a = scenario(ConflictScenarios.Set.RECORDS); val id = pump(a, "fx2-c1-pump"); val before = records(a)
        show(a, id); await(hasText("Your choice"))
        compose.onNodeWithText("Correct this pump by hand").performScrollTo().performClick()
        await(hasTestTag("outcome-Not kept")); confirm("Open the pump"); compose.waitForIdle()
        assertEquals(Triple("sessions", "fx2-c1-pump", id), corrected); assertEquals(before, records(a))
    }

    @Test fun comparisonsReadAsOneItemAndTargetsAreLarge() {
        val a = scenario(ConflictScenarios.Set.RECORDS); show(a, pump(a, "fx2-c1-pump")); await(hasText("Your choice"))
        val spoken = compose.onNodeWithTag("compare-volume").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertEquals("Amount. This device: 130 mL. Other device: 125 mL", spoken)
        // Nodes cut by the edge of the screen report a clipped target, so each control is scrolled into view first.
        listOf(hasTestTag("choice"), hasTestTag("decide-later"), hasText("Correct this pump by hand")).forEach { m ->
            repeat(compose.onAllNodes(m).fetchSemanticsNodes().size) { i ->
                val b = compose.onAllNodes(m)[i].performScrollTo().fetchSemanticsNode().touchBoundsInRoot
                assertTrue("$m $b", with(compose.density) { b.height.toDp() >= 47.5.dp && b.width.toDp() >= 47.5.dp })
            }
        }
    }

    /** Followup 22 CP2: a storage failure while previewing or saving is explained, stores nothing and leaves the item usable. */
    @Test fun anUnexpectedFailureIsExplainedAndStoresNothing() {
        val a = scenario(ConflictScenarios.Set.RECORDS); val before = records(a); val open = conflicts(a).map { it.id }.toSet()
        fun block() = a.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail BEFORE INSERT ON sync_decisions BEGIN SELECT RAISE(ABORT,'c1-pump 130000'); END")
        fun allow() = a.db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail")
        show(a, pump(a, "fx2-c1-pump"))
        block()
        await(hasTestTag("choice")); compose.onAllNodes(hasTestTag("choice")).onFirst().performScrollTo().performClick()
        await(hasText("Nothing was changed, and the item stays here", substring = true))
        compose.onNodeWithText("c1-pump", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        allow()
        compose.onAllNodes(hasTestTag("choice")).onFirst().performScrollTo().performClick()
        await(hasTestTag("outcome-Kept") or hasTestTag("outcome-Removed"))
        block()
        compose.onNode(hasTestTag("outcome-dialog")).assertExists()
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("outcome-dialog"))).filter(!hasText("Not now")).onLast().performClick()
        await(hasText("Nothing was changed, and the item stays here", substring = true))
        assertEquals(before, records(a)); assertEquals(open, conflicts(a).map { it.id }.toSet())
    }

    @Test fun aListThatCannotBeReadOffersToTryAgain() {
        val a = scenario(ConflictScenarios.Set.RECORDS); var broken = true; var reported = 0
        compose.setContent { AppTheme(PUMPING_IDENTITY.defaultPalette, true, GroupLayout.HYBRID) {
            ConflictReviewPage(conflicts(a), Settings(), null, ReviewSource({ if (broken) error("x") else a.readReviews() }, a::previewReview, a::resolveReview, { reported++ }) { _, _, _ -> }, null) {}
        } }
        await(hasText("These items could not be opened")); assertEquals(1, reported)
        broken = false; compose.onNodeWithText("Try again").performClick()
        await(hasText("7 to review"))
    }
}
