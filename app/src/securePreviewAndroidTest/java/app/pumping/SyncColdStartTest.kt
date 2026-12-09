package app.pumping

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.data.Settings
import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatusStore
import app.pumping.ui.compactSyncLabel
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * PT-0020 on a dedicated installation that is already paired. `am instrument` starts a new process, so this is a
 * cold start from persisted state. Every published status and the rendered header are sampled until the pairing
 * is established; "Pair device" must never appear. Run online and with the device offline.
 */
class SyncColdStartTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun pairedColdStartNeverShowsPairDevice() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(BuildConfig.TRACKING_SYNC && InstrumentationRegistry.getInstrumentation() is TrackingQualificationRunner &&
            arguments.getString("guiWorkflow") == "coldstart")
        val tag = arguments.getString("guiTag") ?: "coldstart"
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PumpingApp
        val started = System.currentTimeMillis()
        val labels = Collections.synchronizedList(mutableListOf<Pair<Long, String?>>())
        val sampler = CoroutineScope(Dispatchers.Default)
        sampler.launch {
            TrackingSyncStatusStore.status.collect { labels += (System.currentTimeMillis() - started) to
                (compactSyncLabel(it, System.currentTimeMillis(), Settings()) ?: "<withheld:${it.pairing}>") }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                var pairedAt = -1L
                val deadline = started + 20_000L
                var rendered = false
                while (System.currentTimeMillis() < deadline) {
                    assertFalse("Pair device rendered", compose.onAllNodesWithText("Pair device")
                        .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty())
                    if (pairedAt < 0 && TrackingSyncStatusStore.status.value.pairing == SyncPairing.PAIRED) {
                        pairedAt = System.currentTimeMillis() - started
                    }
                    rendered = rendered || compose.onAllNodesWithText("Last synced", substring = true)
                        .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() ||
                        compose.onAllNodesWithText("Synced").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                    if (pairedAt >= 0 && rendered && System.currentTimeMillis() - started > 6_000L) break
                    Thread.sleep(40)
                }
                compose.onNodeWithTag("tracking-sync-status").assertExists()
                val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                File(File(app.getExternalFilesDir(null), "gui-screenshots").apply { mkdirs() }, "$tag-header.png")
                    .outputStream().use { bitmap?.compress(Bitmap.CompressFormat.PNG, 100, it) }
                val summary = "pairedAtMs=$pairedAt offline=${TrackingSyncStatusStore.status.value.offline} labels=" +
                    synchronized(labels) { labels.distinctBy { it.second }.joinToString { "${it.first}ms:${it.second}" } }
                File(app.filesDir, "gui-workflow").apply { mkdirs() }.resolve("$tag.txt").writeText(summary)
                println("GUI cold start $tag: $summary")
                assertEquals(SyncPairing.PAIRED, TrackingSyncStatusStore.status.value.pairing)
                assertFalse(synchronized(labels) { labels.any { it.second == "Pair device" } })
            }
        } finally {
            sampler.cancel()
        }
    }
}
