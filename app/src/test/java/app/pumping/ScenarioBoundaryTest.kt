package app.pumping

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.pumping.scenario.scenariosAvailable
import app.pumping.ui.developmentLaunchers
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Runs in every unit-test variant (followup 18): only the GUI identity's debug build contains synthetic scenarios.
 * Elsewhere no scenario class, manifest entry or Settings row exists.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class ScenarioBoundaryTest {
    private val available = BuildConfig.APPLICATION_ID.endsWith(".gui") && BuildConfig.DEBUG

    @Test fun scenariosExistOnlyInTheGuiDebugIdentity() {
        assertEquals(available, scenariosAvailable)
        for (name in listOf("app.pumping.scenario.ScenarioActivity", "app.pumping.scenario.ScenarioChooserActivity",
            "app.pumping.scenario.FullTrackingDataset", "app.pumping.scenario.ScenarioCatalog")) {
            val present = runCatching { Class.forName(name, false, javaClass.classLoader) }.isSuccess
            assertEquals("$name present", available, present)
        }
    }

    @Test fun manifestAndSettingsRowFollowTheBoundary() {
        val app = ApplicationProvider.getApplicationContext<PumpingApp>()
        for (name in listOf("app.pumping.scenario.ScenarioActivity", "app.pumping.scenario.ScenarioChooserActivity")) {
            val resolved = app.packageManager.resolveActivity(Intent().setClassName(app.packageName, name), 0)
            assertEquals(name, available, resolved != null)
        }
        assertEquals(available, developmentLaunchers(app).any { it.first == "Pumping Synthetic Scenarios" })
        assertEquals(null, app.scenario)
    }
}
