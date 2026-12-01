package app.pumping

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.pumping.sync.preview.PairingApprovalDialog
import app.pumping.ui.PumpingTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PairingApprovalUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun directScanApprovalAndCancellationInLightAndDark() {
        compose.activityRule.scenario.onActivity { activity ->
            if (Build.VERSION.SDK_INT >= 27) {
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
        }
        val dark = mutableStateOf(false)
        val invitation = mutableStateOf(true)
        val external = mutableStateOf(false)
        val visible = mutableStateOf(true)
        val fingerprint = "a".repeat(64)
        var approved = 0
        var cancelled = 0
        compose.setContent {
            PumpingTheme(dark.value) {
                Surface(Modifier.fillMaxSize()) {
                    if (visible.value) PairingApprovalDialog(invitation.value, fingerprint,
                        onCancel = { cancelled++; visible.value = false },
                        onApprove = { approved++; visible.value = false }, external = external.value)
                }
            }
        }
        compose.onNodeWithText("Approve invitation?").assertIsDisplayed()
        compose.onNodeWithText("I scanned it directly · Approve").assertIsEnabled()
        compose.onNodeWithText("Cancel", substring = false).performClick()
        compose.runOnIdle {
            assertEquals(0, approved)
            assertEquals(1, cancelled)
            dark.value = true
            invitation.value = false
            visible.value = true
        }
        compose.onNodeWithText("Approve response?").assertIsDisplayed()
        compose.onNodeWithText("Show peer fingerprint").performClick()
        compose.onNodeWithText(fingerprint).assertIsDisplayed()
        compose.onNodeWithText("I scanned it directly · Approve").performClick()
        compose.runOnIdle {
            assertEquals(1, approved)
            external.value = true
            visible.value = true
        }
        compose.onNodeWithText("Approve verified device").assertIsNotEnabled()
        compose.onNodeWithText("Independently verified full fingerprint").performTextInput(fingerprint.chunked(4).joinToString(" "))
        compose.onNodeWithText("Approve verified device").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(2, approved) }
    }
}
