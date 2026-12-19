package app.pumping

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo

/*
 * Followup 17 CP3: the Profile tab is retired. Its functions are reached through Settings (the gear in every tab's
 * header). These helpers replace the former "tap Profile, then scroll the lazy list" navigation in workflow tests.
 */

private fun AndroidComposeTestRule<*, out ComponentActivity>.settingsOpen() =
    onAllNodesWithTag("settings", useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

/** Opens Settings from the current tab (no-op when Settings is already open). */
internal fun AndroidComposeTestRule<*, out ComponentActivity>.openSettings() {
    if (!settingsOpen()) onAllNodesWithTag("settings-entry")[0].performClick()
    waitForIdle()
}

/** Opens Settings and the row with this ID (for example "backup", "units", "pumps", "feeding-reminders"). */
internal fun AndroidComposeTestRule<*, out ComponentActivity>.openSettingsRow(row: String) {
    openSettings()
    onNodeWithTag("settings-$row").performScrollTo().performClick()
    waitForIdle()
}

/** Closes Settings with system Back (page → list → closed), returning to the tab it was opened from. */
internal fun AndroidComposeTestRule<*, out ComponentActivity>.closeSettings() {
    repeat(4) {
        if (settingsOpen()) { runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }; waitForIdle() }
    }
}
