package app.pumping

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import app.pumping.sync.transport.TransportLabActivity
import org.junit.Rule
import org.junit.Test

class TransportLabWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<TransportLabActivity>()

    @Test fun syntheticProbeAndForegroundReset() {
        compose.onNodeWithText("Host IP and advertise with NSD").performScrollTo().performClick()
        await("IP · listening on 38491")
        compose.onNodeWithTag("transport-host").performScrollTo().performTextInput("127.0.0.1")
        compose.onNodeWithText("Test manual address").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(selfReply).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Drop next host reply").performScrollTo().performClick()
        compose.onNodeWithText("Test manual address").performScrollTo().performClick()
        await("Manual IP · DISCONNECTED")
        compose.onNodeWithText("Test manual address").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(selfReply).fetchSemanticsNodes().size == 2
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        await("Background · listeners and transfers stopped")
        await("Foreground · ready to retry manually")
        compose.onNodeWithText("Copy diagnostic report").performScrollTo().performClick()
        await("Diagnostic report copied")
    }

    private val selfReply = hasText("IP · synthetic reply verified · IPv4 · self", substring = true) and
        !hasText("Latest ·", substring = true)

    private fun await(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
