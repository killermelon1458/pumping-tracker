package app.pumping.ui.foundation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The shared form contract (GUI_STANDARD.md goal 3) on a synthetic form. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class FormContractTest {
    @get:Rule val compose = createComposeRule()

    data class Item(val name: String = "", val amount: String = "")
    private val saver: Saver<Item, Any> = listSaver({ listOf(it.name, it.amount) }, { Item(it[0], it[1]) })
    private fun validate(i: Item) = buildMap {
        if (i.name.isBlank()) put("name", "Enter a name")
        if (i.amount.isNotEmpty() && i.amount.toBigDecimalOrNull() == null) put("amount", "Enter a number")
    }

    private var saves = 0
    private var closed = 0
    private var lastSaved: Item? = null

    private fun form(initial: Item = Item(), restoration: StateRestorationTester? = null) {
        val content = @androidx.compose.runtime.Composable {
            val draft = rememberFormDraft(initial, saver, ::validate)
            val guard = rememberSaveGuard()
            var open by rememberSaveable { mutableStateOf(true) }
            if (open) AppTheme(ProductPalette.PINK, dark = true) { FormScaffold("Item", draft, guard, onClose = { closed++; open = false }, onSave = { saves++; lastSaved = it; true }) {
                AppTextField("Name", draft.draft.name, { v -> draft.update("name") { it.copy(name = v) } }, error = draft.visibleError("name"), tag = "name")
                AppTextField("Amount", draft.draft.amount, { v -> draft.update("amount") { it.copy(amount = v) } }, error = draft.visibleError("amount"),
                    keyboard = androidx.compose.ui.text.input.KeyboardType.Decimal, tag = "amount")
            } }
        }
        if (restoration != null) restoration.setContent(content) else compose.setContent(content)
    }

    @Test fun draftRules() {
        val d = FormDraft(Item(), Item(), ::validate)
        assertFalse(d.dirty); assertNull("no message before editing or saving", d.visibleError("name"))
        d.update("amount") { it.copy(amount = "x") }
        assertTrue(d.dirty); assertEquals("Enter a number", d.visibleError("amount")); assertNull(d.visibleError("name"))
        assertFalse(d.attemptSave()); assertEquals("Enter a name", d.visibleError("name"))
        d.update("name") { it.copy(name = "A") }; d.update("amount") { it.copy(amount = "2.5") }
        assertTrue(d.attemptSave()); d.committed()
        assertFalse(d.dirty); assertEquals(Item("A", "2.5"), d.initial)
        d.update { it.copy(name = "B") }; d.discard()
        assertEquals(Item("A", "2.5"), d.draft)
    }

    @Test fun cancelOnACleanFormClosesImmediately() {
        form()
        compose.onNodeWithTag("text-Cancel", useUnmergedTree = true).performClick()
        assertEquals(1, closed)
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    @Test fun cancelOnADirtyFormAsksAndKeepEditingKeepsTheDraft() {
        form()
        compose.onNodeWithTag("name").performTextInput("Spectra")
        compose.onNodeWithTag("text-Cancel", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Discard changes?").assertExists()
        compose.onNodeWithTag("secondary-Keep editing", useUnmergedTree = true).performClick()
        assertEquals(0, closed)
        compose.onNodeWithTag("name").assertTextContains("Spectra")
        compose.onNodeWithTag("text-Cancel", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("destructive-Discard", useUnmergedTree = true).performClick()
        assertEquals(1, closed); assertEquals(0, saves)
    }

    @Test fun invalidSaveShowsMessagesAndDoesNotSave() {
        form()
        compose.onNodeWithTag("primary-Save", useUnmergedTree = true).performClick()
        assertEquals(0, saves)
        compose.onNodeWithText("Enter a name").assertExists()
        compose.onNodeWithTag("primary-Save", useUnmergedTree = true).assertIsEnabled()
    }

    @Test fun validSaveRunsOnceEvenWhenTappedRepeatedly() {
        form()
        compose.onNodeWithTag("name").performTextInput("Spectra")
        compose.onNodeWithTag("amount").performTextInput("5")
        repeat(3) { runCatching { compose.onNodeWithTag("primary-Save", useUnmergedTree = true).performClick() } }
        assertEquals(1, saves); assertEquals(Item("Spectra", "5"), lastSaved)
        compose.onNodeWithTag("primary-Save", useUnmergedTree = true).assertIsNotEnabled()
    }

    @Test fun draftSurvivesActivityAndProcessRecreation() {
        val restoration = StateRestorationTester(compose)
        form(restoration = restoration)
        compose.onNodeWithTag("name").performTextInput("Medela")
        compose.onNodeWithTag("amount").performTextInput("abc")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("name").assertTextContains("Medela")
        // The "edited" state is restored too, so the field message reappears without a save attempt.
        compose.onNodeWithText("Enter a number").assertExists()
        compose.onNodeWithTag("amount").performTextReplacement("4")
        compose.onNodeWithTag("text-Cancel", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Discard changes?").assertExists()
    }
}
