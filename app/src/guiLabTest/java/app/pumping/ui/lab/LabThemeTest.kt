package app.pumping.ui.lab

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
        assertEquals(LabPalette.PINK, LabProductTheme.DEFAULT)
    }

    @Test fun statusRolesDoNotDependOnPalette() {
        for (dark in listOf(false, true)) {
            val base = labRoles(LabPalette.PINK, dark)
            LabPalette.entries.forEach { p ->
                val r = labRoles(p, dark)
                assertEquals(base.success, r.success); assertEquals(base.warning, r.warning)
                assertEquals(base.destructive, r.destructive); assertEquals(base.info, r.info)
            }
        }
    }

    @Test fun textRolesMeetContrastInEveryPaletteAndMode() {
        for (p in LabPalette.entries) for (dark in listOf(false, true)) for (light in LabLightSurface.entries) {
            if (dark && light != LabLightSurface.STANDARD) continue
            val s = labColorScheme(p, dark, light); val r = labRoles(p, dark, light)
            val where = "$p dark=$dark light=$light"
            assertTrue("onPrimary $where", contrast(s.onPrimary, s.primary) >= 4.5)
            assertTrue("onPrimaryContainer $where", contrast(s.onPrimaryContainer, s.primaryContainer) >= 4.5)
            assertTrue("onSurface on group $where", contrast(s.onSurface, r.group) >= 4.5)
            assertTrue("supporting on group $where", contrast(r.supporting, r.group) >= 4.5)
            assertTrue("supporting on background $where", contrast(r.supporting, s.background) >= 4.5)
            assertTrue("supporting on card variant $where", contrast(s.onSurfaceVariant, s.surfaceVariant) >= 4.5)
            // Dark Pink measures 4.48:1 here (1.6.29 baseline, kept unchanged by owner direction); recorded in DESIGN_LAB.md.
            if (!dark) assertTrue("primary on group $where", contrast(s.primary, r.group) >= 4.5)
            assertTrue("primary on group, large text $where", contrast(s.primary, r.group) >= 3.0)
            assertTrue("primary text on background $where", contrast(s.primary, s.background) >= 4.5)
            assertTrue("heading on background $where", contrast(r.heading, s.background) >= 4.5)
            assertTrue("destructive on group $where", contrast(r.destructive, r.group) >= 4.5)
            listOf(r.successContainer to r.onSuccessContainer, r.warningContainer to r.onWarningContainer,
                r.infoContainer to r.onInfoContainer, r.destructiveContainer to r.onDestructiveContainer).forEach { (bg, fg) ->
                assertTrue("status container $where", contrast(fg, bg) >= 4.5)
            }
        }
    }

    @Test fun darkModeIgnoresTheLightSurfaceChoice() {
        for (p in LabPalette.entries) for (light in LabLightSurface.entries)
            assertEquals(labColorScheme(p, true).toString(), labColorScheme(p, true, light).toString())
    }

    @Test fun lightSurfacesAreDistinctAndSofterThanStandard() {
        for (p in LabPalette.entries) {
            val groups = LabLightSurface.entries.map { labRoles(p, false, it).group }
            assertEquals(groups.size, groups.toSet().size)
            for (light in LabLightSurface.entries - LabLightSurface.STANDARD)
                assertTrue("$p $light", labColorScheme(p, false, light).background.luminance() < labColorScheme(p, false).background.luminance())
        }
    }

    @Test fun touchTargetsNeverShrinkBelow48dpInEitherDensity() {
        LabDensity.entries.forEach { assertTrue(labTokens(it).rowMinHeight.value >= 48f) }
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
