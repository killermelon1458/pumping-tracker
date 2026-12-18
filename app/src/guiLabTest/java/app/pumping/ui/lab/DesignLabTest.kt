package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

/** The permanent Component Gallery and the tracking playground (followup 16 CP3). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class DesignLabTest {
    @get:Rule val compose = createComposeRule()
    private var closed = 0
    private var entry by mutableStateOf(LabEntry.GALLERY)
    private val lab get() = LabState.get()
    private val appearance = LabAppearance(ProductPalette.PINK, false, GroupLayout.HYBRID, LightSurface.STANDARD, IconStyle.COLORFUL)

    @Before fun open() {
        LabState.resetForTest()
        compose.setContent { DesignLab(appearance, entry) { closed++ } }
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()
    private fun press(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performClick()
    private fun tapDialog(tag: String) {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true)
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    @Test fun galleryOpensAtItsRootAndBackReturnsToSettings() {
        assertEquals(LabRoute.GALLERY, lab.route)
        tap("nav-Form pattern")
        assertEquals(LabRoute.FORM_DEMO, lab.route)
        press("text-Cancel") // the form's own Cancel (no edits, so no discard prompt)
        assertEquals(LabRoute.GALLERY, lab.route)
        press("lab-back")
        assertEquals("Back from the gallery root closes it (back to Settings)", 1, closed)
    }

    @Test fun galleryShowsEveryComponentFamilyAndTheAppearanceControls() {
        listOf("gallery-density-group", "gallery-nav", "gallery-palette-row", "gallery-light-group", "gallery-layout-tiles",
            "primary-Save", "secondary-Export", "text-Show details", "destructive-Delete…", "switch-On", "switch-Disabled with a fix",
            "gallery-segment-group", "gallery-long-group", "gallery-six-group", "radio-Start", "field-Device name", "progress",
            "danger-zone", "nav-Form pattern").forEach {
            compose.onAllNodesWithTag(it, useUnmergedTree = true).fetchSemanticsNodes().let { n -> assertTrue("missing $it", n.isNotEmpty()) }
        }
        // The removed simulated Settings tree and comparison switch are gone.
        listOf("nav-Synchronization", "nav-Appearance", "lab-controls", "components-NATIVE").forEach {
            compose.onAllNodesWithTag(it, useUnmergedTree = true).assertCountEquals(0)
        }
        compose.onAllNodesWithText("Terms & Privacy").assertCountEquals(0)
    }

    @Test fun densityIsTheOnlyOverrideAndAppearanceSamplesStayLocal() {
        tap("gallery-density-COMPACT")
        assertEquals(UiDensity.COMPACT, lab.density)
        tap("gallery-palette-TEAL")
        compose.onNodeWithTag("gallery-palette-TEAL", useUnmergedTree = true).assertIsSelected()
        tap("gallery-layout-SEGMENTED")
        compose.onNodeWithTag("gallery-layout-SEGMENTED", useUnmergedTree = true).assertIsSelected()
    }

    @Test fun destructiveActionsNeedSeparateConfirmationAndCancelChangesNothing() {
        tap("destructive-Delete…")
        tapDialog("text-Cancel")
        assertNull(lab.demo.lastOutcome)
        tap("destructive-Delete…")
        tapDialog("secondary-Continue")
        tapDialog("destructive-Delete bag")
        compose.onNodeWithTag("demo-outcome").assertIsDisplayed()
        tapDialog("primary-OK")
        assertNull(lab.demo.lastOutcome)
    }

    @Test fun playgroundIsSeparateAndNeverOpensSettingsInsideSettings() {
        entry = LabEntry.PLAYGROUND; compose.waitForIdle()
        assertEquals(LabRoute.PLAYGROUND, lab.route)
        tap("nav-Pump preview")
        press("preview-settings")
        assertEquals("the preview gear explains instead of nesting Settings", LabRoute.PUMP_PREVIEW, lab.route)
        tapDialog("primary-OK")
        press("lab-back")
        assertEquals(LabRoute.PLAYGROUND, lab.route)
        press("lab-back")
        assertEquals(1, closed)
    }

    @Test fun labInteractionsWriteNothingToAppStorage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val before = snapshot(context)
        tap("gallery-density-COMPACT")
        tap("gallery-palette-BLUE")
        tap("switch-On")
        tap("destructive-Delete…"); tapDialog("secondary-Continue"); tapDialog("destructive-Delete bag"); tapDialog("primary-OK")
        assertFalse(lab.demo.gallerySwitch)
        assertEquals(before, snapshot(context))
    }

    private fun snapshot(context: Context): List<String> =
        listOf(context.filesDir, File(context.applicationInfo.dataDir, "shared_prefs"), File(context.applicationInfo.dataDir, "databases"),
            context.noBackupFilesDir, context.cacheDir)
            .flatMap { root -> root.walkTopDown().filter { it.isFile }.map { "${it.path}:${it.length()}:${it.lastModified()}" }.toList() }
            .sorted()
}
