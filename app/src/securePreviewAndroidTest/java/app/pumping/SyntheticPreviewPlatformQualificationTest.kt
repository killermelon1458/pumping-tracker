package app.pumping

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.Build
import android.os.PowerManager
import android.view.WindowManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runAndroidComposeUiTest
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.preview.PairingScannerActivity
import app.pumping.sync.preview.SecurePreviewActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.ScanOptions
import com.journeyapps.barcodescanner.camera.CameraSettings
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

class SyntheticPreviewPlatformQualificationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun actualCameraPreviewInPortraitAndLandscape() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("physicalCamera") == "true")
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.CAMERA))
        val intent = ScanOptions().setCaptureActivity(PairingScannerActivity::class.java)
            .setOrientationLocked(false).setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .createScanIntent(context)
        ActivityScenario.launch<PairingScannerActivity>(intent).use { scenario ->
            for ((step, transition) in listOf(
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to Configuration.ORIENTATION_PORTRAIT,
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE to Configuration.ORIENTATION_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to Configuration.ORIENTATION_PORTRAIT,
            ).withIndex()) {
                val (requested, orientation) = transition
                scenario.onActivity {
                    makeTestWindowVisible(it)
                    it.requestedOrientation = requested
                }
                val deadline = SystemClock.elapsedRealtime() + 15_000L
                var active = false
                var observation = ""
                while (!active && SystemClock.elapsedRealtime() < deadline) {
                    scenario.onActivity { activity ->
                        makeTestWindowVisible(activity)
                        val scanner = descendants(activity.window.decorView).filterIsInstance<DecoratedBarcodeView>().single()
                        assertEquals(CameraSettings.FocusMode.CONTINUOUS, scanner.cameraSettings.focusMode)
                        val view = scanner.barcodeView
                        val configuration = activity.resources.configuration.orientation
                        val framing = (view.previewFramingRect?.width() ?: 0) > 0
                        val awake = activity.getSystemService(PowerManager::class.java).isInteractive
                        active = configuration == orientation && view.isPreviewActive && framing && awake
                        observation = "orientation=$configuration preview=${view.isPreviewActive} framed=$framing awake=$awake"
                    }
                    if (!active) SystemClock.sleep(150)
                }
                assertTrue("Scanner step $step expected orientation $orientation, observed $observation", active)
            }
        }
    }

    private fun makeTestWindowVisible(activity: PairingScannerActivity) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 27) {
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun saveSyntheticReportUsingSystemDocumentsPicker() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("physicalExport") == "true")
        val slot = UUID.randomUUID().toString().replace("-", "").take(12)
        val filename = "pumping-qualification-$slot.json"
        val path = "/sdcard/Download/$filename"
        SecurePreviewActivity.instrumentationRelaySlot = slot
        try {
            runAndroidComposeUiTest<SecurePreviewActivity> {
                waitUntil(timeoutMillis = 20_000) { onAllNodesWithText("Ready").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
                onNodeWithText("Export test report").performScrollTo().performClick()
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Save file").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
                onNodeWithText("Save file").performClick()
                val roots = awaitNode { node ->
                    node.contentDescription?.toString() in setOf("Show roots", "Show navigation drawer", "Open navigation drawer")
                }
                tap(roots)
                tap(awaitNode { it.text?.toString() == "Downloads" })
                val edit = awaitNode { it.className == "android.widget.EditText" && it.isEditable }
                assertTrue(edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, filename)
                }))
                awaitNode { it.isEditable && it.text?.toString() == filename }
                tap(awaitNode { it.text?.toString()?.equals("Save", ignoreCase = true) == true && it.isEnabled })
                waitUntil(timeoutMillis = 20_000) {
                    onAllNodesWithText("Test report saved.").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                }
                val report = JSONObject(shell("cat $path"))
                assertEquals("SYNTHETIC_SYNC", report.getString("scope"))
                assertEquals(context.packageManager.getPackageInfo(context.packageName, 0).versionName, report.getString("build"))
                assertTrue(report.has("events"))
                assertTrue(report.has("summary"))
                assertEquals(0, report.getJSONObject("state").getInt("pendingOperations"))
            }
        } finally {
            shell("rm -f $path")
            SecurePreviewActivity.instrumentationRelaySlot = null
        }
    }

    private fun tap(node: AccessibilityNodeInfo) {
        assertTrue(generateSequence(node) { it.parent }.any {
            it.isClickable && it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        })
    }

    private fun awaitNode(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            val found = instrumentation.uiAutomation.rootInActiveWindow?.let(::nodes)?.firstOrNull(match)
            if (found != null) return found
            SystemClock.sleep(200)
        }
        error("Could not locate the expected Android Documents control")
    }

    private fun nodes(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(root)
        for (index in 0 until root.childCount) root.getChild(index)?.let { yieldAll(nodes(it)) }
    }

    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(descendants(root.getChildAt(index)))
    }

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
}
