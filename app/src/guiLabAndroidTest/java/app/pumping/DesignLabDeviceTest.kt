package app.pumping

import app.pumping.ui.foundation.*
import android.graphics.Bitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.ui.lab.LabState
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * GUI identity only. Drives the real app shell: Settings → Appearance (every mode, palette, surface, group and icon style);
 * Settings → Development → Component gallery and Tracking playground → their pages and dialogs → Back to Settings and the tabs. Saves screenshots under the app's external files `lab-shots/<labShot>-…`.
 * Font scale and orientation are set by the caller (adb) so the same tour runs at each.
 */
class DesignLabDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val prefix = InstrumentationRegistry.getArguments().getString("labShot") ?: "default"
    private var shots = 0

    @Before fun freshLab() = LabState.resetForTest()

    private fun node(tag: String): SemanticsNodeInteraction = compose.onNodeWithTag(tag, useUnmergedTree = true)
    /** Text inside the lab only: the real tabs stay composed underneath the lab's full-screen dialog. */
    private fun labText(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag("design-lab")))
    /** Display mode is stored asynchronously (DataStore): wait until the Light surface group matches the mode, so
     *  the next tap is not injected while rows move. */
    private fun mode(name: String, lightShown: Boolean?) {
        tap("theme-$name")
        if (lightShown != null) runCatching { compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("light-group", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() == lightShown } }
        compose.waitForIdle()
    }
    private fun tap(tag: String) { runCatching { node(tag).performScrollTo() }; node(tag).performClick(); compose.waitForIdle() }
    /** A history row in a preview: the real screens use lazy lists, so rows below the fold (landscape, large font)
     *  are not composed until the list scrolls to them. */
    private fun tapRow(tag: String) {
        val lists = compose.onAllNodes(hasScrollToNodeAction() and hasAnyAncestor(hasTestTag("design-lab")))
        val count = lists.fetchSemanticsNodes().size
        for (i in 0 until count) if (runCatching { lists[i].performScrollToNode(hasTestTag(tag)) }.isSuccess) break
        compose.waitForIdle(); tap(tag)
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        Thread.sleep(300)
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "lab-shots").apply { mkdirs() }
        File(dir, "$prefix-${"%02d".format(++shots)}-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Touch target (not only the drawn size) is at least 48dp. */
    private fun SemanticsNodeInteraction.minTouch(width: Boolean = false) {
        // Larger of the unclipped layout size (touch bounds clip to zero off screen) and the touch bounds, which
        // include Material's minimum interactive padding around 40dp icon buttons.
        val n = fetchSemanticsNode()
        val min = with(n.layoutInfo.density) { 48.dp.toPx() } - 1f
        val h = maxOf(n.size.height.toFloat(), n.touchBoundsInRoot.height)
        val w = maxOf(n.size.width.toFloat(), n.touchBoundsInRoot.width)
        assertTrue("touch height $h for ${n.config}", h >= min)
        if (width) assertTrue("touch width $w", w >= min)
    }

    /** Real shell: every tab offers Settings in its existing header row (no extra row). */
    @Test fun everyTabOffersSettingsInItsHeaderRow() {
        for ((tab, label) in listOf("tab-pump" to "Last pump", "tab-feeding" to "Last feed", "tab-stash" to "Stash",
            "tab-stats" to "-day streak", "tab-profile" to "Profile")) {
            node(tab).performClick(); compose.waitForIdle()
            val text = compose.onNode(hasText(label, substring = label.startsWith("-")) and !hasClickAction()).getBoundsInRoot()
            val gear = node("settings-entry").assertIsDisplayed().getBoundsInRoot()
            assertTrue("$label gear row", gear.top < text.bottom && text.top < gear.bottom)
            node("settings-entry").minTouch(width = true)
            shot("header-$tab")
        }
    }

    /**
     * Real Settings and Appearance (synthetic instrumentation store): open from a tab, every theme, surface and
     * group style, Back to the same tab. Restores Dark, Standard and Harmony at the end.
     */
    @Test fun realSettingsTour() {
        node("tab-stash").performClick(); compose.waitForIdle()
        tap("settings-entry"); node("settings").assertIsDisplayed(); shot("settings")
        tap("settings-appearance"); shot("appearance-dark")
        mode("LIGHT", true)
        for (light in listOf("STANDARD", "LINEN", "MIST", "PAPER")) { tap("light-$light"); shot("appearance-light-$light") }
        for (layout in listOf("CONTINUOUS", "SEGMENTED", "HYBRID")) { tap("layout-$layout"); runCatching { node("appearance-back").performClick() }
            compose.waitForIdle(); shot("settings-light-$layout"); runCatching { tap("settings-appearance") } }
        for (palette in listOf("BLUE", "TEAL", "PINK")) { tap("palette-$palette"); shot("appearance-palette-$palette") }
        tap("icons-MONOCHROME"); shot("appearance-monochrome"); tap("icons-COLORFUL")
        mode("SYSTEM", null); shot("appearance-system")
        // Follow system on a dark device hides the light surfaces: return to Light before restoring Standard.
        mode("LIGHT", true); tap("light-STANDARD"); tap("layout-HYBRID"); mode("DARK", false)
        assertTrue("light surface hidden while dark", compose.onAllNodesWithTag("light-group", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        runCatching { node("appearance-back").performClick() }; compose.waitForIdle()
        tap("settings-pumps"); shot("settings-opens-existing-feature")
        // System Back goes to the focused window: the existing feature's sheet closes, Settings stays.
        androidx.test.espresso.Espresso.pressBack(); compose.waitForIdle()
        node("settings").assertIsDisplayed()
        tap("settings-back")
        node("tab-stash").assertIsDisplayed()
        node("tab-profile").performClick(); compose.waitForIdle()
        // Profile is a lazy list: scroll it until the Appearance row is composed.
        compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().indices.forEach { i ->
            runCatching { compose.onAllNodes(hasScrollToNodeAction())[i].performScrollToNode(hasTestTag("profile-appearance")) } }
        compose.waitForIdle()
        tap("profile-appearance"); node("theme-group").assertIsDisplayed(); shot("profile-routes-to-appearance")
        androidx.test.espresso.Espresso.pressBack(); compose.waitForIdle()
        if (compose.onAllNodesWithTag("settings", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) tap("settings-back")
        node("tab-profile").assertIsDisplayed()
    }

    /** Settings → Development → Component gallery: every family, in the app's appearance; Back returns to Settings. */
    @Test fun galleryTour() {
        tap("settings-entry")
        node("settings-gallery").performScrollTo().assertIsDisplayed().minTouch()
        tap("settings-gallery")
        node("design-lab").assertIsDisplayed(); shot("gallery")
        for (tag in listOf("gallery-nav", "gallery-palette-TEAL", "gallery-layout-SEGMENTED", "primary-Save", "switch-On",
            "gallery-long-group", "field-Device name", "progress", "danger-zone")) {
            runCatching { node(tag).performScrollTo() }; compose.waitForIdle(); shot("gallery-$tag")
        }
        tap("gallery-density-COMPACT"); shot("gallery-compact"); tap("gallery-density-COMFORTABLE")
        tap("destructive-Delete…"); shot("gallery-confirm"); tap("text-Cancel")
        tap("nav-Form pattern"); shot("form-pattern"); tap("text-Cancel")
        tap("lab-back")
        assertTrue(compose.onAllNodesWithTag("design-lab").fetchSemanticsNodes().isEmpty())
        node("settings").assertIsDisplayed()
        tap("settings-back")
    }

    /** Settings → Development → Tracking playground: real screens over synthetic records, demo forms, no nested Settings. */
    @Test fun playgroundTour() {
        tap("settings-entry")
        node("settings-playground").performScrollTo().assertIsDisplayed().minTouch()
        tap("settings-playground"); shot("playground")
        tap("nav-Pump preview"); shot("pump-preview")
        tap("preview-settings"); shot("preview-gear-explains"); tap("primary-OK")
        labText("Quick Log").performClick(); compose.waitForIdle(); shot("pump-form")
        compose.onNodeWithTag("pump-volume").performTextInput("6.25"); compose.waitForIdle()
        node("form-footer").performScrollTo(); shot("pump-form-footer")
        tap("primary-Save"); shot("pump-saved")
        tap("lab-back")
        tap("nav-Pump preview")
        val created = LabState.get().tracking.sessions.first()
        tapRow("session-${created.id}"); shot("pump-edit")
        tap("secondary-Edit layout"); shot("pump-layout-editing")
        tap("layout-show-notes"); tap("layout-up-milk"); tap("primary-Done"); shot("pump-layout-done")
        tap("secondary-Edit layout"); tap("text-Reset to default"); tap("primary-Done")
        tap("destructive-Delete session"); shot("pump-delete-dialog")
        tap("destructive-Delete"); shot("pump-after-delete")
        labText("Timer Start").performClick(); compose.waitForIdle()
        tap("primary-Start"); shot("timer-running"); tap("primary-Pause"); tap("secondary-Reset"); tap("destructive-Reset"); tap("lab-back")
        labText("Set Reminder").performClick(); compose.waitForIdle(); shot("pump-reminder"); tap("lab-back")
        tap("preview-tab-feeding"); shot("feeding-preview")
        tap("log-feeding"); tap("primary-Save"); shot("feeding-validation")
        tap("feeding-source-Breast milk"); compose.onNodeWithTag("feeding-total").performTextInput("3.5"); compose.waitForIdle()
        shot("feeding-form"); tap("primary-Save"); shot("feeding-saved")
        tap("lab-back")
        // Back from the playground root closes it (returning to Settings) and the ordinary tabs remain usable.
        tap("lab-back")
        assertTrue(compose.onAllNodesWithTag("design-lab").fetchSemanticsNodes().isEmpty())
        node("settings").assertIsDisplayed()
        tap("settings-back")
        node("tab-profile").performClick(); compose.waitForIdle()
        node("tab-pump").performClick()
        shot("back-to-tabs")
    }
}
