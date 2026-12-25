package app.pumping

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pumping.data.Backup
import app.pumping.data.Session
import app.pumping.sync.SyncGroup
import app.pumping.sync.syncHash
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import androidx.room.withTransaction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncReviewWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun largeCheckpointPayloadFitsAndroidCursorWindows() {
        val app = compose.activity.application as SyntheticTestApplication
        app.db.clearAllTables()
        runBlocking {
            val payload = "0123456789🍼".repeat(220_000)
            val checkpoint = SyncGroup("large-checkpoint", "synthetic-dataset", "checkpoint", 0,
                "{}", payload, "synthetic-digest", "checkpoint")
            val dao = app.db.syncDao()
            app.db.withTransaction {
                dao.group(checkpoint)
                val digest = syncHash(payload)
                assertEquals(digest, syncHash(requireNotNull(dao.checkpoint(checkpoint.dataset)).payload))
                assertEquals(digest, syncHash(dao.groups(checkpoint.dataset).single().payload))
                assertEquals(digest, syncHash(requireNotNull(dao.group(checkpoint.id)).payload))
            }
        }
    }

    @Test fun linkedBackupRestorationOffersBothChoicesAndRequiresConfirmation() {
        val app = compose.activity.application as SyntheticTestApplication
        app.db.clearAllTables()
        val start = System.currentTimeMillis() - 600_000
        val recorded = Session(start = start, end = start + 60_000, activeSeconds = 60, volume = 50_000)
        runBlocking {
            val repo = app.repository
            repo.sync.adoptDataset(repo.sync.localState().dataset)
            repo.saveSession(recorded)
            val backups = Backup(repo, app.settings)
            val exported = backups.export()
            repo.deleteSession(recorded.id)
            backups.import(exported, sharedConfirmed = true, restoreDeleted = true)
        }
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("sync-conflict-banner").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("sync-conflict-banner").performClick()
        openOnlyReview()
        compose.onNodeWithText("Leave deleted", substring = false).assertExists()
        choose("Restore from the backup")
        assertEquals(null, runBlocking { app.repository.dao.session(recorded.id) })
        confirm("Restore from the backup")
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("No unresolved conflicts").fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking {
            assertEquals(recorded, app.repository.dao.session(recorded.id))
            assertFalse(app.repository.dao.isDeleted("session", recorded.id))
        }
    }

    private val row = SemanticsMatcher("a review row") {
        it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.startsWith("conflict-") == true
    }

    private fun await(matcher: SemanticsMatcher) =
        compose.waitUntil(10000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun openOnlyReview() {
        await(row)
        compose.onNode(row).performClick()
        await(hasTestTag("choice"))
    }

    private fun choose(label: String) {
        compose.onNode(hasTestTag("choice") and hasText(label)).performScrollTo().performClick()
        await(hasTestTag("outcome-Kept"))
    }

    private fun confirm(label: String) =
        compose.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag("outcome-dialog"))).performClick()

    @Test fun conflictBannerOpensReviewAndKeepBothPreservesRecords() {
        val app = compose.activity.application as SyntheticTestApplication
        app.db.clearAllTables()
        val start = System.currentTimeMillis() - 600_000
        runBlocking {
            repeat(2) {
                app.repository.saveSession(Session(start = start, end = start + 60_000,
                    activeSeconds = 60, volume = 50_000))
            }
        }
        val banner = "sync-conflict-banner"
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag(banner).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(banner).performClick()
        openOnlyReview()
        choose("Keep both pumps")
        confirm("Keep both pumps")
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("No unresolved conflicts").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, runBlocking { app.repository.dao.allSessions().size })
    }
}
