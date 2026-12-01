package app.pumping

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.pumping.sync.preview.SecurePreviewActivity
import org.junit.Rule
import org.junit.Test

class UnifiedPreviewUiTest {
    @get:Rule val compose = createAndroidComposeRule<SecurePreviewActivity>()

    @Test fun manualExchangeIsVisibleAndInvalidDataCannotReachApproval() {
        val manual = "Enter pairing data manually"
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(manual).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Fallback host only · port 38493").assertDoesNotExist()
        compose.onNodeWithText(manual).performClick()
        compose.onNodeWithText("Invitation or response").performTextInput("not a pairing card")
        compose.onNodeWithText("Review data").performClick()
        val invalid = "Invalid or unsupported pairing data. Generate a new code in this version."
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(invalid).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Approve verified device").assertDoesNotExist()
        compose.onNodeWithText("Connection options").performScrollTo().performClick()
        compose.onNodeWithText("Fallback host only · port 38493").performScrollTo().assertIsDisplayed()
    }
}
