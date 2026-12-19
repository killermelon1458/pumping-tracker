package app.pumping

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso.pressBack
import org.junit.Rule
import org.junit.Test

class DevelopmentToolsUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    /** The Profile tab is retired (followup 17): the development activities are rows in Settings → Development. */
    @Test fun settingsReopensBothDevelopmentActivities() {
        compose.openSettings()
        repeat(2) {
            open("settings-dev-pumping-synthetic-sync", "Synthetic synchronization")
            open("settings-dev-pumping-transport-lab", "Transport Lab")
        }
    }

    private fun open(row: String, title: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(row).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        compose.onNodeWithTag(row).performScrollTo().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(title).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        pressBack()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(row).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }
}
