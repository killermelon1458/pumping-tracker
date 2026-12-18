package app.pumping.ui

import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.pumping.BuildConfig
import app.pumping.data.Settings
import app.pumping.ui.shell.AppShell
import app.pumping.ui.shell.AppearanceChoice
import app.pumping.ui.shell.AppearanceController
import app.pumping.ui.shell.ShellDestination
import app.pumping.ui.shell.rememberShellState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Followup 16: features reachable from Settings use the same handlers as Profile (OG Profile). Settings duplicates
 * access only: no second store, controller or activity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsRouteParityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val opened = mutableListOf<String>()
    private var activityStarts = 0

    private fun settings(sync: SettingsSyncRows) {
        compose.setContent {
            val state = rememberShellState("only")
            AppShell(PUMPING_IDENTITY, listOf(ShellDestination("only", "Only", { Icon(Icons.Outlined.Star, "Only") }) { scope ->
                Text("content"); scope.SettingsAction()
            }), state, AppearanceController(AppearanceChoice(), {}, {}, {}),
                pumpingSettingsSections(Settings(), { opened += it }, {}, null, sync))
        }
        compose.onNodeWithTag("settings-entry").performClick()
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test fun synchronizationRowsOpenTheSameActivityAndReviewSheet() {
        settings(SettingsSyncRows(true, "Sync off", 2) { activityStarts++ })
        tap("settings-sync")
        assertEquals(1, activityStarts)
        tap("settings-sync-review")
        assertEquals(listOf("sync"), opened)
    }

    @Test fun withoutTheRuntimeOnlyConflictReviewIsOffered() {
        settings(SettingsSyncRows(false, null, 0) { activityStarts++ })
        compose.onNodeWithTag("settings-sync").assertDoesNotExist()
        tap("settings-sync-review")
        assertEquals(listOf("sync"), opened)
        assertEquals(0, activityStarts)
    }

    /** Both routes build the intent with the one function, and in this build it resolves to the declared activity. */
    @Test fun bothRoutesUseOneIntentThatResolvesToTheSynchronizationActivity() {
        val context = compose.activity
        val intent = trackingSyncIntent(context)
        assertEquals("app.pumping.sync.preview.TrackingSynchronizationActivity", intent.component?.className)
        if (BuildConfig.TRACKING_SYNC) assertNotNull(context.packageManager.resolveActivity(intent, 0))
        val ui = listOf(File("src/main/java/app/pumping/ui"), File("app/src/main/java/app/pumping/ui")).first { it.isDirectory }
        val profile = File(ui, "ProfileScreen.kt").readText()
        val root = File(ui, "Root.kt").readText()
        assertTrue(profile.contains("startActivity(trackingSyncIntent(context))") && profile.contains("open(\"sync\")"))
        assertTrue(root.contains("SettingsSyncRows(BuildConfig.TRACKING_SYNC") && root.contains("startActivity(trackingSyncIntent(context))"))
        assertEquals("no second synchronization activity", 1, Regex("TrackingSynchronizationActivity").findAll(root).count())
    }
}
