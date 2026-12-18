package app.pumping.ui.shell

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.pumping.ui.foundation.GroupLayout
import app.pumping.ui.foundation.IconStyle
import app.pumping.ui.foundation.ProductPalette
import app.pumping.ui.foundation.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real Appearance page demonstrates its own choices and adapts its controls to the measured space and text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppearancePageTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var choice by mutableStateOf(AppearanceChoice())

    private fun open(fontScale: Float = 1f, page: String? = APPEARANCE_PAGE) {
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                val state = rememberShellState("only")
                AppShell(ShellIdentity("Synthetic", ProductPalette.PINK), listOf(ShellDestination("only", "Only", {}) { it.SettingsAction() }), state,
                    AppearanceController(choice, { choice = choice.copy(mode = it) }, { choice = choice.copy(layout = it) },
                        { choice = choice.copy(light = it) }, { choice = choice.copy(palette = it) }, { choice = choice.copy(icons = it) }),
                    emptyList())
                androidx.compose.runtime.LaunchedEffect(Unit) { state.openSettings(page) }
            }
        }
        compose.waitForIdle()
    }

    private fun gapBetweenPreviewRows(): Float {
        val a = compose.onNodeWithText("Example · reminder").performScrollTo().getBoundsInRoot()
        val b = compose.onNodeWithText("Example · storage").performScrollTo().getBoundsInRoot()
        return (b.top - a.top).value
    }

    @Test @Config(qualifiers = "w411dp-h891dp")
    fun thePageItselfTakesTheChosenGroupStyle() {
        open()
        val harmony = gapBetweenPreviewRows()
        compose.onNodeWithTag("layout-SEGMENTED").performScrollTo().performClick()
        val mosaic = gapBetweenPreviewRows()
        assertTrue("Mosaic separates the page's own rows by a gap ($harmony → $mosaic)", mosaic > harmony)
        compose.onNodeWithTag("icons-MONOCHROME").performScrollTo().performClick()
        compose.onNodeWithTag("palette-TEAL").performScrollTo().performClick()
        assertEquals(AppearanceChoice(ThemeMode.DARK, GroupLayout.SEGMENTED, palette = ProductPalette.TEAL, icons = IconStyle.MONOCHROME), choice)
        compose.onNodeWithTag("palette-TEAL").assertIsSelected()
    }

    @Test @Config(qualifiers = "w411dp-h891dp")
    fun defaultWidthUsesSwatchAndMiniatureRowsAndShowsSurfacesOnlyInLight() {
        open()
        compose.onNodeWithTag("palette-row").assertExists()
        compose.onNodeWithTag("layout-tiles").assertExists()
        compose.onNodeWithTag("light-group").assertDoesNotExist()
        compose.onNodeWithTag("theme-LIGHT").performClick()
        compose.onNodeWithTag("light-MIST").performScrollTo().performClick()
        compose.onNodeWithTag("light-MIST").assertIsSelected()
    }

    @Test @Config(qualifiers = "w320dp-h700dp")
    fun narrowWidthAtTheLargestFontFallsBackToFullRows() {
        open(fontScale = 2f)
        // Short palette names still fit three swatches across; the longer group-style names fall back to rows.
        compose.onNodeWithTag("palette-row").assertExists()
        compose.onNodeWithTag("layout-list").assertExists()
        compose.onNodeWithTag("layout-HYBRID").performScrollTo().assertIsSelected()
    }

    @Test @Config(qualifiers = "w711dp-h1100dp")
    fun tabletPortraitAtLargeFontUsesOnePane() {
        open(fontScale = 1.5f, page = null)
        compose.onNodeWithTag("list-detail-single-pane").assertExists()
    }

    @Test @Config(qualifiers = "w711dp-h1100dp")
    fun tabletPortraitAtDefaultFontUsesTwoPanes() {
        open(fontScale = 1f, page = null)
        compose.onNodeWithTag("list-detail-two-pane").assertExists()
        compose.onNodeWithTag("list-pane").getBoundsInRoot().let { assertTrue(it.right - it.left >= 300.dp) }
    }
}
