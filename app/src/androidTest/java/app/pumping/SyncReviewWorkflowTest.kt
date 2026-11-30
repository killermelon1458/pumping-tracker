package app.pumping

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pumping.data.Session
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncReviewWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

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
        compose.onNodeWithText("Review", substring = false).performClick()
        compose.onNodeWithText("Keep both", substring = false).performClick()
        compose.onNodeWithText("Confirm", substring = false).performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("No unresolved conflicts").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, runBlocking { app.repository.dao.allSessions().size })
    }
}
