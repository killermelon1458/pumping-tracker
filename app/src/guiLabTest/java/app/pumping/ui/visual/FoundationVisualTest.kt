package app.pumping.ui.visual

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.pumping.ui.foundation.*
import app.pumping.ui.lab.*
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Visual regression cases for the shared foundation and the development gallery (synthetic fixtures only).
 * Deterministic: UTC, en-US, fixed lab clock, explicit theme/surface/layout/font/window per case, xhdpi rendering.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class FoundationVisualTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var zone: TimeZone
    private lateinit var locale: Locale

    @Before fun fixtures() {
        zone = TimeZone.getDefault(); locale = Locale.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC")); Locale.setDefault(Locale.US)
        LabClock.fixed = 1_765_000_000_000L
        LabState.resetForTest()
    }

    @After fun restore() { LabClock.fixed = null; TimeZone.setDefault(zone); Locale.setDefault(locale); LabState.resetForTest() }

    private fun look(dark: Boolean = true, palette: ProductPalette = ProductPalette.PINK, layout: GroupLayout = GroupLayout.HYBRID,
                     light: LightSurface = LightSurface.STANDARD, icons: IconStyle = IconStyle.COLORFUL) = LabAppearance(palette, dark, layout, light, icons)

    /** Opens [entry], then [route] inside it (the lab always starts at the entry's root). */
    private fun labAt(entry: LabEntry, route: LabRoute? = null, look: LabAppearance = look(), scale: Float = 1f) {
        show(scale) { DesignLab(look, entry) {} }
        if (route != null) { compose.runOnIdle { LabState.get().open(route) }; compose.waitForIdle() }
    }

    private fun show(scale: Float = 1f, content: @Composable () -> Unit) = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, scale), content = content)
    }

    @Test fun playgroundRootDark() {
        labAt(LabEntry.PLAYGROUND)
        compose.verifyVisual("playground-root-dark")
    }

    @Config(qualifiers = "w411dp-h3200dp-xhdpi")
    @Test fun galleryFullLightTealMonochromeMosaic() {
        labAt(LabEntry.GALLERY, look = look(false, ProductPalette.TEAL, GroupLayout.SEGMENTED, LightSurface.LINEN, IconStyle.MONOCHROME))
        compose.verifyVisual("gallery-full-light-teal-mono-mosaic")
    }

    @Config(qualifiers = "w360dp-h800dp-xhdpi")
    @Test fun galleryNarrowLargeFont() {
        labAt(LabEntry.GALLERY, scale = 1.3f)
        compose.verifyVisual("gallery-w360-font13-dark")
    }

    @Test fun galleryDark() {
        labAt(LabEntry.GALLERY)
        compose.verifyVisual("gallery-dark")
    }

    @Test fun pumpPreviewDark() {
        labAt(LabEntry.PLAYGROUND, LabRoute.PUMP_PREVIEW)
        compose.verifyVisual("pump-preview-dark")
    }

    @Test fun pumpLogFormAndDiscardDialog() {
        labAt(LabEntry.PLAYGROUND, LabRoute.PUMP_PREVIEW)
        compose.onNodeWithText("Quick Log").performClick()
        compose.verifyVisual("pump-log-dark")
        compose.onNodeWithTag("pump-volume").performTextInput("3.5")
        compose.onNodeWithTag("text-Cancel", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        val dialog = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        VisualCheck.compare("dialog-discard-dark", dialog).message?.let { throw AssertionError(it) }
    }

    /** The connected-choice fix at the phone width and fonts that failed in 1.6.32-gui, light and dark. */
    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test fun choiceGroupsNarrow() = choice("choice-groups-w296-font13-dark", true, 1.3f)

    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test fun choiceGroupsNarrowLargestFont() = choice("choice-groups-w296-font20-light", false, 2.0f)

    private fun choice(name: String, dark: Boolean, scale: Float) {
        show(scale) {
            AppTheme(ProductPalette.PINK, dark, light = LightSurface.PAPER) {
                androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Light surface", style = MaterialTheme.typography.labelLarge)
                    ChoiceGroup(LightSurface.entries, LightSurface.STANDARD, { it.label }, {}, tag = "light")
                    Text("Theme", style = MaterialTheme.typography.labelLarge)
                    ChoiceGroup(ThemeMode.entries, ThemeMode.DARK, { it.label }, {}, tag = "mode")
                    Text("Layout", style = MaterialTheme.typography.labelLarge)
                    ChoiceGroup(GroupLayout.entries, GroupLayout.SEGMENTED, { it.label }, {}, tag = "layout")
                    Text("Unit", style = MaterialTheme.typography.labelLarge)
                    ChoiceGroup(listOf("oz", "mL"), "mL", { it }, {}, tag = "unit")
                }
                }
            }
        }
        compose.verifyVisual(name)
    }
}
