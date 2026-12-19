package app.pumping

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Followup 17 CP9: every production Settings route and nested detail on a real device, at the orientation and font
 * scale the caller sets (adb). Two panes: each page appears beside the list. One pane: each page has a top-left Back,
 * and system Back returns to the list. Synthetic runner (in-memory records and preferences); opens pages only, saves
 * nothing. Synchronization is skipped on the owner's tablet (it opens the installation's synchronization stores), and
 * so are screenshots of values the runtime owns there (the device name on Profile).
 */
class AdaptiveSettingsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val prefix = InstrumentationRegistry.getArguments().getString("labShot") ?: "adaptive"
    private val ownerTablet = Build.MODEL.startsWith("SM-T")
    private var shots = 0

    private fun node(tag: String): SemanticsNodeInteraction = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun exists(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun await(tag: String) = compose.waitUntil(10_000) { exists(tag) }
    private fun tap(tag: String) { runCatching { node(tag).performScrollTo() }; node(tag).performClick(); compose.waitForIdle() }
    private fun back() { androidx.test.espresso.Espresso.pressBack(); compose.waitForIdle() }

    private fun shot(name: String) {
        compose.waitForIdle(); Thread.sleep(300)
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "lab-shots").apply { mkdirs() }
        File(dir, "$prefix-${"%02d".format(++shots)}-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The Back is at the top left of its pane: the window on one pane, the detail pane beside the list. */
    private fun topLeft(tag: String) {
        val b = node(tag).assertIsDisplayed().getBoundsInRoot()
        val pane = if (exists("detail-pane") && !exists("settings-whole-page")) node("detail-pane").getBoundsInRoot() else null
        val left = b.left - (pane?.left ?: androidx.compose.ui.unit.Dp(0f))
        val top = b.top - (pane?.top ?: androidx.compose.ui.unit.Dp(0f))
        assertTrue("$tag at the top left of its pane: $b in $pane", left.value < 80 && top.value < 140)
    }

    private val twoPane get() = exists("list-detail-two-pane")

    /** Opens a row; on one pane checks the top-left Back ([backTag]) and returns with system Back. */
    private fun route(row: String, content: String, backTag: String?, nested: (() -> Unit)? = null) {
        tap("settings-$row"); await(content)
        shot(row)
        if (twoPane) node("list-pane").assertIsDisplayed()
        else if (backTag != null) topLeft(backTag)
        nested?.invoke()
        if (!twoPane) { back(); awaitOrShot("settings-$row", "after-back-$row") }
    }

    /** Waits for [tag]; on timeout saves a diagnostic screenshot first. */
    private fun awaitOrShot(tag: String, name: String) {
        runCatching { await(tag) }.onFailure { shot("FAIL-$name"); throw it }
    }

    @Test fun everySettingsRouteFollowsTheAdaptiveStandard() {
        tap("settings-entry"); await("settings"); shot("settings")
        route("profile", "profile-journey", "profile-back") {
            if (ownerTablet) return@route
            tap("profile-journey"); await("journey-back"); topLeft("journey-back"); shot("profile-journey")
            tap("journey-back"); await("profile-journey")
        }
        route("units", "units-back".takeIf { !twoPane } ?: "settings-units", "units-back")
        route("reminders", "hosted-reminderSettings", null)
        route("feeding-reminders", "hosted-feedingReminder", null)
        route("storage", "storage-save", "storage-back")
        route("pumps", "pump-add", "pumps-back") {
            tap("pump-add"); await("pump-editor-back"); topLeft("pump-editor-back"); shot("pump-editor")
            tap("pump-editor-back"); await("pump-add")
        }
        route("formulas", "formula-add", "formulas-back") {
            tap("formula-add"); await("formula-editor-back"); topLeft("formula-editor-back"); shot("formula-editor")
            tap("formula-editor-back"); await("formula-add")
        }
        route("parts", "hosted-parts", null)
        route("savings", "savings-save", "savings-back")
        if (!ownerTablet && BuildConfig.TRACKING_SYNC) route("sync", "sync-status-card", "sync-back")
        route("sync-review", "sync-conflicts", "conflicts-back")
        route("backup", "backup-import", "backup-back")
        route("diagnostics", "diagnostics-back".takeIf { !twoPane } ?: "settings-diagnostics", "diagnostics-back")
        route("privacy", "about-back".takeIf { !twoPane } ?: "settings-privacy", "about-back")
        // Terms & Privacy: wide windows give the page both panes (chooser | document); compact is chooser → reader.
        tap("settings-legal"); await("legal-doc-TERMS")
        topLeft("legal-back")
        if (exists("settings-whole-page")) {
            node("legal-body").assertIsDisplayed(); shot("legal-wide-terms")
            tap("legal-doc-PRIVACY"); shot("legal-wide-privacy")
            tap("legal-doc-HEALTH"); shot("legal-wide-health")
            tap("legal-back"); await("settings-legal")
        } else {
            shot("legal-chooser")
            tap("legal-doc-PRIVACY"); await("legal-reader-back"); topLeft("legal-reader-back"); node("legal-download").assertIsDisplayed()
            shot("legal-reader")
            back(); await("legal-doc-PRIVACY")
            back(); await("settings-legal")
        }
        shot("settings-end")
        tap("settings-back")
        await("tab-pump")
    }
}
