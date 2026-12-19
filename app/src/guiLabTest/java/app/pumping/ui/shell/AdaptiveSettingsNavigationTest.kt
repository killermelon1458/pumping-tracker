package app.pumping.ui.shell

import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.unit.Density
import app.pumping.ui.foundation.AppGroup
import app.pumping.ui.foundation.AppPage
import app.pumping.ui.foundation.NavRow
import app.pumping.ui.foundation.ProductPalette
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The shared adaptive Settings host (docs/gui/ADAPTIVE_SETTINGS.md §1, followup 17 CP1): every page renders in the
 * detail pane beside the list when the usable width allows, nested details replace their page (never a third pane),
 * Back follows nested → page → list → close, unsaved forms are guarded, and the route survives recreation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AdaptiveSettingsNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var legacyClosed = 0
    private var dirty by mutableStateOf(false)

    /** A page with a nested detail, built only from the shared components and the page scope. */
    @Composable
    private fun ItemsPage(onBack: (() -> Unit)?) {
        val page = requireNotNull(LocalSettingsPage.current)
        val sub = page.sub
        if (sub == null) AppPage("Items", rememberScrollState(), onBack, backTag = "items-back") {
            AppGroup("Items") { row { NavRow("Item one", null, Icons.Outlined.Star, tag = "item-one") { page.openSub("one") } } }
        } else AppPage("Item $sub", rememberScrollState(), page::closeSub, backTag = "item-back") {
            SettingsLeaveGuard(dirty)
            var typed by rememberSaveable { mutableStateOf("") }
            Text("Editing $sub [$typed]", Modifier.testTag("item-editor"))
            TextButton({ typed += "x" }, Modifier.testTag("item-type")) { Text("type") }
        }
    }

    private fun shell(fontScale: Float = 1f, restoration: StateRestorationTester? = null) {
        val content = @Composable {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                val state = rememberShellState("only")
                AppShell(ShellIdentity("Synthetic", ProductPalette.PINK),
                    listOf(ShellDestination("only", "Only", { Icon(Icons.Outlined.Star, "Only") }) { scope ->
                        Text("Destination", Modifier.testTag("destination")); scope.SettingsAction()
                    }),
                    state, AppearanceController(AppearanceChoice(), {}, {}, {}),
                    listOf(SettingsSection("Product", listOf(
                        SettingsEntry("items", "Items", null, Icons.Outlined.Info, page = { onBack -> ItemsPage(onBack) }),
                        SettingsEntry("legacy", "Legacy sheet", null, Icons.Outlined.Info, page = { _ ->
                            HostedSheetPage("legacy") { close ->
                                TextButton({ legacyClosed++; close() }, Modifier.testTag("legacy-save")) { Text("Save legacy") }
                            }
                        }),
                    ))))
            }
        }
        if (restoration != null) restoration.setContent(content) else compose.setContent(content)
        compose.onNodeWithTag("settings-entry").performClick()
    }

    private fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

    @Test @Config(qualifiers = "w1138dp-h712dp")
    fun expandedHostsEveryPageAndNestedDetailBesideTheList() {
        shell()
        compose.onNodeWithTag("list-detail-two-pane").assertExists()
        compose.onNodeWithTag("settings-legacy").performClick()
        compose.onNodeWithTag("hosted-legacy").assertExists()
        compose.onNodeWithTag("settings-items").assertExists() // the list stays beside a hosted legacy sheet
        compose.onNodeWithTag("legacy-save").performClick()
        assertEquals(1, legacyClosed)
        compose.onNodeWithTag("theme-group").assertExists() // a finished sheet returns to the default page
        compose.onNodeWithTag("settings-items").performClick()
        compose.onNodeWithTag("items-back").assertDoesNotExist() // no Back on a top-level detail beside the list
        compose.onNodeWithTag("item-one").performClick()
        compose.onNodeWithTag("item-editor").assertExists()
        compose.onNodeWithTag("settings-items").assertExists() // nested detail replaces the page, never a third pane
        compose.onNodeWithTag("item-back").performClick() // top-left Back returns to the page
        compose.onNodeWithTag("item-one").assertExists()
        compose.onNodeWithTag("item-one").performClick()
        back() // system Back: nested → page
        compose.onNodeWithTag("item-one").assertExists()
        back() // two panes: page → close Settings
        compose.onNodeWithTag("destination").assertExists()
    }

    @Test @Config(qualifiers = "w411dp-h891dp")
    fun compactNavigatesListPageNestedAndBackInOrder() {
        shell()
        compose.onNodeWithTag("list-detail-single-pane").assertExists()
        compose.onNodeWithTag("settings-items").performClick()
        compose.onNodeWithTag("item-one").performClick()
        compose.onNodeWithTag("item-editor").assertExists()
        back(); compose.onNodeWithTag("item-one").assertExists()
        compose.onNodeWithTag("items-back").performClick(); compose.onNodeWithTag("settings-items").assertExists()
        compose.onNodeWithTag("settings-legacy").performClick()
        compose.onNodeWithTag("legacy-save").performClick()
        compose.onNodeWithTag("settings-legacy").assertExists() // one pane: a finished sheet returns to the list
        back(); compose.onNodeWithTag("destination").assertExists()
    }

    @Test @Config(qualifiers = "w1138dp-h712dp")
    fun largeTextOnAWideWindowFallsBackToOnePane() {
        shell(fontScale = 2f)
        compose.onNodeWithTag("list-detail-single-pane").assertExists()
        compose.onNodeWithTag("settings-items").performClick()
        compose.onNodeWithTag("items-back").assertExists()
    }

    @Test @Config(qualifiers = "w1138dp-h712dp")
    fun unsavedChangesAreConfirmedBeforeLeaving() {
        shell()
        compose.onNodeWithTag("settings-items").performClick()
        compose.onNodeWithTag("item-one").performClick()
        dirty = true
        compose.onNodeWithTag("settings-legacy").performClick()
        compose.onNodeWithTag("settings-discard").assertExists()
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithTag("item-editor").assertExists()
        back()
        compose.onNodeWithTag("settings-discard").assertExists()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithTag("item-one").assertExists()
        dirty = false
    }

    @Test @Config(qualifiers = "w1138dp-h712dp")
    fun pageNestedDetailAndDraftSurviveRecreation() {
        val restoration = StateRestorationTester(compose)
        shell(restoration = restoration)
        compose.onNodeWithTag("settings-items").performClick()
        compose.onNodeWithTag("item-one").performClick()
        compose.onNodeWithTag("item-type").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Editing one [x]").assertExists()
        back(); compose.onNodeWithTag("item-one").assertExists()
    }

    @Test fun shellStateSaverKeepsTheNestedRoute() {
        val state = ShellState("a", settingsOpen = true, page = "items", sub = "one")
        val saved = with(ShellState.Saver) { androidx.compose.runtime.saveable.SaverScope { true }.save(state) }!!
        val restored = ShellState.Saver.restore(saved)!!
        assertEquals(listOf(true, "items", "one"), listOf(restored.settingsOpen, restored.settingsPage, restored.settingsSub))
        restored.back(twoPane = true); assertEquals(null, restored.settingsSub)
        restored.back(twoPane = true); assertEquals(false, restored.settingsOpen)
    }
}

/** Followup 17 CP3: a saved selection of a retired destination (the Profile tab) falls back to the first destination. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class RetiredDestinationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aSavedRetiredDestinationOpensTheFirstDestination() {
        compose.setContent {
            val state = androidx.compose.runtime.remember { ShellState(app.pumping.ui.RETIRED_DESTINATION_PROFILE) }
            AppShell(ShellIdentity("Synthetic", ProductPalette.PINK), listOf(
                ShellDestination(app.pumping.ui.DESTINATION_PUMP, "Pump", { Icon(Icons.Outlined.Star, "Pump") }) { Text("Pump body", Modifier.testTag("pump-body")) },
                ShellDestination(app.pumping.ui.DESTINATION_STATS, "Stats", { Icon(Icons.Outlined.Info, "Stats") }) { Text("Stats body") },
            ), state, AppearanceController(AppearanceChoice(), {}, {}, {}), emptyList())
        }
        compose.onNodeWithTag("pump-body").assertExists()
        compose.onNodeWithTag("tab-pump").assertIsSelected()
        compose.onNodeWithTag("tab-profile").assertDoesNotExist()
    }
}
