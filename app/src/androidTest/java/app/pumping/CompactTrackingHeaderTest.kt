package app.pumping

import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.pumping.data.Settings
import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatus
import app.pumping.ui.CompactSyncControls
import app.pumping.ui.TrackingHeaderRow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CompactTrackingHeaderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun conflictActionsRemainAvailableAtLargeFontScaleAndUseTheApprovedCount() {
        val count = mutableIntStateOf(0)
        var clickCount = 0
        compose.activityRule.scenario.onActivity { activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= 27) {
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
        }
        compose.setContent {
            val normal = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(normal.density, 1.6f)) {
                MaterialTheme {
                    Box(Modifier.width(300.dp)) {
                        TrackingHeaderRow("Last feed") {
                            CompactSyncControls(
                                TrackingSyncStatus(enabled = true, pairing = SyncPairing.PAIRED, transferring = true),
                                true, count.intValue, 0L, Settings(), {}, { clickCount++ },
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Last feed").assertIsDisplayed()
        compose.onNodeWithText("Syncing").assertIsDisplayed()
        compose.onNodeWithTag("sync-conflict-banner").assertDoesNotExist()
        compose.runOnIdle { count.intValue = 1 }
        compose.onNodeWithContentDescription("1 unresolved conflict").assertIsDisplayed().performClick()
        compose.onNodeWithText("1", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { count.intValue = 3 }
        compose.onNodeWithContentDescription("3 unresolved conflicts").assertIsDisplayed().performClick()
        compose.onNodeWithText(" 3", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, clickCount) }
    }

    @Test fun unknownPairingWithholdsThePillAndNeverShowsPairDevice() {
        val status = mutableStateOf(TrackingSyncStatus(enabled = true))
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(360.dp)) {
                    TrackingHeaderRow("Last session") {
                        CompactSyncControls(status.value, true, 0, 1_800_000_000_000L, Settings(), {}, {})
                    }
                }
            }
        }
        compose.onNodeWithText("Last session").assertIsDisplayed()
        compose.onNodeWithTag("tracking-sync-status").assertDoesNotExist()
        compose.onNodeWithText("Pair device").assertDoesNotExist()
        compose.runOnIdle { status.value = status.value.copy(pairing = SyncPairing.PAIRED, mutualAt = 1_800_000_000_000L - 1_000) }
        compose.onNodeWithTag("tracking-sync-status").assertIsDisplayed()
        compose.onNodeWithText("Last synced", substring = true).assertIsDisplayed()
        compose.runOnIdle { status.value = TrackingSyncStatus(enabled = true, pairing = SyncPairing.ABSENT) }
        compose.onNodeWithText("Pair device").assertIsDisplayed()
    }
}
