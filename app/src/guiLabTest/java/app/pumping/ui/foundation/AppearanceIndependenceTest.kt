package app.pumping.ui.foundation

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.pumping.ui.shell.AppShell
import app.pumping.ui.shell.AppearanceChoice
import app.pumping.ui.shell.AppearanceController
import app.pumping.ui.shell.ShellDestination
import app.pumping.ui.shell.ShellIdentity
import app.pumping.ui.shell.rememberShellState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Followup 16: display mode, palette, light surface, group style and icon style are orthogonal. Group style changes
 * geometry only; icon style changes icon tint only; palette changes accent colors only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class AppearanceIndependenceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class Seen { var tint = Color.Unspecified; var primary = Color.Unspecified; var heading = Color.Unspecified }

    private var layout by mutableStateOf(GroupLayout.HYBRID)
    private var icons by mutableStateOf(IconStyle.COLORFUL)
    private var palette by mutableStateOf(ProductPalette.PINK)
    private var dark by mutableStateOf(true)

    private fun content(seen: Seen) = compose.setContent {
        AppTheme(palette, dark, layout, light = LightSurface.STANDARD, icons = icons) {
            seen.tint = iconTint(Accent.PRIMARY)
            seen.primary = MaterialTheme.colorScheme.primary
            seen.heading = LocalAppRoles.current.heading
            Column(Modifier.width(360.dp)) {
                AppGroup("Group") {
                    row { NavRow("First", "Summary", Icons.Outlined.Info, tag = "first") {} }
                    row { NavRow("Second", null, Icons.Outlined.Info, tag = "second") {} }
                }
            }
        }
    }

    private fun bounds(): Pair<DpRect, DpRect> {
        compose.waitForIdle()
        return compose.onNodeWithTag("first").getBoundsInRoot() to compose.onNodeWithTag("second").getBoundsInRoot()
    }

    @Test fun groupStyleNeverChangesColors() {
        val seen = Seen(); content(seen)
        val colors = GroupLayout.entries.map { layout = it; compose.waitForIdle(); Triple(seen.tint, seen.primary, seen.heading) }
        assertEquals("tint, accent and heading are identical in every group style", 1, colors.toSet().size)
    }

    @Test fun iconStyleChangesTintOnlyNotGeometryOrAccent() {
        val seen = Seen(); content(seen)
        GroupLayout.entries.forEach { l ->
            layout = l
            icons = IconStyle.COLORFUL; val colorful = bounds(); val tint = seen.tint; val primary = seen.primary
            icons = IconStyle.MONOCHROME; val mono = bounds()
            assertEquals("$l: icon style leaves geometry unchanged", colorful, mono)
            assertNotEquals(tint, seen.tint)
            assertEquals(primary, seen.primary)
        }
    }

    @Test fun groupStylesHaveDistinctGeometry() {
        val seen = Seen(); content(seen)
        val gaps = GroupLayout.entries.associateWith { layout = it; val (a, b) = bounds(); b.top - a.bottom }
        // Mosaic separates rows by a gap; Flow and Harmony are continuous, separated only by a 1dp divider.
        assertEquals(LocalAppTokensDefault.segmentGap, gaps.getValue(GroupLayout.SEGMENTED))
        assertEquals(1.dp, gaps.getValue(GroupLayout.HYBRID))
        assertEquals(1.dp, gaps.getValue(GroupLayout.CONTINUOUS))
        assertEquals(groupTreatment(GroupLayout.CONTINUOUS).card, false)
        assertEquals(groupTreatment(GroupLayout.HYBRID).card, true)
    }

    @Test fun warningAndDestructiveKeepTheirColorInMonochrome() {
        var warning = Color.Unspecified; var destructive = Color.Unspecified; var neutralPrimary = Color.Unspecified
        compose.setContent {
            AppTheme(ProductPalette.PINK, true, icons = IconStyle.MONOCHROME) {
                warning = iconTint(Accent.WARNING); destructive = iconTint(Accent.DESTRUCTIVE); neutralPrimary = iconTint(Accent.PRIMARY)
                assertEquals(LocalAppRoles.current.warning, warning)
                assertEquals(LocalAppRoles.current.destructive, destructive)
                assertEquals(MaterialTheme.colorScheme.onSurfaceVariant, neutralPrimary)
            }
        }
        compose.waitForIdle()
    }

    @Test fun paletteFollowsTheChoiceAndOtherwiseTheProductDefault() {
        var primary = Color.Unspecified
        var choice by mutableStateOf(AppearanceChoice())
        compose.setContent {
            AppShell(ShellIdentity("Another product", ProductPalette.TEAL),
                listOf(ShellDestination("only", "Only", {}) { _: app.pumping.ui.shell.ShellScope -> Probe { primary = it } }),
                rememberShellState("only"), AppearanceController(choice, {}, {}, {}), emptyList())
        }
        compose.waitForIdle()
        assertEquals(appColorScheme(ProductPalette.TEAL, true).primary, primary)
        choice = choice.copy(palette = ProductPalette.BLUE); compose.waitForIdle()
        assertEquals(appColorScheme(ProductPalette.BLUE, true).primary, primary)
    }

    @Composable private fun Probe(report: (Color) -> Unit) { report(MaterialTheme.colorScheme.primary) }

    private companion object { val LocalAppTokensDefault = appTokens(UiDensity.COMFORTABLE) }
}
