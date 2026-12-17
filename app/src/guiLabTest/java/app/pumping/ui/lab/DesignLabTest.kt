package app.pumping.ui.lab

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DesignLabTest {
    @get:Rule val compose = createComposeRule()
    private var closed = false
    private val lab get() = LabState.get(false)

    @Before fun open() {
        LabState.resetForTest()
        compose.setContent { DesignLab(appDark = false) { closed = true } }
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()
    private fun press(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performClick()
    /** Dialog content scrolls while its actions do not: scroll first only where a scroll container exists. */
    private fun tapDialog(tag: String) {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true)
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    @Test fun navigationReturnsAndVariantSwitchKeepsDemoState() {
        tap("nav-Synchronization")
        compose.onNodeWithText("Connections").assertIsDisplayed()
        tap("switch-Pause synchronization")
        assertTrue(lab.demo.paused)
        press("lab-back")
        assertEquals(LabRoute.ROOT, lab.route)
        tap("layout-B")
        assertEquals(LabLayout.SEGMENTED, lab.layout)
        tap("more-styles")
        tap("palette-Blue")
        tap("nav-Synchronization")
        assertTrue("demo state survives a variant switch", lab.demo.paused)
        press("lab-back")
        press("lab-back")
        assertTrue(closed)
    }

    @Test fun componentStyleIsOneSharedSelectionThatPersistsAndKeepsOtherState() {
        val layout = lab.layout; val palette = lab.palette
        tap("components-NATIVE")
        assertEquals(LabComponentStyle.NATIVE, lab.components)
        tap("nav-Synchronization")
        lab.demo.pending = 7
        compose.onAllNodesWithTag("progress-current", useUnmergedTree = true).assertCountEquals(0)
        press("lab-back")
        tap("nav-Component comparison")
        assertEquals(LabRoute.EXPRESSIVE, lab.route)
        compose.onNodeWithTag("compare-components-NATIVE", useUnmergedTree = true).performScrollTo().assertIsSelected()
        compose.onNodeWithTag("progress-native", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        tap("compare-components-CURRENT")
        compose.onNodeWithTag("progress-current", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        tap("compare-choice-Month")
        compose.onNodeWithTag("compare-choice-Month", useUnmergedTree = true).performScrollTo().assertIsSelected()
        tap("compare-components-NATIVE")
        compose.onNodeWithTag("compare-choice-Month", useUnmergedTree = true).performScrollTo().assertIsSelected()
        tap("native-row-0")
        tapDialog("primary-OK")
        assertEquals(LabComponentStyle.NATIVE, lab.components)
        assertEquals(layout, lab.layout); assertEquals(palette, lab.palette); assertEquals(7, lab.demo.pending)
        press("lab-back")
        assertEquals(LabRoute.ROOT, lab.route)
        tap("text-Reset demo")
        assertEquals(LabComponentStyle.NATIVE, lab.components)
    }

    @Test fun backupOffersNoGeneralDeleteRecordsAction() {
        tap("nav-Backup & data")
        compose.onAllNodesWithText("Delete all records", substring = true).assertCountEquals(0)
        tap("destructive-Restore and replace…")
        tapDialog("text-Cancel")
        assertNull(lab.demo.lastOutcome)
    }

    @Test fun resetDemoRestoresExamplesButKeepsStyle() {
        tap("layout-A")
        lab.demo.pending = 0
        tap("text-Reset demo")
        assertEquals(3, lab.demo.pending)
        assertEquals(LabLayout.CONTINUOUS, lab.layout)
    }

    @Test fun disabledSwitchExplainsAndResolvesItsPrerequisite() {
        tap("nav-Synchronization")
        tap("switch-Synchronization")
        assertFalse(lab.demo.syncEnabled)
        compose.onNodeWithTag("switch-Local network (IP)", useUnmergedTree = true).assertIsNotEnabled()
        compose.onAllNodesWithTag("text-Turn on", useUnmergedTree = true)[0].performScrollTo().performClick()
        assertTrue(lab.demo.syncEnabled)
    }

    @Test fun remoteOpensAuthorizationWhichNeedsBothIndependentChoices() {
        tap("nav-Synchronization")
        tap("switch-Remote synchronization")
        assertTrue(lab.demo.disclosureOpen)
        assertFalse("turning Remote on waits for authorization", lab.demo.remote)
        compose.onNodeWithTag("primary-Accept and continue", useUnmergedTree = true).assertIsNotEnabled()
        tapDialog("ack-documents")
        assertTrue("ack registered", lab.demo.ackDocuments)
        compose.onNodeWithTag("primary-Accept and continue", useUnmergedTree = true).assertIsNotEnabled()
        tapDialog("ack-hosted")
        assertTrue("second ack registered", lab.demo.ackHosted)
        compose.onNodeWithTag("primary-Accept and continue", useUnmergedTree = true).assertIsEnabled()
        tapDialog("text-Cancel")
        assertFalse(lab.demo.disclosureOpen)
        assertEquals("cancel keeps the prior state", Authorization.NONE, lab.demo.authorization)
        assertFalse(lab.demo.ackDocuments || lab.demo.ackHosted)

        tap("switch-Remote synchronization")
        tapDialog("secondary-Continue with local only")
        assertFalse(lab.demo.remote)
        assertTrue(lab.demo.ip)

        tap("switch-Remote synchronization")
        tapDialog("ack-documents"); tapDialog("ack-hosted")
        tapDialog("primary-Accept and continue")
        assertEquals(Authorization.PENDING, lab.demo.authorization)
        assertFalse(lab.demo.remote)
    }

    @Test fun documentLinkReturnsToTheDisclosureWithChoicesKept() {
        lab.demo.disclosureOpen = true
        compose.waitForIdle()
        tapDialog("ack-documents")
        // Simulate the link (LinkAnnotation) handler: leave for the document, then Back.
        lab.demo.disclosureOpen = false; lab.demo.reopenDisclosure = true; lab.open(LabRoute.DOC_PRIVACY)
        compose.waitForIdle()
        press("lab-back")
        assertTrue(lab.demo.disclosureOpen)
        assertTrue("choices survive the document visit", lab.demo.ackDocuments)
        assertFalse(lab.demo.ackHosted)
    }

    @Test fun destructiveActionsNeedSeparateConfirmationAndCancelChangesNothing() {
        tap("nav-Synchronization")
        tap("destructive-Reset identity…")
        tapDialog("text-Cancel")
        assertEquals(0, lab.demo.identityResets)
        tap("destructive-Reset identity…")
        tapDialog("destructive-Reset identity")
        assertEquals(1, lab.demo.identityResets)
        compose.onNodeWithTag("demo-outcome").assertIsDisplayed()
        tapDialog("primary-OK")
        assertNull(lab.demo.lastOutcome)
    }

    @Test fun labInteractionsWriteNothingToAppStorage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val before = snapshot(context)
        tap("nav-Synchronization")
        tap("switch-Synchronization"); tap("switch-Synchronization")
        tap("switch-Pause synchronization")
        tap("destructive-Reset identity…"); tapDialog("destructive-Reset identity"); tapDialog("primary-OK")
        press("lab-back")
        tap("nav-Backup & data")
        tap("primary-Back up now"); tapDialog("primary-OK")
        press("lab-back")
        tap("switch-Dark theme")
        assertEquals(before, snapshot(context))
    }

    private fun snapshot(context: Context): List<String> =
        listOf(context.filesDir, File(context.applicationInfo.dataDir, "shared_prefs"), File(context.applicationInfo.dataDir, "databases"),
            context.noBackupFilesDir, context.cacheDir)
            .flatMap { root -> root.walkTopDown().filter { it.isFile }.map { "${it.path}:${it.length()}:${it.lastModified()}" }.toList() }
            .sorted()
}
