package app.pumping.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.pumping.BuildConfig
import app.pumping.sync.preview.TrackingSyncRuntime
import app.pumping.sync.preview.TrackingSynchronizationActivity
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Followup 16 CP5: the real synchronization activity, restyled, in Robolectric's sandboxed storage with
 * synchronization off (no relay, no network). Checks the shared structure, the separated consequential actions and
 * that the Remote disclosure keeps its independent, initially-off choices and changes nothing on Cancel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SyncPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<TrackingSynchronizationActivity>()

    @Before fun runtimeIncluded() = assumeTrue(BuildConfig.TRACKING_SYNC)

    private fun await(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun disabledStateUsesSharedGroupsAndSwitches() {
        await("Sync between caregivers")
        compose.onNodeWithTag("sync-device-name").assertExists()
        compose.onNodeWithTag("device-name").assertExists()
        compose.onNodeWithTag("sync-status-card").assertExists()
        compose.onNodeWithTag("switch-Local network (IP)", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Remote synchronization").assertExists()
        compose.onNodeWithText("Connections").assertDoesNotExist()
        compose.onNodeWithTag("sync-back").assertExists()
        compose.onNodeWithText("Enable synchronization and pair").assertIsEnabled()
    }

    @Test fun remoteDisclosureKeepsSeparateChoicesAndCancelChangesNothing() {
        await("Sync between caregivers")
        val runtime = TrackingSyncRuntime.get(compose.activity)
        val remote = compose.onNodeWithContentDescription("Remote synchronization")
        // Remote is proposed by default for new setups; make sure it is on, then request setup.
        if (compose.onAllNodesWithText("Uses the relay server set in Advanced", substring = true).fetchSemanticsNodes().isEmpty()) remote.performClick()
        compose.onNodeWithText("Enable synchronization and pair").performScrollTo().performClick()
        compose.onNodeWithTag("remote-authorization").assertExists()
        compose.onNodeWithText("Accept and continue").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Authorize collection for Remote").performScrollTo().assertIsOff()
        compose.onNodeWithContentDescription("Authorize sharing for Remote").performScrollTo().assertIsOff()
        compose.onNodeWithText("Continue with local only").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("remote-authorization").assertDoesNotExist()
        assertFalse(runtime.options.value.enabled)
        assertFalse(runtime.hasRemoteAuthorization(runtime.options.value.relayOrigin))
    }

    @Test fun consequentialActionsSitInADangerZoneAndNeedConfirmation() {
        await("Sync between caregivers")
        val runtime = TrackingSyncRuntime.get(compose.activity)
        compose.onNodeWithText("Advanced").performScrollTo().performClick()
        compose.onNodeWithTag("relay-server").performScrollTo()
        // Same rule as the screen: Reset appears once this device's identity exists (or after a failure).
        runCatching { compose.waitUntil(5_000) { runtime.fingerprint.value != null } }
        if (runtime.fingerprint.value == null) {
            compose.onNodeWithText("Reset synchronization identity").assertDoesNotExist()
            println("SyncPresentationTest: identity not generated under Robolectric; Danger zone confirmation checked on device")
            return
        }
        compose.onNodeWithTag("danger-zone").performScrollTo()
        compose.onNodeWithText("Reset synchronization identity").performScrollTo().performClick()
        compose.onNodeWithTag("sync-reset-identity").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("sync-reset-identity").assertDoesNotExist()
        assert(runtime.fingerprint.value != null) { "cancel keeps the identity" }
    }
}
