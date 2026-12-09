package app.pumping

import android.app.job.JobScheduler
import android.content.Intent
import android.net.TrafficStats
import android.os.Process
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.data.Allocation
import app.pumping.data.Feeding
import app.pumping.data.Session
import app.pumping.data.saveFeeding
import app.pumping.sync.preview.TrackingSyncRuntime
import app.pumping.sync.preview.TrackingSynchronizationActivity
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Local-first invariant on a freshly cleared dedicated installation (`pm clear` first): while synchronization is
 * disabled the app's own UID sends and receives nothing and schedules no synchronization job, through launch,
 * ordinary tracking, settings (including editing the relay address), background and an attempted background job.
 * Then IP synchronization is turned on and off again; after turning off the UID goes quiet again.
 *
 * Phase markers go to logcat and `files/gui-workflow/network.txt` so the host can attribute socket samples.
 * Never press a relay test here: an explicit test is the only allowed exception and is exercised elsewhere.
 */
class NetworkInactivityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as PumpingApp
    private val uid = Process.myUid()
    private val log = StringBuilder()

    private fun traffic() = TrafficStats.getUidTxBytes(uid) to TrafficStats.getUidRxBytes(uid)
    private fun jobs() = app.getSystemService(JobScheduler::class.java).allPendingJobs.map { it.id }
    private fun phase(name: String) {
        val line = "${System.currentTimeMillis()} phase=$name traffic=${traffic()} jobs=${jobs()}"
        println("GUI-NET $line")
        log.appendLine(line)
        File(app.filesDir, "gui-workflow").apply { mkdirs() }.resolve("network.txt").writeText(log.toString())
    }
    private fun runtime() = runBlocking { withContext(Dispatchers.Main) { TrackingSyncRuntime.get(app) } }

    @Test fun disabledSynchronizationIsNetworkInactive() {
        assumeTrue(BuildConfig.TRACKING_SYNC && instrumentation is TrackingQualificationRunner &&
            InstrumentationRegistry.getArguments().getString("guiWorkflow") == "network")
        val runtime = runtime()
        assertFalse("Run on a freshly cleared installation", runtime.options.value.enabled)
        val start = traffic()
        phase("fresh-start")

        ActivityScenario.launch(MainActivity::class.java).use { main ->
            Thread.sleep(5_000)
            phase("launched")
            runBlocking {
                val now = System.currentTimeMillis()
                app.repository.saveSession(Session(start = now - 1_800_000, end = now - 600_000, activeSeconds = 1_200, volume = 120_000),
                    listOf(Allocation(60_000, "Fridge", 4)))
                app.repository.saveFeeding(Feeding(start = now - 300_000, end = now - 60_000, total = 30_000))
            }
            Thread.sleep(5_000)
            phase("tracked")
            main.moveToState(Lifecycle.State.CREATED)
        }
        ActivityScenario.launch<TrackingSynchronizationActivity>(Intent(app, TrackingSynchronizationActivity::class.java)).use { settings ->
            Thread.sleep(3_000)
            runBlocking {
                // Saving a relay address and restoring the default are local only.
                runtime.configure(runtime.options.value.copy(relayOrigin = "https://relay.example.org"))
                runtime.nameDevice("Synthetic phone")
                runtime.configure(runtime.options.value.copy(relayOrigin = "https://arqs.voidpoint.us"))
            }
            Thread.sleep(3_000)
            phase("settings")
            settings.moveToState(Lifecycle.State.CREATED)
        }
        Thread.sleep(10_000)
        assertFalse(runBlocking { withContext(Dispatchers.Main) { runtime.background() } })
        phase("background")
        assertEquals("No synchronization job while disabled", emptyList<Int>(), jobs().filter { it in SYNC_JOBS })
        assertEquals("No traffic from this app while disabled", start, traffic())

        // Turning IP synchronization on opens a listener; turning it off must return to inactivity.
        runBlocking {
            runtime.configure(runtime.options.value.copy(enabled = true, ip = true, remote = false, paused = false))
            withContext(Dispatchers.Main) { runtime.setForeground("network-test", true) }
        }
        Thread.sleep(8_000)
        phase("enabled-ip")
        runBlocking {
            runtime.disable()
            withContext(Dispatchers.Main) { runtime.setForeground("network-test", false) }
        }
        Thread.sleep(2_000)
        val afterOff = traffic()
        phase("turned-off")
        Thread.sleep(20_000)
        assertFalse(runBlocking { withContext(Dispatchers.Main) { runtime.background() } })
        phase("off-quiet")
        assertEquals(emptyList<Int>(), jobs().filter { it in SYNC_JOBS })
        assertEquals("No traffic after turning synchronization off", afterOff, traffic())
    }

    private companion object { val SYNC_JOBS = setOf(14027, 14028) }
}
