package app.pumping.ui.visual

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import app.pumping.data.Settings
import app.pumping.ui.foundation.GroupLayout
import app.pumping.ui.foundation.LightSurface
import app.pumping.ui.foundation.ProductPalette
import app.pumping.ui.foundation.ThemeMode
import app.pumping.ui.pumpingSettingsSections
import app.pumping.ui.shell.*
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

/** Visual cases for the real Settings (shell + Pumping's rows) with default synthetic settings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class SettingsVisualTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var zone: TimeZone
    private lateinit var locale: Locale

    @Before fun fixtures() {
        zone = TimeZone.getDefault(); locale = Locale.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC")); Locale.setDefault(Locale.US)
    }

    @After fun restore() { TimeZone.setDefault(zone); Locale.setDefault(locale) }

    private fun settings(choice: AppearanceChoice, page: String? = null, scale: Float = 1f) = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) {
            val state = remember { ShellState("pump", settingsOpen = true, page = page) }
            AppShell(ShellIdentity("Pumping", ProductPalette.PINK),
                listOf(ShellDestination("pump", "Pump", { Icon(Icons.Outlined.Star, "Pump") }) {}),
                state, AppearanceController(choice, {}, {}, {}),
                pumpingSettingsSections(Settings(), {}, {}, designLab = {}))
        }
    }

    @Test fun rootDark() {
        settings(AppearanceChoice())
        compose.verifyVisual("settings-root-dark")
    }

    @Test fun appearanceLightPaperMosaic() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.SEGMENTED, LightSurface.PAPER), page = APPEARANCE_PAGE)
        compose.verifyVisual("settings-appearance-light-paper-mosaic")
    }

    @Config(qualifiers = "w320dp-h800dp-xhdpi")
    @Test fun appearanceNarrowLargestFont() {
        settings(AppearanceChoice(), page = APPEARANCE_PAGE, scale = 2f)
        compose.verifyVisual("settings-appearance-w320-font20-dark")
    }

    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun expandedTwoPaneLightStandardFlow() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.CONTINUOUS, LightSurface.STANDARD))
        compose.verifyVisual("settings-expanded-light-standard-flow")
    }
}
