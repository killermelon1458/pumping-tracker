package app.pumping

import app.pumping.ui.foundation.*
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.test.espresso.Espresso
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.data.*
import app.pumping.domain.*
import app.pumping.ui.lab.LabState
import androidx.room.withTransaction
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * GUI identity only; synthetic runner (in-memory records). Repeatable workload for comparing builds on one device:
 * Pump history scroll, Feeding history scroll, then design-lab navigation, variant switches and a dialog.
 * Each phase resets and reads `dumpsys gfxinfo` for this package and measures process CPU time. Results go to
 * `<external files>/bench/<benchLabel>.jsonl`. Not a pass/fail test: there are no thresholds.
 */
class GuiBenchmarkTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val label = InstrumentationRegistry.getArguments().getString("benchLabel") ?: "bench"
    private val pkg get() = instrumentation.targetContext.packageName
    private fun app() = compose.activity.application as SyntheticTestApplication

    @Before fun seed(): Unit = runBlocking {
        @Suppress("DEPRECATION")
        compose.runOnUiThread { compose.activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON) }
        LabState.resetForTest()
        app().db.clearAllTables(); app().settings.string("unit", "mL")
        val today = dayStart(dayOf(System.currentTimeMillis()))
        app().db.withTransaction { for (day in 0 until 30) for (slot in 0 until 2) {
            val start = today - day * 86_400_000L + (4 + slot * 8) * 3_600_000L
            app().repository.saveSession(Session(start = start, end = start + 1_200_000, activeSeconds = 1200, volume = 60_000L + slot * 15_000L))
            app().repository.saveFeeding(Feeding(start = start + 1_800_000, end = start + 2_700_000, total = 90_000,
                source = FeedingSource.MIXED, breastMilk = 60_000, formula = 30_000))
        } }
        // Window flags only (no device settings): stay on and above the keyguard (S7 has a 15 s screen timeout).
        @Suppress("DEPRECATION")
        compose.runOnUiThread { compose.activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD) }
        compose.waitForIdle()
        // A first-run prompt (fresh installs) is a second root; record what it was and dismiss it with Back so every
        // build and device runs the same workload.
        repeat(3) {
            val roots = compose.onAllNodes(isRoot()).fetchSemanticsNodes()
            if (roots.size > 1) {
                val texts = roots.drop(1).joinToString(" | ") { r ->
                    r.children.flatMap { c -> c.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } } .joinToString(" ")
                }
                android.util.Log.i("GuiBenchmark", "extra root dismissed: ${texts.take(120)}")
                dismissed++
                Espresso.pressBack(); compose.waitForIdle()
            }
        }
    }

    private var dismissed = 0

    private fun shell(cmd: String): String = instrumentation.uiAutomation.executeShellCommand(cmd).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes().decodeToString()
    }

    private fun cpuMs(): Long {
        val f = File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ')
        return (f[11].toLong() + f[12].toLong()) * 1000 / 100 // utime + stime, USER_HZ 100
    }

    private val out = StringBuilder()

    private fun phase(name: String, block: () -> Unit) {
        compose.waitForIdle(); Thread.sleep(500)
        shell("dumpsys gfxinfo $pkg reset")
        val cpu0 = cpuMs(); val t0 = SystemClock.elapsedRealtime()
        block()
        compose.waitForIdle()
        val wall = SystemClock.elapsedRealtime() - t0; val cpu = cpuMs() - cpu0
        val g = shell("dumpsys gfxinfo $pkg")
        fun num(key: String) = Regex("$key: *([0-9.]+)").find(g)?.groupValues?.get(1) ?: "null"
        val janky = Regex("Janky frames: *([0-9]+)").find(g)?.groupValues?.get(1) ?: "null"
        out.append("""{"label":"$label","phase":"$name","wallMs":$wall,"cpuMs":$cpu,"frames":${num("Total frames rendered")},""" +
            """"janky":$janky,"p50":${num("50th percentile").removeSuffix("ms")},"p90":${num("90th percentile")},""" +
            """"p95":${num("95th percentile")},"p99":${num("99th percentile")}}""").append('\n')
    }

    // The window holding the content being measured: the last root (a dialog, when open, sits above the activity).
    private fun target() = compose.onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().size - 1] }

    private fun swipes(n: Int) {
        repeat(n) { target().performTouchInput { swipeUp(durationMillis = 350) }; compose.waitForIdle() }
        repeat(n) { target().performTouchInput { swipeDown(durationMillis = 350) }; compose.waitForIdle() }
    }

    private fun tap(tag: String) {
        runCatching { compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo() }
        compose.onNodeWithTag(tag, useUnmergedTree = true).performClick(); compose.waitForIdle()
    }

    @Test fun workload() {
        compose.onNodeWithTag("tab-pump").performClick()
        phase("pump-scroll") { swipes(12) }
        compose.onNodeWithTag("tab-feeding").performClick()
        phase("feeding-scroll") { swipes(12) }
        compose.onNodeWithTag("tab-pump").performClick()
        phase("lab") {
            // Followup 16: the design lab is the Component gallery (Settings → Development).
            tap("settings-entry"); tap("settings-gallery")
            repeat(2) { for (l in listOf("SEGMENTED", "CONTINUOUS", "HYBRID")) { tap("gallery-layout-$l"); swipes(2) } }
            tap("destructive-Delete…"); tap("text-Cancel")
            tap("lab-back"); tap("settings-back")
        }
        val mem = Regex("TOTAL PSS: *([0-9]+)").find(shell("dumpsys meminfo $pkg"))?.groupValues?.get(1)
            ?: Regex("TOTAL +([0-9]+)").find(shell("dumpsys meminfo $pkg"))?.groupValues?.get(1)
        out.append("""{"label":"$label","phase":"memory","totalPssKb":${mem ?: "null"},"dismissedPrompts":$dismissed}""").append('\n')
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "bench").apply { mkdirs() }
        File(dir, "$label.jsonl").appendText(out.toString())
        android.util.Log.i("GuiBenchmark", out.toString())
    }
}
