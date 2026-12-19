package app.pumping

import android.os.Build
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Followup 16 CP4, updated for followup 17 CP8: Settings → Synchronization shows the real synchronization screen as a
 * Settings page (the runtime's own composable, inside the app's activity), and Back returns to Settings. Opt-in (`-e syncRoute 1`) and only on disposable test phones: the activity opens the
 * installation's synchronization stores, so it never runs on a device with owner data (the Tab S6). It also checks the
 * CP5 presentation: Danger zone, confirmation and Cancel keeping the identity; Remote disclosure Cancel keeping sync off.
 * It changes no synchronization setting and contacts no relay.
 */
class SettingsSyncRouteDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before fun disposablePhonesOnly() {
        assumeTrue(BuildConfig.TRACKING_SYNC && InstrumentationRegistry.getArguments().getString("syncRoute") == "1")
        assumeFalse("never on the owner's tablet", Build.MODEL.startsWith("SM-T"))
        // Only with synchronization off and no Remote authorization: opening the screen then starts no transport and
        // pressing "Enable" can only show the disclosure, so the test can never reach a relay.
        val runtime = app.pumping.sync.preview.TrackingSyncRuntime.get(InstrumentationRegistry.getInstrumentation().targetContext)
        assumeFalse("synchronization already enabled on this installation", runtime.options.value.enabled)
        assumeFalse("Remote already authorized on this installation", runtime.hasRemoteAuthorization(runtime.options.value.relayOrigin))
    }

    private fun resumed(): String? {
        var name: String? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            name = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()?.javaClass?.name
        }
        return name
    }

    private var shots = 0
    private fun shot(name: String) {
        compose.waitForIdle(); Thread.sleep(300)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val dir = java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "lab-shots").apply { mkdirs() }
        val prefix = InstrumentationRegistry.getArguments().getString("labShot") ?: "sync"
        java.io.File(dir, "$prefix-${"%02d".format(++shots)}-$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun settingsShowsTheRealSynchronizationScreenAndBackReturns() {
        compose.onNodeWithTag("settings-entry").performClick()
        compose.onNodeWithTag("settings-sync").performScrollTo().performClick()
        assertEquals("hosted in the app's activity", MainActivity::class.java.name, resumed())
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("sync-status-card", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() ||
            compose.onAllNodesWithTag("device-name", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        shot("sync-top")
        // CP5 presentation: consequential actions in a Danger zone, each confirmed; Cancel changes nothing.
        val runtime = app.pumping.sync.preview.TrackingSyncRuntime.get(InstrumentationRegistry.getInstrumentation().targetContext)
        compose.onNodeWithText("Advanced").performScrollTo().performClick()
        // An installation that never enabled synchronization has no identity yet: the Reset row is then hidden.
        runCatching { compose.waitUntil(5_000) { runtime.fingerprint.value != null } }
        val identity = runtime.fingerprint.value
        compose.onNodeWithTag("relay-server", useUnmergedTree = true).performScrollTo(); shot("sync-advanced")
        if (identity != null) {
            compose.onNodeWithText("Reset synchronization identity").performScrollTo(); shot("sync-danger-zone")
            compose.onNodeWithText("Reset synchronization identity").performClick()
            compose.onNodeWithTag("sync-reset-identity").assertExists(); shot("sync-reset-dialog")
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithTag("sync-reset-identity").assertDoesNotExist()
            assertEquals("Cancel keeps the identity", identity, runtime.fingerprint.value)
        } else {
            assertEquals("no identity, no Reset row", 0,
                compose.onAllNodesWithText("Reset synchronization identity").fetchSemanticsNodes().size)
            compose.onNodeWithTag("danger-zone", useUnmergedTree = true).let { runCatching { it.performScrollTo() } }; shot("sync-advanced-end")
        }
        compose.onNodeWithText("Enable synchronization and pair").performScrollTo()
        if (compose.onAllNodesWithText("Uses the relay server set in Advanced", substring = true).fetchSemanticsNodes().isEmpty())
            compose.onNodeWithContentDescription("Remote synchronization").performClick()
        compose.onNodeWithText("Enable synchronization and pair").performScrollTo().performClick()
        compose.onNodeWithTag("remote-authorization").assertExists(); shot("sync-remote-disclosure")
        // The disclosure scrolls (landscape, large text): bring Cancel into view first.
        compose.onNodeWithText("Cancel").let { runCatching { it.performScrollTo() }; it.performClick() } // scrolls only when it overflows
        assertEquals("Cancel leaves synchronization off", false, runtime.options.value.enabled)
        // Back must reach the page, not the closing dialog; on one pane it returns to the Settings list.
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("remote-authorization").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        val twoPane = compose.onAllNodesWithTag("list-detail-two-pane").fetchSemanticsNodes().isNotEmpty()
        if (!twoPane) {
            Espresso.pressBack()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("settings-sync").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("settings").assertExists()
        }
        assertEquals(MainActivity::class.java.name, resumed())
    }
}
