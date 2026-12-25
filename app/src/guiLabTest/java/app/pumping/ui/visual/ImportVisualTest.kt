package app.pumping.ui.visual

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import app.pumping.scenario.ImportScenes
import app.pumping.ui.*
import app.pumping.ui.foundation.*
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The import page (followup 23 CP1). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h1700dp-xhdpi")
class ImportVisualTest {
    @get:Rule val compose = createComposeRule()
    private val scenes = ImportScenes()
    @After fun close() = scenes.close()

    private fun show(flow: ImportFlow, dark: Boolean = true, scale: Float = 1f, layout: GroupLayout = GroupLayout.HYBRID) {
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            AppTheme(PUMPING_IDENTITY.defaultPalette, dark, layout) { Surface(color = MaterialTheme.colorScheme.background) {
                ImportContent(flow, "Partner phone", false, {}, {}, {}) {}
            } }
        } }
        compose.waitForIdle()
    }
    @Test fun unpairedDark() { show(scenes.unpaired().second); compose.verifyVisual("import-unpaired-dark") }
    @Test fun pairedDark() { show(scenes.paired().second); compose.verifyVisual("import-paired-dark") }
    @Test fun pairedLight() { show(scenes.paired().second, dark = false, scale = 1.3f, layout = GroupLayout.SEGMENTED); compose.verifyVisual("import-paired-light-1.3") }
    @Config(qualifiers = "w360dp-h2600dp-xhdpi")
    @Test fun refusedLargeFont() { show(scenes.refused().second, scale = 1.5f); compose.verifyVisual("import-refused-1.5") }
    @Config(qualifiers = "w1138dp-h1300dp-xhdpi")
    @Test fun wideDark() { show(scenes.paired().second); compose.verifyVisual("import-wide-dark") }
    @Config(qualifiers = "w411dp-h891dp-xhdpi")
    @Test fun doneDark() {
        val flow = scenes.paired().second; show(flow); compose.runOnIdle { flow.merge(true, false, false) }
        compose.waitUntil(15_000) { flow.step is ImportStep.Done }; compose.waitForIdle(); compose.verifyVisual("import-done-dark")
    }
    @Config(qualifiers = "w411dp-h891dp-xhdpi")
    @Test fun confirmReplaceDark() {
        val flow = scenes.unpaired().second; show(flow); compose.runOnIdle { flow.saveSafety(false) {} }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("replace-dialog").fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle()
        VisualCheck.compare("import-replace-confirm-dark", compose.onNodeWithTag("replace-dialog").captureToImage().asAndroidBitmap()).message?.let { throw AssertionError(it) }
    }
}
