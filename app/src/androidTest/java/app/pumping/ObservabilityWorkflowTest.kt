package app.pumping

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.observability.LocalObservability.Stream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ObservabilityWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun separateControlsAndManualSafExport() {
        val app = compose.activity.application as SyntheticTestApplication
        app.observability.setVerbose(false)
        app.observability.setAnalytics(true)
        app.observability.clear(Stream.DIAGNOSTICS)
        app.observability.clear(Stream.CONNECTIONS)
        compose.openSettingsRow("diagnostics")
        compose.onNodeWithTag("Debug mode").assertIsOff()
        compose.onNodeWithTag("Collect connection analytics").assertIsOn()
        compose.onNodeWithTag("Debug mode").performClick().assertIsOn()
        compose.onNodeWithTag("Collect connection analytics").performClick()
        compose.waitUntil(10_000) { !app.observability.analytics.value }
        compose.onNodeWithTag("Debug mode").assertIsOn()

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uri = Uri.parse("content://${instrumentation.context.packageName}.synthetic-backup/synthetic-diagnostics.json")
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
                return Instrumentation.ActivityResult(Activity.RESULT_OK,
                    Intent().setData(uri).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            compose.onNodeWithText("Save diagnostic logs").performScrollTo().performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("Report saved.").fetchSemanticsNodes().isNotEmpty()
            }
            val report = compose.activity.contentResolver.openInputStream(uri)!!.bufferedReader().use { JSONObject(it.readText()) }
            assertEquals(1, report.getInt("schema"))
            assertTrue(report.getBoolean("enabled"))
            assertFalse(report.has("daily"))
        } finally {
            instrumentation.removeMonitor(monitor)
        }

        compose.onNodeWithText("Reset connection analytics").performScrollTo().performClick()
        compose.onNodeWithText("Clear", substring = false).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Local report cleared.").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(app.observability.verbose.value)
        assertFalse(app.observability.analytics.value)
    }
}
