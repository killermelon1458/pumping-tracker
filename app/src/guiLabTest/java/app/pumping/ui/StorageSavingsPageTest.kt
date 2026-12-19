package app.pumping.ui

import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.pumping.data.Settings
import app.pumping.ui.shell.AppShell
import app.pumping.ui.shell.AppearanceChoice
import app.pumping.ui.shell.AppearanceController
import app.pumping.ui.shell.ShellDestination
import app.pumping.ui.shell.rememberShellState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Followup 17 CP4: Storage durations and Savings assumptions as shared adaptive pages, with the former sheets' fields,
 * accepted values and writes (the app's writes are [storageActions] and [savingsActions], unchanged keys).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1138dp-h712dp")
class StorageSavingsPageTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val storage = mutableListOf<StorageDurations>()
    private val savings = mutableListOf<java.math.BigDecimal>()

    private fun settings(s: Settings = Settings()) {
        val run: (suspend () -> Unit) -> Unit = { block -> runBlocking { block() } }
        val hooks = PumpingSettingsHooks(
            storagePage = { close -> StoragePage(FormActions(run) { storage += it }, s, close) },
            savingsPage = { close -> SavingsPage(FormActions(run) { savings += it }, s, close) },
        )
        compose.setContent {
            val state = rememberShellState("only")
            AppShell(PUMPING_IDENTITY, listOf(ShellDestination("only", "Only", { Icon(Icons.Outlined.Star, "Only") }) { scope ->
                Text("content"); scope.SettingsAction()
            }), state, AppearanceController(AppearanceChoice(), {}, {}, {}), pumpingSettingsSections(s, hooks))
        }
        compose.onNodeWithTag("settings-entry").performClick()
    }

    private fun type(tag: String, text: String) {
        compose.onNodeWithTag(tag).performScrollTo().performTextClearance(); compose.onNodeWithTag(tag).performTextInput(text)
    }

    @Test fun acceptedValuesMatchTheFormerSheets() {
        assertEquals(1, storageDays("1")); assertEquals(3650, storageDays("3650")); assertEquals(7, storageDays(" 7 "))
        listOf("0", "3651", "-2", "1.5", "", "abc").forEach { assertNull(it, storageDays(it)) }
        assertEquals(java.math.BigDecimal("0"), savingsRate("0")); assertEquals(java.math.BigDecimal("12.75"), savingsRate("12.75"))
        assertEquals(java.math.BigDecimal("1000000"), savingsRate("1000000"))
        listOf("-0.01", "1000000.01", "", "x").forEach { assertNull(it, savingsRate(it)) }
    }

    @Test fun storageSavesTheSameValuesBesideTheList() {
        settings(Settings(fridgeDays = 4, freezerDays = 180, deepDays = 365, expiryAlerts = false))
        compose.onNodeWithTag("settings-storage").performClick()
        compose.onNodeWithTag("settings-storage").assertExists() // the list stays beside the page on a wide window
        compose.onNodeWithTag("storage-back").assertExists()
        compose.onNodeWithText("Used when the Deep freezer location is on (Settings → Stash).").assertExists()
        type("storage-fridge", "0")
        compose.onNodeWithTag("storage-save").performScrollTo().performClick()
        compose.onNodeWithText("Enter whole days from 1 to 3650").assertExists()
        assertTrue(storage.isEmpty())
        type("storage-fridge", "5"); type("storage-deep", "400")
        compose.onNodeWithTag("switch-Expiry alerts").performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithTag("storage-save").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(StorageDurations(5, 180, 400, true)), storage)
        compose.onNodeWithTag("storage-back").assertDoesNotExist()
    }

    @Test fun dirtyStorageAsksBeforeLeaving() {
        settings()
        compose.onNodeWithTag("settings-storage").performClick()
        type("storage-freezer", "200")
        compose.onNodeWithTag("storage-back").performClick()
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithTag("storage-freezer").assertExists()
        compose.onNodeWithTag("settings-savings").performScrollTo().performClick() // choosing another row is also guarded
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithTag("savings-rate").assertExists()
        assertTrue(storage.isEmpty())
    }

    @Test fun savingsSavesThePlainRate() {
        settings(Settings(savingsPerLiter = "10"))
        compose.onNodeWithTag("settings-savings").performScrollTo().performClick()
        type("savings-rate", "-1")
        compose.onNodeWithTag("savings-save").performClick()
        compose.onNodeWithText("Enter a cost from 0 to 1,000,000").assertExists()
        type("savings-rate", "12.50")
        compose.onNodeWithTag("savings-save").performClick()
        compose.waitForIdle()
        assertEquals(listOf(java.math.BigDecimal("12.50")), savings)
        assertEquals("12.50", savings.single().toPlainString())
    }
}
