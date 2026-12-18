package app.pumping

import android.os.Build
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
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
 * Followup 16 CP4: Settings → Synchronization opens the real synchronization activity (the same one Profile opens), and
 * Back returns to Settings. Opt-in (`-e syncRoute 1`) and only on disposable test phones: the activity opens the
 * installation's synchronization stores, so it never runs on a device with owner data (the Tab S6). It changes no
 * synchronization setting and contacts no relay.
 */
class SettingsSyncRouteDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before fun disposablePhonesOnly() {
        assumeTrue(BuildConfig.TRACKING_SYNC && InstrumentationRegistry.getArguments().getString("syncRoute") == "1")
        assumeFalse("never on the owner's tablet", Build.MODEL.startsWith("SM-T"))
    }

    private fun resumed(): String? {
        var name: String? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            name = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()?.javaClass?.name
        }
        return name
    }

    @Test fun settingsOpensTheRealSynchronizationActivityAndBackReturns() {
        compose.onNodeWithTag("settings-entry").performClick()
        compose.onNodeWithTag("settings-sync").performScrollTo().performClick()
        compose.waitUntil(10_000) { resumed() == "app.pumping.sync.preview.TrackingSynchronizationActivity" }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("sync-status-card", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() ||
            compose.onAllNodesWithTag("device-name", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        Espresso.pressBack()
        compose.waitUntil(10_000) { resumed() == MainActivity::class.java.name }
        compose.onNodeWithTag("settings").assertExists()
        assertEquals(MainActivity::class.java.name, resumed())
    }
}
