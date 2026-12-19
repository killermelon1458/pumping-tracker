package app.pumping.ui

import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.pumping.data.Settings
import app.pumping.sync.SharedJourney
import app.pumping.ui.shell.AppShell
import app.pumping.ui.shell.AppearanceChoice
import app.pumping.ui.shell.AppearanceController
import app.pumping.ui.shell.ShellDestination
import app.pumping.ui.shell.rememberShellState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Fake of the synchronization runtime's device-name handler: the runtime's validation, an in-memory saved value. */
class FakeDeviceName(initial: String = "") : SyncDeviceNameSource {
    val saved = MutableStateFlow(initial)
    val writes = mutableListOf<String>()
    override val name = saved
    override val current get() = saved.value
    override fun clean(raw: String) = raw.trim().take(48).filterNot(Char::isISOControl)
    override suspend fun save(name: String) { writes += name; saved.value = clean(name) }
    override fun saveDetached(name: String) = runBlocking { save(name) }
}

/**
 * Followup 17 CP2: Profile at the top of Settings; Journey & goal rebuilt on the shared form contract with the same
 * values, defaults, validation and save; the synchronization device name shared with Synchronization.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1138dp-h712dp")
class ProfilePageTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val saved = mutableListOf<SharedJourney>()

    private fun settings(s: Settings = Settings(), device: SyncDeviceNameSource? = FakeDeviceName("Tablet")) {
        val hooks = PumpingSettingsHooks(profilePage = { onBack ->
            ProfilePage(JourneyActions({ block -> runBlocking { block() } }) { saved += it }, s, device, onBack)
        })
        compose.setContent {
            val state = rememberShellState("only")
            AppShell(PUMPING_IDENTITY, listOf(ShellDestination("only", "Only", { Icon(Icons.Outlined.Star, "Only") }) { scope ->
                Text("content"); scope.SettingsAction()
            }), state, AppearanceController(AppearanceChoice(), {}, {}, {}), pumpingSettingsSections(s, hooks),
                leadSettings = pumpingLeadSections(s, hooks))
        }
        compose.onNodeWithTag("settings-entry").performClick()
    }

    private fun type(tag: String, text: String) { compose.onNodeWithTag(tag).performTextClearance(); compose.onNodeWithTag(tag).performTextInput(text) }

    @Test fun profileIsTheFirstRowAboveAppearance() {
        settings()
        val profile = compose.onNodeWithTag("settings-profile").getBoundsInRoot().top
        val appearance = compose.onNodeWithTag("settings-appearance").getBoundsInRoot().top
        assertTrue("Profile ($profile) above Appearance ($appearance)", profile < appearance)
    }

    @Test fun journeyEditsBesideTheListWithTheSameValidationAndSave() {
        settings(Settings(child = "Synthetic", goalStart = "2026-01-01", goalEnd = "2026-06-01"))
        compose.onNodeWithTag("settings-profile").performClick()
        compose.onNodeWithText("Start 2026-01-01 · Goal 2026-06-01").assertExists()
        compose.onNodeWithTag("profile-journey").performClick()
        compose.onNodeWithTag("list-pane").assertExists() // nested detail beside the list, not a third pane
        compose.onNodeWithTag("journey-back").assertExists() // top-left Back to Profile
        type("journey-end", "2025-12-31")
        compose.onNodeWithTag("journey-save").performScrollTo().performClick()
        compose.onNodeWithText("The goal date must be after the start date").assertExists()
        type("journey-end", "June")
        compose.onNodeWithText("Enter a date as YYYY-MM-DD").assertExists()
        assertEquals(emptyList<SharedJourney>(), saved)
        type("journey-name", " Synthetic two ")
        type("journey-end", "2026-07-01")
        compose.onNodeWithTag("journey-save").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(SharedJourney(name = " Synthetic two ", start = "2026-01-01", end = "2026-07-01")), saved)
        compose.onNodeWithTag("profile-journey").assertExists() // saved: back on Profile
    }

    @Test fun emptyStartDefaultsToTodayAndDirtyBackAsksToDiscard() {
        settings(Settings())
        compose.onNodeWithTag("settings-profile").performClick()
        compose.onNodeWithTag("profile-journey").performClick()
        compose.onNodeWithText(java.time.LocalDate.now().toString()).assertExists()
        type("journey-name", "Draft")
        compose.onNodeWithTag("journey-back").performClick()
        compose.onNodeWithTag("settings-discard").assertExists()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithTag("profile-journey").assertExists()
        assertEquals(emptyList<SharedJourney>(), saved)
    }

    @Test fun deviceNameIsTheSynchronizationSettingSavedAutomatically() {
        val device = FakeDeviceName("Tablet")
        settings(device = device)
        compose.onNodeWithTag("settings-profile").performClick()
        compose.onNodeWithText("Tablet").assertExists()
        type("profile-device-name", "  Kitchen tablet  ")
        compose.mainClock.advanceTimeBy(DEVICE_NAME_SAVE_DELAY_MS + 200)
        compose.waitForIdle()
        assertEquals("Kitchen tablet", device.saved.value) // the runtime's validation
        compose.onNodeWithText("Shown on the paired device. Saved automatically.").assertExists()
    }

    @Test fun withoutTheSynchronizationRuntimeTheDeviceNameIsExplained() {
        settings(device = null)
        compose.onNodeWithTag("settings-profile").performClick()
        compose.onNodeWithText("Only in builds with synchronization").assertExists()
        compose.onNodeWithTag("profile-device-name").assertDoesNotExist()
    }
}
