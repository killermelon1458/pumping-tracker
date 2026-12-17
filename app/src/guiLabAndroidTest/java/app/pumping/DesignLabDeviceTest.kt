package app.pumping

import android.graphics.Bitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.ui.lab.LabState
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * GUI identity only. Drives the real app shell: gear → design lab → every layout, palette and theme → nested pages
 * and dialogs → Back to the ordinary tabs. Saves screenshots under the app's external files `lab-shots/<labShot>-…`.
 * Font scale and orientation are set by the caller (adb) so the same tour runs at each.
 */
class DesignLabDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val prefix = InstrumentationRegistry.getArguments().getString("labShot") ?: "default"
    private var shots = 0

    @Before fun freshLab() = LabState.resetForTest()

    private fun node(tag: String): SemanticsNodeInteraction = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun tap(tag: String) { runCatching { node(tag).performScrollTo() }; node(tag).performClick(); compose.waitForIdle() }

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

    @Test fun labTour() {
        node("design-lab-entry").assertIsDisplayed().minTouch(width = true)
        tap("design-lab-entry")
        node("design-lab").assertIsDisplayed()
        shot("root")

        for (layout in listOf("A", "B", "C")) {
            tap("layout-$layout")
            compose.onNodeWithTag("nav-Synchronization", useUnmergedTree = true).performScrollTo()
            shot("root-${layout.first()}")
            tap("nav-Synchronization")
            shot("sync-${layout.first()}")
            tap("lab-back")
        }
        tap("more-styles")
        for (palette in listOf("Blue", "Teal", "Pink")) for (mode in listOf("Light", "Dark")) {
            tap("palette-$palette"); tap("mode-$mode")
            compose.onNodeWithTag("nav-Appearance", useUnmergedTree = true).performScrollTo()
            shot("palette-$palette-$mode")
        }
        tap("density-Compact"); shot("compact"); tap("density-Comfortable"); tap("more-styles")

        // Every clickable element on the root page keeps a 48dp target.
        val inLab = hasClickAction() and hasAnyAncestor(hasTestTag("design-lab"))
        compose.onAllNodes(inLab).fetchSemanticsNodes().indices.forEach { compose.onAllNodes(inLab)[it].minTouch() }

        tap("nav-Synchronization")
        tap("switch-Remote synchronization")
        node("remote-disclosure").assertIsDisplayed()
        shot("disclosure")
        tap("text-Cancel")
        tap("destructive-Reset identity…")
        shot("destructive-confirm")
        tap("text-Cancel")
        tap("switch-Synchronization")
        shot("sync-off-prerequisites")
        tap("lab-back")

        tap("nav-Component gallery")
        shot("gallery")
        compose.onAllNodesWithTag("secondary-Two-action decision", useUnmergedTree = true)[0].performScrollTo().performClick()
        shot("dialog-two-action")
        tap("text-Keep editing")
        tap("lab-back")
        tap("nav-Cohesion preview"); shot("preview"); tap("lab-back")
        tap("nav-Material 3 Expressive"); shot("expressive")
        tap("native-toggle-Week"); tap("native-primary")
        runCatching { node("native-wavy").performScrollTo() }; shot("expressive-lower")
        tap("switch-Expressive theme"); shot("expressive-theme-off"); tap("lab-back")

        // Back from the root closes the lab and the ordinary tabs remain usable.
        tap("lab-back")
        assertTrue(compose.onAllNodesWithTag("design-lab").fetchSemanticsNodes().isEmpty())
        node("tab-profile").performClick()
        compose.waitForIdle()
        node("tab-pump").performClick()
        shot("back-to-tabs")
    }
}
