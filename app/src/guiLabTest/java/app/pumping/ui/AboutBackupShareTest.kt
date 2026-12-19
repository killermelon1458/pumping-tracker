package app.pumping.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.pumping.ui.foundation.AppTheme
import app.pumping.ui.foundation.ProductPalette
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Followup 17 CP6: Backup & restore emphasis, the read-only Privacy & About page and the public Share link. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class AboutBackupShareTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun backup(busy: Boolean = false, status: String = "", calls: MutableList<String> = mutableListOf()) = compose.setContent {
        AppTheme(ProductPalette.PINK, dark = true) {
            androidx.compose.foundation.layout.Column {
                BackupActions(busy, status, { calls += "import" }, { calls += "export" }, { calls += "legacy" }, { calls += "csv" })
            }
        }
    }

    @Test fun importAndExportAreThePrimaryActionsAndLegacyAndCsvAreSecondary() {
        val calls = mutableListOf<String>()
        backup(calls = calls)
        listOf("backup-import", "backup-export", "backup-legacy", "backup-csv").forEach { compose.onNodeWithTag(it).performClick() }
        assertEquals(listOf("import", "export", "legacy", "csv"), calls)
        // Emphasis: the primary actions come first, in their own group, above the secondary formats.
        val export = compose.onNodeWithTag("backup-export").getBoundsInRoot()
        val legacy = compose.onNodeWithTag("backup-legacy").getBoundsInRoot()
        assertTrue(export.bottom <= legacy.top)
        compose.onNodeWithText("Other formats").assertExists()
        assertTrue(compose.onAllNodesWithText("Delete", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun actionsWaitWhileBusyAndStatusIsShown() {
        backup(busy = true, status = "Session CSV exported.")
        listOf("backup-import", "backup-export", "backup-legacy", "backup-csv").forEach { compose.onNodeWithTag(it).assertIsNotEnabled() }
        compose.onNodeWithText("Working…").assertExists()
        compose.onNodeWithText("Session CSV exported.").assertExists()
    }

    @Test fun backupFlowsKeepTheirConfirmationsAndSafetyBackup() {
        val src = File(listOf(File("src/main/java/app/pumping/ui"), File("app/src/main/java/app/pumping/ui")).first { it.isDirectory }, "BackupControls.kt").readText()
        // The dialogs and their safety steps are unchanged; only the entry points moved into BackupActions.
        listOf("Import native backup?", "Import iPhone backup", "Replace all native records?", "Replace all records?",
            "Legacy export is not encrypted", "nativeSafetyExport.launch(\"pumping-safety-", "safetyExport.launch(\"pumping-safety-",
            "nativeExport.launch(\"pumping-backup-", "csvExport.launch(\"pumping-sessions-")
            .forEach { assertTrue("kept: $it", it in src) }
        assertFalse(Regex("(?i)delete (all|every)").containsMatchIn(src))
    }

    @Test fun aboutIsReadOnlyWithTopLeftBackAndNoSave() {
        var back = 0
        compose.setContent { AppTheme(ProductPalette.PINK, dark = true) { AboutPage({ back++ }) } }
        compose.onNodeWithText("Privacy & About").assertExists()
        assertTrue(compose.onAllNodesWithText("Save").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("affiliation", substring = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("You control backup files.", substring = true).assertExists()
        val b = compose.onNodeWithTag("about-back").getBoundsInRoot()
        assertTrue("Back at the top left", b.left.value < 60 && b.top.value < 80)
        compose.onNodeWithTag("about-back").performClick()
        assertEquals(1, back)
    }

    @Test fun shareLinksToTheLatestPublicRelease() {
        assertEquals("https://github.com/killermelon1458/pumping-tracker/releases/latest", PUBLIC_RELEASES_URL)
        assertTrue(shareText().endsWith(PUBLIC_RELEASES_URL))
        assertFalse("no development build is advertised", Regex("(?i)gui|-dev|beta").containsMatchIn(shareText()))
    }
}
