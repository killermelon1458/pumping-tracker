package app.pumping

import android.graphics.Bitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.data.Session
import app.pumping.data.Settings
import app.pumping.data.newId
import app.pumping.sync.TrackingSyncStatusStore
import app.pumping.sync.preview.TrackingSyncRuntime
import app.pumping.ui.compactSyncLabel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Holds a dedicated, paired installation in the foreground for `guiSeconds` and records every second the published
 * freshness, transfer flag and badge label. Synthetic records only. `guiWorkflow=cleanup` instead turns synchronization
 * off and deletes this installation's dedicated test relay identity.
 */
class SyncFreshnessMonitorTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as PumpingApp
    private val args = InstrumentationRegistry.getArguments()
    private fun runtime() = runBlocking { withContext(Dispatchers.Main) { TrackingSyncRuntime.get(app) } }

    @Test fun monitor() {
        assumeTrue(BuildConfig.TRACKING_SYNC && instrumentation is TrackingQualificationRunner && args.getString("guiWorkflow") == "monitor")
        val tag = args.getString("guiTag") ?: "monitor"
        val seconds = args.getString("guiSeconds")?.toInt() ?: 60
        val out = File(app.filesDir, "gui-workflow").apply { mkdirs() }.resolve("freshness-$tag.txt")
        out.writeText("")
        ActivityScenario.launch(MainActivity::class.java).use {
            val started = System.currentTimeMillis()
            var shots = 0
            // Optional: one synthetic record after this many seconds, and more samples a second (followup 22a).
            var recordAt = args.getString("guiRecordAt")?.toInt()
            val each = args.getString("guiEachMs")?.toLong() ?: 1_000L
            while (System.currentTimeMillis() - started < seconds * 1_000L) {
                val now = System.currentTimeMillis()
                recordAt?.takeIf { now - started >= it * 1_000L }?.let {
                    recordAt = null
                    runBlocking { app.repository.saveSession(Session(newId(), now - 1_200_000, now, 1200, 100_000)) }
                }
                val s = TrackingSyncStatusStore.status.value
                out.appendText("$now pairing=${s.pairing} mutual=${s.mutualAt} covered=${s.peerCoverageAt} " +
                    "transferring=${s.transferring} pending=${s.pending} custody=${s.custody} label=${compactSyncLabel(s, now, Settings())}\n")
                if (shots < 3 && (now - started) > shots * seconds * 1_000L / 3) {
                    val bitmap = instrumentation.uiAutomation.takeScreenshot()
                    File(File(app.getExternalFilesDir(null), "gui-screenshots").apply { mkdirs() }, "$tag-$shots.png")
                        .outputStream().use { bitmap?.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    shots++
                }
                Thread.sleep(each)
            }
        }
    }

    @Test fun cleanup() {
        assumeTrue(BuildConfig.TRACKING_SYNC && instrumentation is TrackingQualificationRunner && args.getString("guiWorkflow") == "cleanup")
        val runtime = runtime()
        runBlocking {
            runtime.disable()
            runtime.removeDedicatedTestRelay()
        }
    }
}
