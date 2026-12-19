package app.pumping.ui

import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import app.pumping.BuildConfig
import app.pumping.PumpViewModel
import app.pumping.data.Settings
import app.pumping.sync.preview.PairingUiState
import app.pumping.sync.preview.TrackingSyncRuntime
import app.pumping.ui.shell.AppShell
import app.pumping.ui.shell.AppearanceChoice
import app.pumping.ui.shell.AppearanceController
import app.pumping.ui.shell.ShellDestination
import app.pumping.ui.shell.ShellState
import app.pumping.ui.shell.rememberShellState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Followup 17 CP8: Settings → Synchronization is the runtime's real screen hosted as a Settings page (detail pane
 * beside the list on wide windows; top-left Back on one pane), and Conflict review is a Settings page with a top-left
 * Back. Synchronization stays off (Robolectric sandbox: no relay, no network).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1138dp-h712dp")
class SyncSettingsHostingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var shell: ShellState

    @Before fun runtimeIncluded() = assumeTrue(BuildConfig.TRACKING_SYNC)

    private fun settings(page: String) {
        val source = syncSettingsPageSource(compose.activity)!!
        val vm = PumpViewModel(compose.activity.application)
        compose.setContent {
            val state = rememberShellState("only").also { shell = it }
            val rows = SettingsSyncRows(true, "Sync off", 0, openActivity = { error("the activity is not used") },
                page = { onBack -> source.Page(onBack) { !(state.settingsOpen && state.settingsPage == "sync") } },
                reviewPage = { onBack -> SyncReviewScreen(vm, Settings(), onBack ?: {}, null, onBack = onBack, ownBack = false) { _, _, _ -> } })
            AppShell(PUMPING_IDENTITY, listOf(ShellDestination("only", "Only", { Icon(Icons.Outlined.Star, "Only") }) { scope ->
                Text("content"); scope.SettingsAction()
            }), state, AppearanceController(AppearanceChoice(), {}, {}, {}),
                pumpingSettingsSections(Settings(), PumpingSettingsHooks(sync = rows)))
        }
        compose.onNodeWithTag("settings-entry").performClick()
        compose.onNodeWithTag("settings-$page").performScrollTo().performClick()
    }

    private fun await(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun back() { compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }
    private fun pairing() = ViewModelProvider(compose.activity)["settings-synchronization", PairingUiState::class.java]

    @Test fun wideWindowsShowTheRealScreenBesideTheSettingsList() {
        settings("sync")
        await("Sync between caregivers")
        compose.onNodeWithTag("list-pane").assertExists()
        compose.onNodeWithTag("sync-status-card").assertExists()
        compose.onNodeWithTag("sync-back").assertDoesNotExist() // the list is beside it
        val list = compose.onNodeWithTag("settings-sync").getBoundsInRoot()
        val card = compose.onNodeWithTag("sync-status-card").getBoundsInRoot()
        assertTrue("screen right of the list", list.right <= card.left)
        assertFalse("opening the page enables nothing", TrackingSyncRuntime.get(compose.activity).options.value.enabled)
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun compactHasTopLeftBackToTheSettingsList() {
        settings("sync")
        await("Sync between caregivers")
        val b = compose.onNodeWithTag("sync-back").getBoundsInRoot()
        assertTrue(b.left.value < 60 && b.top.value < 80)
        compose.onNodeWithTag("sync-back").performClick()
        compose.onNodeWithTag("settings-sync").assertExists()
        assertEquals(null, shell.settingsPage)
    }

    @Test fun leavingThePageStartsTheNextVisitFresh() {
        settings("sync")
        await("Sync between caregivers")
        compose.runOnUiThread { pairing().qrInstruction = "marker" }
        compose.onNodeWithTag("settings-sync").performClick() // re-choosing the shown page keeps it
        assertEquals("marker", pairing().qrInstruction)
        compose.onNodeWithTag("settings-sync-review").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("left by the user: fresh state, as a new activity had", "", pairing().qrInstruction)
    }

    @Test fun conflictReviewIsAPageBesideTheList() {
        settings("sync-review")
        compose.onNodeWithTag("hosted-sync-review").assertDoesNotExist() // a page of its own, not a legacy sheet host
        compose.onNodeWithTag("sync-conflicts").assertExists()
        compose.onNodeWithTag("list-pane").assertExists()
        compose.onNodeWithTag("conflicts-back").assertDoesNotExist()
        compose.onNodeWithText("No unresolved conflicts").assertExists()
        back() // two panes: Back closes Settings, as for every page
        assertFalse(shell.settingsOpen)
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun compactConflictReviewHasTopLeftBack() {
        settings("sync-review")
        val b = compose.onNodeWithTag("conflicts-back").getBoundsInRoot()
        assertTrue(b.left.value < 60 && b.top.value < 80)
        compose.onNodeWithText("Back").assertDoesNotExist() // the former top-right text button
        compose.onNodeWithTag("conflicts-back").performClick()
        compose.onNodeWithTag("settings-sync-review").assertExists()
    }

    /** The hosted screen is the activity's own composable; the activity keeps the startup prompt and consent mode. */
    @Test fun oneScreenImplementationAndUnchangedActivityModes() {
        val dir = listOf(File("src/syncRuntime/java/app/pumping/sync/preview"), File("app/src/syncRuntime/java/app/pumping/sync/preview")).first { it.isDirectory }
        val activity = File(dir, "TrackingSynchronizationActivity.kt").readText()
        assertTrue("if (requiredUpdate) RequiredRemoteUpdate(runtime)" in activity)
        assertTrue("else SyncSettingsScreen(runtime, settings, pairing, ::finish)" in activity)
        assertFalse("private fun SyncSettings(" in activity)
        val bridge = File(dir, "SyncSettingsBridge.kt").readText()
        assertTrue("SyncSettingsScreen(runtime, settings, pairing, onBack)" in bridge)
        assertTrue("runtime.setForeground(owner, true)" in bridge && "runtime.setForeground(owner, false)" in bridge)
        assertTrue("pairing.offered?.let(runtime::cancelDisplayedInvitation)" in bridge)
        listOf("configure(", "authorizeRemote", "testConnection", "deleteRelayData").forEach { assertFalse("bridge must not call $it", it in bridge) }
        // Progress is never invented: an indeterminate bar only while the runtime reports a transfer.
        assertTrue("if (status.transferring) androidx.compose.material3.LinearProgressIndicator(" in activity)
        assertFalse("progress =" in activity.substringAfter("if (status.transferring)").substringBefore("syncProgressSummary(status)"))
    }
}
