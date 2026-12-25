package app.pumping.ui

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.pumping.data.*
import app.pumping.scenario.ImportScenes
import app.pumping.ui.foundation.*
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The import page as a person uses it, over the real importers (followup 23 CP1). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], qualifiers = "w411dp-h891dp-xhdpi")
class ImportPageTest {
    @get:Rule val compose = createComposeRule()
    private val scenes = ImportScenes()
    private var closed = 0; private var reviews = 0; private var safety = 0
    @After fun close() = scenes.close()

    private fun show(flow: ImportFlow, scale: Float = 1f) {
        compose.setContent {
            var preferences by remember { mutableStateOf(false) }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                AppTheme(PUMPING_IDENTITY.defaultPalette, true, GroupLayout.HYBRID) {
                    ImportContent(flow, "Partner phone", preferences, { preferences = it }, { safety++ }, { reviews++ }) { closed++ }
                }
            }
        }
        compose.waitForIdle()
    }
    private fun await(m: SemanticsMatcher) { compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle() }
    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test fun pairedMergeNeedsApprovalThenShowsTheResultAndLeadsToReviews() {
        val (a, flow) = scenes.paired(); show(flow)
        compose.onNodeWithTag("import-merge").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("replace-unavailable").performScrollTo().assert(hasText("unpair first", substring = true))
        compose.onNodeWithTag("import-replace").assertIsNotEnabled()
        tap("import-approve"); tap("import-merge")
        await(hasText("1 record added"))
        compose.onNodeWithText("Partner phone gets the additions", substring = true).assertExists()
        compose.onNodeWithText("left for review", substring = true).assertExists()
        assertNotNull(runBlocking { a.dao.session("late") })
        compose.onNodeWithText("Open Conflict review").performScrollTo().performClick(); assertEquals(1, reviews)
        tap("import-done"); assertEquals(1, closed)
    }

    @Test fun restoringDeletedRecordsIsAskedForSeparately() {
        val (a, flow) = scenes.paired(); show(flow)
        val before = compose.onNodeWithTag("merge-effect").fetchSemanticsNode().let { n -> n.children.map { it.config[SemanticsProperties.Text].first().text } }
        assertTrue(before.any { it.endsWith("deleted.") })
        tap("import-restore"); tap("import-approve"); tap("import-merge"); await(hasText("What happened to the backup's records"))
        assertEquals(2, runBlocking { a.db.syncDao().allConflicts().size }); compose.onNodeWithText("2 items need your decision").assertExists()
    }

    @Test fun replaceIsConfirmedOnlyAfterTheSafetyBackup() {
        val (a, flow) = scenes.unpaired(); show(flow); val before = runBlocking { a.dao.allSessions() }
        tap("import-replace"); assertEquals(1, safety); assertEquals(before, runBlocking { a.dao.allSessions() })
        compose.runOnIdle { flow.saveSafety(false) {} }
        await(hasTestTag("replace-dialog")); compose.onNodeWithText("Keep my records").performClick(); compose.waitForIdle()
        assertEquals(before, runBlocking { a.dao.allSessions() }); compose.onNodeWithText("Nothing was changed.").performScrollTo().assertExists()
        compose.runOnIdle { flow.saveSafety(false) {} }; await(hasTestTag("replace-dialog"))
        compose.onNode(hasText("Replace all records") and hasClickAction() and hasAnyAncestor(hasTestTag("replace-dialog"))).performClick()
        await(hasText("Your records were replaced")); assertNotEquals(before.map { it.id }, runBlocking { a.dao.allSessions().map { it.id } })
    }

    @Test fun aBackupThatCannotBeMergedOffersNoMergeButton() {
        show(scenes.refused().second)
        compose.onNodeWithText("This backup cannot be merged").performScrollTo().assertExists()
        assertTrue(compose.onAllNodesWithTag("import-merge").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("import-replace").performScrollTo().assertIsEnabled()
    }

    @Test fun anUnreadableFileSaysThatNothingChanged() {
        show(scenes.broken()); compose.onNodeWithText("This file could not be imported").assertExists()
        compose.onNodeWithText("Your records were not changed.", substring = true).assertExists(); tap("primary-Close"); assertEquals(1, closed)
    }

    /** No wording that hides the effect, no contradiction, and every control is large and named, also with large text. */
    @Test fun wordsAndTargets() {
        show(scenes.paired().second, scale = 1.5f)
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().flatMap { n -> n.config[SemanticsProperties.Text].map { it.text } }
        assertFalse(texts.any { it == "Import" }); assertFalse(texts.any { "reject" in it || "suppress" in it || "native" in it || "ledger" in it })
        for (n in compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()) {
            with(compose.density) { assertTrue("${n.config}", maxOf(n.size.height.toFloat(), n.touchBoundsInRoot.height).toDp() >= 47.5.dp) }
            assertTrue("${n.config}", n.config.getOrNull(SemanticsProperties.Text) != null || n.config.getOrNull(SemanticsProperties.ContentDescription) != null || n.children.isNotEmpty())
        }
    }
}
