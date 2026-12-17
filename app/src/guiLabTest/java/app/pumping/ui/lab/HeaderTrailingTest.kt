package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.pumping.ui.TrackingHeaderRow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The GUI build's settings gear shares the "Last …" row instead of occupying an empty row above it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HeaderTrailingTest {
    @get:Rule val compose = createComposeRule()

    private fun show(width: Int, fontScale: Float, controls: Boolean) = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
            Box(Modifier.width(width.dp)) {
                TrackingHeaderRow("Last pump",
                    trailing = { Text("⚙", Modifier.testTag("gear")) },
                    controls = if (controls) { { Text("Synced", Modifier.testTag("sync-pill")) } } else null)
            }
        }
    }

    private fun top(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
    private fun label() = compose.onNodeWithText("Last pump").getBoundsInRoot()

    private fun sameRow(a: androidx.compose.ui.unit.DpRect, b: androidx.compose.ui.unit.DpRect) =
        a.top < b.bottom && b.top < a.bottom

    @Test fun wideHeaderKeepsLabelSyncAndGearOnOneRow() {
        show(400, 1f, controls = true)
        assertTrue(sameRow(label(), top("gear"))); assertTrue(sameRow(label(), top("sync-pill")))
        assertTrue(top("gear").left > top("sync-pill").right)
    }

    @Test fun gearAloneSitsAtTheEndOfTheLabelRow() {
        show(360, 1f, controls = false)
        assertTrue(sameRow(label(), top("gear")))
    }

    @Test fun narrowOrLargeFontFallsBackWithGearStillBesideTheLabel() {
        show(360, 1.3f, controls = true)
        assertTrue(sameRow(label(), top("gear")))
        assertTrue(top("sync-pill").top >= label().bottom)
    }
}
