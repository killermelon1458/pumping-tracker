package app.pumping.ui.shell

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.pumping.ui.foundation.GroupLayout
import app.pumping.ui.foundation.IconStyle
import app.pumping.ui.foundation.LightSurface
import app.pumping.ui.foundation.ProductPalette
import app.pumping.ui.foundation.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The shell is product-independent: these tests use two synthetic destinations and an in-memory appearance store.
 * The same shell hosts Pumping (ui/Root.kt).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class AppShellTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var writes = 0
    private var actions = 0
    private var choice by mutableStateOf(AppearanceChoice())

    private fun shell(restoration: StateRestorationTester? = null, initial: String = "first") {
        val content = @androidx.compose.runtime.Composable {
            val state = rememberShellState(initial)
            val appearance = AppearanceController(choice,
                { writes++; choice = choice.copy(mode = it) }, { writes++; choice = choice.copy(layout = it) }, { writes++; choice = choice.copy(light = it) },
                { writes++; choice = choice.copy(palette = it) }, { writes++; choice = choice.copy(icons = it) })
            val destinations = listOf(
                ShellDestination("first", "First", { Icon(Icons.Outlined.Star, "First") }) { scope ->
                    var taps by rememberSaveable { mutableIntStateOf(0) }
                    Row { Text("First content $taps", Modifier.testTag("first-content")); Text("tap", Modifier.testTag("first-tap").also { }); scope.SettingsAction() }
                },
                ShellDestination("second", "Second", { Icon(Icons.Outlined.Info, "Second") }, DestinationAccent.SECONDARY) { scope ->
                    Row { Text("Second content", Modifier.testTag("second-content")); scope.SettingsAction() }
                },
            )
            AppShell(ShellIdentity("Synthetic", ProductPalette.TEAL), destinations, state, appearance, listOf(
                SettingsSection("Product", listOf(SettingsEntry("open-thing", "Existing feature", null, Icons.Outlined.Info, action = { actions++ }))),
            ))
        }
        if (restoration != null) restoration.setContent(content) else compose.setContent(content)
    }

    private fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

    @Test fun settingsOpensFromADestinationAndBackReturnsToIt() {
        shell()
        compose.onNodeWithTag("tab-second").performClick()
        compose.onNodeWithTag("settings-entry").performClick()
        compose.onNodeWithTag("settings").assertExists()
        compose.onNodeWithTag("tab-first").assertDoesNotExist() // Settings replaces the destination bar on phones
        compose.onNodeWithTag("list-detail-single-pane").assertExists()
        compose.onNodeWithTag("settings-appearance").performClick()
        compose.onNodeWithText("Appearance").assertExists()
        back() // page → list
        compose.onNodeWithTag("settings-appearance").assertExists()
        back() // list → the destination Settings was opened from
        compose.onNodeWithTag("second-content").assertExists()
        compose.onNodeWithTag("tab-second").assertIsSelected()
        assertEquals("opening Settings and Appearance writes no preference", 0, writes)
    }

    @Test fun backArrowClosesSettingsAndActionsReachExistingFeatures() {
        shell()
        compose.onNodeWithTag("settings-entry").performClick()
        compose.onNodeWithTag("settings-open-thing").performClick()
        assertEquals(1, actions)
        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("first-content").assertExists()
    }

    @Test fun appearanceChoicesWriteOnlyWhenChosenAndApplyImmediately() {
        shell()
        compose.onNodeWithTag("settings-entry").performClick()
        compose.onNodeWithTag("settings-appearance").performClick()
        compose.onNodeWithTag("light-group").assertDoesNotExist() // effectively dark: light surface is hidden
        compose.onNodeWithTag("palette-TEAL").assertIsSelected() // no stored palette: the product default
        compose.onNodeWithTag("theme-LIGHT").performClick()
        assertEquals(ThemeMode.LIGHT, choice.mode)
        compose.onNodeWithTag("light-PAPER").performScrollTo().performClick()
        compose.onNodeWithTag("layout-SEGMENTED").performScrollTo().performClick()
        compose.onNodeWithTag("palette-BLUE").performScrollTo().performClick()
        compose.onNodeWithTag("icons-MONOCHROME").performScrollTo().performClick()
        assertEquals(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.SEGMENTED, LightSurface.PAPER, ProductPalette.BLUE, IconStyle.MONOCHROME), choice)
        assertEquals(5, writes)
        compose.onNodeWithTag("theme-DARK").performScrollTo().performClick()
        compose.onNodeWithTag("light-group").assertDoesNotExist()
        assertEquals("hiding the light surface keeps the stored choice", LightSurface.PAPER, choice.light)
        compose.onNodeWithTag("theme-LIGHT").performScrollTo().performClick()
        compose.onNodeWithTag("light-PAPER").performScrollTo().assertIsSelected()
    }

    @Test fun settingsRouteSurvivesRecreation() {
        val restoration = StateRestorationTester(compose)
        shell(restoration)
        compose.onNodeWithTag("tab-second").performClick()
        compose.onNodeWithTag("settings-entry").performClick()
        compose.onNodeWithTag("settings-appearance").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("theme-group").assertExists()
        back(); back()
        compose.onNodeWithTag("second-content").assertExists()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsContentColorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** 1.6.33-gui defect: page titles and the Back arrow outside group cards were black on the dark background. */
    @Test fun settingsPagesGetTheThemesContentColorInDark() {
        run { val mode = ThemeMode.DARK
            var seen: androidx.compose.ui.graphics.Color? = null
            var expected: androidx.compose.ui.graphics.Color? = null
            compose.setContent {
                val state = androidx.compose.runtime.remember { ShellState("only", settingsOpen = true, page = "probe") }
                AppShell(ShellIdentity("Synthetic", ProductPalette.PINK),
                    listOf(ShellDestination("only", "Only", { Icon(Icons.Outlined.Star, "Only") }) {}),
                    state, AppearanceController(AppearanceChoice(mode = mode), {}, {}, {}),
                    listOf(SettingsSection("Probe", listOf(SettingsEntry("probe", "Probe", null, Icons.Outlined.Info, page = {
                        seen = androidx.compose.material3.LocalContentColor.current
                        expected = androidx.compose.material3.MaterialTheme.colorScheme.onBackground
                    })))))
            }
            compose.waitForIdle()
            assertEquals("content color in $mode", expected, seen)
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class AppPageContentColorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** 1.6.35-gui (staged, not delivered) defect PT-0038: AppPage in a host with no Surface (the Synchronization
     *  activity) drew its title and Back arrow black on the dark background. */
    @Test fun appPageSuppliesTheContentColorWithoutAnOuterSurface() {
        val dark = androidx.compose.runtime.mutableStateOf(true)
        var seen: androidx.compose.ui.graphics.Color? = null
        var expected: androidx.compose.ui.graphics.Color? = null
        compose.setContent {
            app.pumping.ui.foundation.AppTheme(ProductPalette.PINK, dark.value) {
                app.pumping.ui.foundation.AppPage("Probe", androidx.compose.foundation.rememberScrollState(), {}) {
                    seen = androidx.compose.material3.LocalContentColor.current
                    expected = androidx.compose.material3.MaterialTheme.colorScheme.onBackground
                }
            }
        }
        for (d in listOf(true, false)) {
            compose.runOnIdle { dark.value = d }
            compose.waitForIdle()
            assertEquals("content color, dark=$d", expected, seen)
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1138dp-h712dp")
class AppShellExpandedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun wideWindowsShowListAndAppearanceSideBySide() {
        var choice by mutableStateOf(AppearanceChoice(mode = ThemeMode.LIGHT))
        compose.setContent {
            val state = rememberShellState("only")
            AppShell(ShellIdentity("Synthetic", ProductPalette.PINK),
                listOf(ShellDestination("only", "Only", { Icon(Icons.Outlined.Star, "Only") }) { it.SettingsAction() }),
                state, AppearanceController(choice, { choice = choice.copy(mode = it) }, {}, {}), emptyList())
        }
        compose.onNodeWithTag("settings-entry").performClick()
        compose.onNodeWithTag("list-detail-two-pane").assertExists()
        compose.onNodeWithTag("settings-appearance").assertIsSelected()
        compose.onNodeWithTag("theme-group").assertExists()
        compose.onNodeWithTag("appearance-back").assertDoesNotExist() // beside the list, the page has no Back arrow
        compose.onNodeWithTag("theme-DARK").performClick()
        assertEquals(ThemeMode.DARK, choice.mode)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("settings").assertDoesNotExist()
    }
}
