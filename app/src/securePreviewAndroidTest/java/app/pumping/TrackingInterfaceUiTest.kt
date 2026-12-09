package app.pumping

import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.espresso.Espresso.pressBack
import app.pumping.sync.preview.TrackingSyncRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class TrackingInterfaceUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun profileSetupPreselectsBothRoutesAndAllowsLocalOnlyActivation() {
        assumeTrue(BuildConfig.TRACKING_SYNC &&
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation() is TrackingQualificationRunner)
        compose.activityRule.scenario.onActivity { activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= 27) {
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
        }
        runBlocking {
            withContext(Dispatchers.Main) {
                val runtime = TrackingSyncRuntime.get(compose.activity)
                if (runtime.options.value.enabled) runtime.configure(runtime.options.value.copy(enabled = false))
            }
        }
        compose.waitUntil(10_000L) {
            compose.onAllNodesWithTag("tab-profile").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithTag("tab-profile").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Synchronization"))
        compose.onNode(hasText("Synchronization") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000L) {
            compose.onAllNodesWithText("Enable synchronization and pair").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithText("Enable synchronization and pair").assertExists()
        compose.onNodeWithContentDescription("Local network (IP)").assertIsOn()
        compose.onNodeWithContentDescription("Remote synchronization").assertIsOn()
        compose.onNodeWithText("Show invitation QR").assertDoesNotExist()
        compose.onNodeWithContentDescription("Remote synchronization").performClick()
        compose.onNodeWithText("Enable synchronization and pair").performClick()
        compose.waitUntil(10_000L) {
            compose.onAllNodes(hasText("Show invitation QR") and isEnabled())
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Show invitation QR"))
        compose.onNodeWithText("Show invitation QR").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(10_000L) {
            compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Pairing QR"))
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithContentDescription("Pairing QR").assertIsDisplayed()
        compose.onNodeWithText("Let the other device scan this code").assertIsDisplayed()
        compose.onAllNodesWithText("Scan response").assertCountEquals(2) // QR screen and the pairing card behind it
        compose.onNodeWithText("Review shared history").assertDoesNotExist()
        pressBack() // closes the focused QR screen; the invitation stays available
        compose.waitUntil(10_000L) {
            compose.onAllNodesWithText("Pairing in progress").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        pressBack()
        compose.waitUntil(10_000L) {
            compose.onAllNodesWithTag("tab-pump").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithTag("tab-pump").performClick()
        compose.onNodeWithTag("tracking-sync-status").assertExists()
        compose.onNodeWithTag("tab-feeding").performClick()
        compose.onNodeWithTag("tracking-sync-status").assertExists()
        runBlocking {
            withContext(Dispatchers.Main) {
                val runtime = TrackingSyncRuntime.get(compose.activity)
                check(!runtime.options.value.remote)
                runtime.configure(runtime.options.value.copy(enabled = false))
            }
        }
    }
}
