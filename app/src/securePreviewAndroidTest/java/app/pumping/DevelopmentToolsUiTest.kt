package app.pumping

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.espresso.Espresso.pressBack
import org.junit.Rule
import org.junit.Test

class DevelopmentToolsUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun profileReopensBothDevelopmentActivities() {
        compose.onNodeWithText("Profile").performClick()
        repeat(2) {
            open("Pumping Synthetic Sync", "Synthetic synchronization")
            open("Pumping Transport Lab", "Transport Lab")
        }
    }

    private fun open(label: String, title: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
        compose.onNodeWithText(label).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(title).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        pressBack()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Development tools").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }
}
