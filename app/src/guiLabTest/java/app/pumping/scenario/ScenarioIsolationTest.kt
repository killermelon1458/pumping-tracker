package app.pumping.scenario

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.pumping.PumpingApp
import app.pumping.isScenarioProcess
import app.pumping.reminders.Reminders
import app.pumping.ui.developmentLaunchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Followup 18: the scenario boundary (docs/gui/SYNTHETIC_SCENARIOS.md §2, §6). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class ScenarioIsolationTest {
    private val app: PumpingApp get() = ApplicationProvider.getApplicationContext()

    @Test fun theNormalProcessKeepsItsOrdinaryStores() {
        assertNull(openScenarioStores(app))
        assertNull(app.scenario)
        assertFalse(isScenarioProcess(app))
        assertTrue(app.reminders.systemEffects)
    }

    @Test fun scenarioContextRedirectsFilesAndPreferences() {
        val folder = ScenarioFiles.folder(app, "full-ml").apply { mkdirs() }
        val context = ScenarioContext(app, folder, "full-ml")
        for (dir in listOf(context.noBackupFilesDir, context.filesDir, context.cacheDir, context.getDatabasePath("x").parentFile!!))
            assertTrue(dir.path, dir.canonicalPath.startsWith(folder.canonicalPath))
        context.getSharedPreferences("local-observability", Context.MODE_PRIVATE).edit().putBoolean("verbose", true).commit()
        assertFalse(app.getSharedPreferences("local-observability", Context.MODE_PRIVATE).contains("verbose"))
        assertTrue(app.getSharedPreferences("scenario-full-ml-local-observability", Context.MODE_PRIVATE).getBoolean("verbose", false))
    }

    @Test fun resetDeletesOnlyThatScenario() {
        val mine = File(ScenarioFiles.folder(app, "full-ml").apply { mkdirs() }, "tracking.db").apply { writeText("x") }
        val other = File(ScenarioFiles.folder(app, "full-oz").apply { mkdirs() }, "tracking.db").apply { writeText("x") }
        val ordinary = File(app.noBackupFilesDir, "unrelated.json").apply { writeText("x") }
        app.getSharedPreferences("scenario-full-ml-local-observability", Context.MODE_PRIVATE).edit().putInt("a", 1).commit()
        app.getSharedPreferences("local-observability", Context.MODE_PRIVATE).edit().putInt("a", 1).commit()
        ScenarioFiles.reset(app, "full-ml")
        assertFalse(mine.exists())
        assertTrue(other.exists())
        assertTrue(ordinary.exists())
        val prefs = File(app.applicationInfo.dataDir, "shared_prefs").list().orEmpty().toList()
        assertTrue(prefs.none { it.startsWith("scenario-full-ml-") })
        assertTrue(prefs.contains("local-observability.xml"))
    }

    @Test fun choosingDiscardsAnInterruptedPreparationButKeepsAPreparedOne() {
        val interrupted = File(ScenarioFiles.folder(app, "full-ml").apply { mkdirs() }, "tracking.db").apply { writeText("partial") }
        ScenarioFiles.choose(app, "full-ml", reset = false)
        assertFalse("records without a ready marker start afresh", interrupted.exists())
        assertEquals("full-ml", ScenarioFiles.active(app))
        val folder = ScenarioFiles.folder(app, "full-oz").apply { mkdirs() }
        val prepared = File(folder, "tracking.db").apply { writeText("prepared") }
        File(folder, ScenarioFiles.READY).writeText("{}")
        ScenarioFiles.choose(app, "full-oz", reset = false)
        assertEquals("prepared", prepared.readText())
        ScenarioFiles.choose(app, "full-oz", reset = true)
        assertFalse(prepared.exists())
    }

    @Test fun selectionAndIdsAreValidated() {
        ScenarioFiles.select(app, "full-oz")
        assertEquals("full-oz", ScenarioFiles.active(app))
        assertThrows(IllegalArgumentException::class.java) { ScenarioFiles.folder(app, "../pumping") }
        assertThrows(IllegalArgumentException::class.java) { ScenarioFiles.select(app, "A/B") }
        assertEquals(ScenarioCatalog.entries.size, ScenarioCatalog.entries.map { it.id }.distinct().size)
        assertTrue(ScenarioCatalog.entries.all { ScenarioFiles.valid(it.id) && it.id != ScenarioFiles.NONE })
    }

    /** Alarms, notifications and channels belong to the whole package: an inert instance never touches them. */
    @Test fun inertRemindersLeaveAlarmsNotificationsAndChannelsAlone() {
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        val notifications = app.getSystemService(NotificationManager::class.java)
        val channels = notifications.notificationChannels.map { it.id }.toSet()
        val inert = Reminders(app, systemEffects = false)
        inert.createChannels()
        inert.createDedicatedChannel()
        inert.schedule("pump", System.currentTimeMillis() + 3_600_000, "token")
        assertFalse(inert.notify("pump", "Synthetic", "Synthetic"))
        assertTrue(alarms.scheduledAlarms.isEmpty())
        assertTrue(shadowOf(notifications).allNotifications.isEmpty())
        assertEquals(channels, notifications.notificationChannels.map { it.id }.toSet())
        // An ordinary instance does schedule (the test above is not vacuous).
        Reminders(app).schedule("pump", System.currentTimeMillis() + 3_600_000, "token")
        assertFalse(alarms.scheduledAlarms.isEmpty())
    }

    @Test fun theChooserIsADevelopmentToolAndTheHostRunsInItsOwnProcess() {
        assertTrue(developmentLaunchers(app).any { it.first == "Pumping Synthetic Scenarios" })
        val host = app.packageManager.resolveActivity(Intent().setClassName(app.packageName, ScenarioActivity::class.java.name), 0)
        assertEquals(app.packageName + ScenarioFiles.PROCESS_SUFFIX, host?.activityInfo?.processName)
        val chooser = app.packageManager.resolveActivity(Intent().setClassName(app.packageName, ScenarioChooserActivity::class.java.name), 0)
        assertEquals(app.packageName, chooser?.activityInfo?.processName)
    }
}
