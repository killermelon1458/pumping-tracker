package app.pumping.ui

import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.pumping.data.FormulaProfile
import app.pumping.data.PumpProfile
import app.pumping.data.PumpType
import app.pumping.data.Settings
import app.pumping.ui.shell.AppShell
import app.pumping.ui.shell.AppearanceChoice
import app.pumping.ui.shell.AppearanceController
import app.pumping.ui.shell.ShellDestination
import app.pumping.ui.shell.rememberShellState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Followup 17 CP5: My pumps and My formulas: compact rows with Edit/Archive on the right when there is room, a
 * whole-row "Add new …", optional details shown directly, the archive consequence beside the action, and the editor as
 * a nested page (Settings) or local page (log editors) with the same saves.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1138dp-h712dp")
class ManagedItemsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val run: (suspend () -> Unit) -> Unit = { block -> runBlocking { block() } }
    private val pumps = mutableStateListOf(PumpProfile(id = "p1", nickname = "Synthetic home pump", brand = "BrandA"))
    private val formulas = mutableStateListOf(FormulaProfile(id = "f1", name = "Synthetic formula", brand = "BrandF"))
    private val archived = mutableListOf<Pair<String, Boolean>>()
    private val deleted = mutableListOf<String>()
    private val pumpActions = PumpActions(run, { p -> pumps.removeAll { it.id == p.id }; pumps += p }, { id, a ->
        archived += id to a; val i = pumps.indexOfFirst { it.id == id }; pumps[i] = pumps[i].copy(archived = a) })
    private val formulaActions = FormulaActions(run, { p -> formulas.removeAll { it.id == p.id }; formulas += p },
        { id, a -> archived += id to a }, { id -> deleted += id; formulas.removeAll { it.id == id } })

    private fun settings() {
        val hooks = PumpingSettingsHooks(sheet = { id, close ->
            when (id) {
                "pumps" -> PumpManagerContent(pumps.toList(), pumpActions, close)
                "formulas" -> FormulaManagerContent(formulas.toList(), formulaActions, close)
                else -> Text("other")
            }
        })
        compose.setContent {
            val state = rememberShellState("only")
            AppShell(PUMPING_IDENTITY, listOf(ShellDestination("only", "Only", { Icon(Icons.Outlined.Star, "Only") }) { scope ->
                Text("content"); scope.SettingsAction()
            }), state, AppearanceController(AppearanceChoice(), {}, {}, {}), pumpingSettingsSections(Settings(), hooks))
        }
        compose.onNodeWithTag("settings-entry").performClick()
    }

    private fun type(tag: String, text: String) {
        compose.onNodeWithTag(tag).performScrollTo().performTextClearance(); compose.onNodeWithTag(tag).performTextInput(text)
    }

    private fun back() { compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }

    @Test fun rowsAreCompactWithActionsBesideTheNameAndTheArchiveConsequenceStated() {
        settings()
        compose.onNodeWithTag("settings-pumps").performScrollTo().performClick()
        val name = compose.onNodeWithTag("pump-profile-p1").getBoundsInRoot()
        val edit = compose.onNodeWithTag("pump-edit-p1").getBoundsInRoot()
        assertTrue("Edit on the right of the name", edit.left >= name.right && edit.top < name.bottom && name.top < edit.bottom)
        compose.onNodeWithText("Archive hides a pump from new sessions; past sessions keep it, and you can restore it.", substring = true).assertExists()
        compose.onNodeWithTag("pump-archive-p1").performClick()
        assertEquals(listOf("p1" to true), archived)
        compose.onNodeWithText("Archived pumps").assertExists()
        compose.onNodeWithText("Not offered when logging. Past sessions stay linked to them. Restore a pump to offer it again.").assertExists()
    }

    @Test fun addTileOpensANestedEditorWithOptionalDetailsAndSavesTheSameRecord() {
        settings()
        compose.onNodeWithTag("settings-pumps").performScrollTo().performClick()
        compose.onNodeWithTag("pump-add").performClick()
        compose.onNodeWithTag("settings-pumps").assertExists() // still beside the list
        compose.onNodeWithText("Optional details").assertIsDisplayed()
        compose.onNodeWithTag("Brand (optional)").assertExists() // shown directly, no toggle
        compose.onNodeWithTag("pump-type-${PumpType.MOBILE_OR_WEARABLE.name}").performClick()
        type("Brand (optional)", " Spectra ")
        compose.onNodeWithTag("Nickname").performScrollTo().assertTextContains("Wearable Spectra")
        compose.onNodeWithTag("pump-save").performScrollTo().performClick()
        compose.waitForIdle()
        val saved = pumps.single { it.id != "p1" }
        assertEquals(PumpProfile(saved.id, PumpType.MOBILE_OR_WEARABLE, "Wearable Spectra", "", "Spectra", "", "", false), saved)
        compose.onNodeWithTag("pump-add").assertExists() // back on the list, not out of Settings
    }

    @Test fun backFromADirtyEditorAsksThenReturnsToTheListNotOutOfSettings() {
        settings()
        compose.onNodeWithTag("settings-pumps").performScrollTo().performClick()
        compose.onNodeWithTag("pump-edit-p1").performClick()
        type("Nickname", "")
        compose.onNodeWithTag("pump-save").performScrollTo().performClick()
        compose.onNodeWithText("Enter a nickname").assertExists()
        back()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithTag("pump-add").assertExists()
        compose.onNodeWithTag("settings-pumps").assertExists() // the editor closed to the list, Settings stays open
        assertEquals("Synthetic home pump", pumps.single().nickname)
    }

    @Test fun formulasOutsideSettingsOfferUseAndDeleteKeepsTheConfirmation() {
        var chosen: String? = null
        var closed = false
        compose.setContent { app.pumping.ui.foundation.AppTheme(app.pumping.ui.foundation.ProductPalette.PINK, dark = true) {
            FormulaManagerContent(formulas.toList(), formulaActions, { closed = true }) { chosen = it } } }
        compose.onNodeWithTag("formula-use-f1").performClick()
        assertEquals("f1", chosen)
        compose.onNodeWithTag("formula-add").performClick()
        compose.onNodeWithTag("Formula brand (optional)").assertExists()
        compose.onNodeWithTag("formula-save").performScrollTo().performClick()
        compose.onNodeWithText("Enter a formula name").assertExists()
        compose.onNodeWithTag("formula-editor-back").performClick() // nothing typed: leaves without asking
        compose.onNodeWithTag("formula-edit-f1").assertExists()
        compose.onNodeWithTag("formula-edit-f1").performClick()
        compose.onNodeWithTag("formula-delete").performScrollTo().performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf("f1"), deleted)
        assertTrue(!closed)
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun narrowLargeTextStacksTheActionsUnderTheName() {
        compose.setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, 1.5f)) {
                app.pumping.ui.foundation.AppTheme(app.pumping.ui.foundation.ProductPalette.PINK, dark = true) { PumpManagerContent(pumps.toList(), pumpActions, {}) }
            }
        }
        val name = compose.onNodeWithTag("pump-profile-p1").getBoundsInRoot()
        val edit = compose.onNodeWithTag("pump-edit-p1").getBoundsInRoot()
        assertTrue("Edit below the name at font 1.5", edit.top >= name.bottom - 1.dp)
    }

    /** Followup 24: an undecided saved pump is shown, marked, and offers its review instead of changes that would be refused. */
    @Test fun anUndecidedItemOffersItsReview() {
        val opened = mutableListOf<String>()
        compose.setContent { app.pumping.ui.foundation.AppTheme(app.pumping.ui.foundation.ProductPalette.PINK, dark = true) { androidx.compose.foundation.layout.Row {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f)) { PumpManagerContent(pumps.toList(), pumpActions, {}, mapOf("pump_profiles/p1" to "r1")) { opened += it } }
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f)) { FormulaManagerContent(formulas.toList(), formulaActions, {}, mapOf("formula_profiles/f1" to "r2"), { opened += it }) }
        } } }
        compose.onAllNodes(androidx.compose.ui.test.hasText("Needs review. One version is shown until you decide.")).let { assertEquals(2, it.fetchSemanticsNodes().size) }
        compose.onNodeWithTag("pump-archive-p1").assertDoesNotExist(); compose.onNodeWithTag("formula-edit-f1").assertDoesNotExist()
        compose.onNodeWithTag("pump-review-p1").performClick(); compose.onNodeWithTag("formula-review-f1").performClick()
        assertEquals(listOf("r1", "r2"), opened)
    }
}
