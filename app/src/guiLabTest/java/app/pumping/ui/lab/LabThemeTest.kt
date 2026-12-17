package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LabThemeTest {
    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance() + 0.05, b.luminance() + 0.05).sortedDescending()
        return (hi / lo).toDouble()
    }

    @Test fun productDefaultComesFromTheBuildConfiguration() {
        assertEquals(ProductPalette.PINK, LabProductTheme.DEFAULT)
    }

    /** The lab reaches nothing real: no data, sync, network, scheduling, intents or app settings. */
    @Test fun labSourcesStayIsolatedFromRealFunctionality() {
        val root = listOf(File("src/guiLab/java"), File("app/src/guiLab/java")).first { it.isDirectory }
        val forbidden = listOf("app.pumping.sync", "PumpViewModel", "SettingsStore", "Repository", "Database", "Dao",
            "android.net", "java.net", "okhttp", "AlarmManager", "NotificationManager", "WorkManager", "JobScheduler",
            "Intent", "LocalContext", "startActivity", "DataStore", "SharedPreferences", "Room", "RequestPermission",
            // VM-bound editors and store-bound layout persistence: the lab keeps its own in-memory forms and layouts.
            "SessionEditor", "FeedingEditor(", "DeleteRecordsDialog", "rememberEditorLayout(", "saveEditorLayout", "Backup(")
        // Pure record classes, enums and validators only (no persistence) may come from the data package.
        val allowedData = setOf("BreastfeedingStatus", "Feeding", "FeedingSource", "FormulaProfile", "PhaseKind", "PowerPumpStatus",
            "PumpProfile", "PumpType", "Session", "SessionPhase", "Settings", "validateFeeding", "displayLabel")
        val sources = root.walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size >= 6)
        sources.forEach { file ->
            val text = file.readText()
            forbidden.forEach { assertTrue("${file.name} references $it", it !in text) }
            Regex("""app\.pumping\.data\.(\w+)""").findAll(text).forEach {
                assertTrue("${file.name} uses app.pumping.data.${it.groupValues[1]}", it.groupValues[1] in allowedData)
            }
        }
    }
}
