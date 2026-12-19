package app.pumping.ui

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.pumping.data.Settings
import app.pumping.legal.LegalPage
import app.pumping.legal.SyncConsentSource
import app.pumping.legal.SyncConsentState
import app.pumping.ui.shell.AppShell
import app.pumping.ui.shell.AppearanceChoice
import app.pumping.ui.shell.AppearanceController
import app.pumping.ui.shell.ShellDestination
import app.pumping.ui.shell.rememberShellState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Synthetic consent source: counts reads and review requests; never touches a runtime or network. */
class FakeConsent(var current: SyncConsentState = SyncConsentState("https://relay.invalid", false, true, false)) : SyncConsentSource {
    var reads = 0
    var reviews = 0
    override fun state(): SyncConsentState { reads++; return current }
    override fun reviewIntent(context: Context): Intent { reviews++; return Intent("test.review-authorization") }
}

/**
 * Followup 17 CP7: Terms & Privacy. Wide: the page owns both Settings panes (chooser left, reader right; Back to the
 * Settings list). Compact: chooser → reader with top-left Back. Exact contents, "Download", and a consent entry that
 * only opens the existing authorization dialog.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1138dp-h712dp")
class LegalReaderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val consent = FakeConsent()

    private fun settings() {
        val hooks = PumpingSettingsHooks(legalPage = { onBack -> LegalPage(onBack, consent) })
        compose.setContent {
            val state = rememberShellState("only")
            AppShell(PUMPING_IDENTITY, listOf(ShellDestination("only", "Only", { Icon(Icons.Outlined.Star, "Only") }) { scope ->
                Text("content"); scope.SettingsAction()
            }), state, AppearanceController(AppearanceChoice(), {}, {}, {}), pumpingSettingsSections(Settings(), hooks))
        }
        compose.onNodeWithTag("settings-entry").performClick()
        compose.onNodeWithTag("settings-legal").performScrollTo().performClick()
    }

    private fun asset(name: String) = File(listOf(File("src/main/assets/legal"), File("app/src/main/assets/legal")).first { it.isDirectory }, name).readText()

    private fun back() { compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }

    @Test fun wideWindowsShowTheChooserLeftAndTheDocumentRight() {
        settings()
        compose.onNodeWithTag("settings-whole-page").assertExists()
        compose.onNodeWithTag("list-detail-two-pane").assertExists()
        compose.onNodeWithTag("legal-doc-TERMS").assertIsSelected()
        compose.onNodeWithTag("legal-body").assertTextEquals(asset("TERMS-OF-SERVICE.md"))
        val chooser = compose.onNodeWithTag("legal-doc-PRIVACY").getBoundsInRoot()
        val body = compose.onNodeWithTag("legal-body").getBoundsInRoot()
        assertTrue("chooser left of the document", chooser.right <= body.left)
        compose.onNodeWithTag("legal-doc-PRIVACY").performClick() // quick switch
        compose.onNodeWithTag("legal-body").assertTextEquals(asset("PRIVACY-POLICY.md"))
        compose.onNodeWithTag("legal-doc-HEALTH").performClick()
        compose.onNodeWithTag("legal-body").assertTextEquals(asset("CONSUMER_HEALTH_DATA_PRIVACY_POLICY.md"))
        compose.onNodeWithTag("legal-download").assertExists()
        compose.onNodeWithText("Download").assertExists()
        assertTrue(compose.onAllNodesWithText("Save a copy").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("legal-reader-back").assertDoesNotExist() // the chooser is beside it
        val backButton = compose.onNodeWithTag("legal-back").getBoundsInRoot()
        assertTrue("Back at the top left", backButton.left.value < 60 && backButton.top.value < 80)
        compose.onNodeWithTag("legal-back").performClick()
        compose.onNodeWithTag("settings-whole-page").assertDoesNotExist()
        compose.onNodeWithTag("settings-legal").assertExists()
    }

    @Test fun systemBackFromTheWidePageReturnsToTheSettingsList() {
        settings()
        compose.onNodeWithTag("legal-doc-PRIVACY").performClick()
        back()
        compose.onNodeWithTag("settings-whole-page").assertDoesNotExist()
        compose.onNodeWithTag("settings-legal").assertExists()
    }

    @Config(qualifiers = "w411dp-h891dp")
    @Test fun compactIsChooserThenReaderWithTopLeftBack() {
        settings()
        compose.onNodeWithTag("legal-body").assertDoesNotExist()
        compose.onNodeWithTag("legal-doc-HEALTH").performClick()
        compose.onNodeWithTag("legal-body").assertTextEquals(asset("CONSUMER_HEALTH_DATA_PRIVACY_POLICY.md"))
        val b = compose.onNodeWithTag("legal-reader-back").getBoundsInRoot()
        assertTrue(b.left.value < 60 && b.top.value < 80)
        back()
        compose.onNodeWithTag("legal-doc-HEALTH").assertExists()
        back()
        compose.onNodeWithTag("settings-legal").assertExists()
    }

    @Test fun readingAndDownloadingNeverAuthorizeAndTheEntryOnlyOpensTheExistingDialog() {
        settings()
        listOf("PRIVACY", "HEALTH", "TERMS").forEach { compose.onNodeWithTag("legal-doc-$it").performClick() }
        compose.onNodeWithText("Not accepted").assertExists()
        compose.onNodeWithText("Accepting does not turn on Remote", substring = true).assertExists()
        assertEquals(0, consent.reviews)
        compose.onNodeWithTag("legal-consent").performScrollTo().performClick()
        assertEquals(1, consent.reviews)
        assertEquals("test.review-authorization", shadowOf(compose.activity).nextStartedActivity.action)
    }

    @Test fun unavailableBuildsExplainInsteadOfOfferingAcceptance() {
        consent.current = SyncConsentState("https://relay.invalid", false, false, false)
        settings()
        compose.onNodeWithText("Not available in this build").assertExists()
        compose.onNodeWithTag("legal-consent").assertDoesNotExist()
    }

    @Test fun waitingRemoteIsStatedBeforeAccepting() {
        consent.current = SyncConsentState("https://relay.invalid", false, true, true)
        settings()
        compose.onNodeWithText("Remote is turned on and waiting for this authorization", substring = true).assertExists()
    }

    /** The authorize-only entry reuses the existing dialog and grant and starts nothing else (source check). */
    @Test fun authorizeOnlyModeReusesTheExistingGrantAndNothingElse() {
        val dir = listOf(File("src/syncRuntime/java/app/pumping/sync/preview"), File("app/src/syncRuntime/java/app/pumping/sync/preview")).first { it.isDirectory }
        val activity = File(dir, "TrackingSynchronizationActivity.kt").readText()
        val body = activity.substringAfter("private fun AuthorizeOnly(").substringBefore("private fun RequiredRemoteUpdate(")
        assertTrue("RemoteAuthorizationDialog(" in body && "runtime.authorizeRemote(origin, terms, collection, sharing)" in body)
        assertTrue("resumes only Remote the user already turned on",
            "if (current.relayOrigin == origin && current.enabled && current.remote && !current.paused) runtime.configure(current)" in body)
        listOf("testRelayServer", "testConnection", "deleteRelayData", "setForeground", "copy(remote = true", "copy(enabled = true", "Decline")
            .forEach { assertFalse("authorize-only must not $it", it in body) }
        assertTrue("no foreground pass in this mode", "!requiredUpdate && !authorizeOnly) TrackingSyncRuntime.get(this).setForeground(owner, true)" in activity)
        val store = File(listOf(File("src/main/java/app/pumping/legal"), File("app/src/main/java/app/pumping/legal")).first { it.isDirectory }, "LegalReader.kt").readText()
        assertFalse("no new consent store", "SharedPreferences" in store || "getSharedPreferences" in store || "RemoteAuthorizationStore(" in store)
    }
}
