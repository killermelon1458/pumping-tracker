package app.pumping

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.legal.LegalDocument
import app.pumping.legal.LegalDocumentsActivity
import app.pumping.sync.preview.DEFAULT_ARQS_RELAY
import app.pumping.sync.preview.RelayDeletion
import app.pumping.sync.preview.TrackingSyncRuntime
import app.pumping.sync.preview.TrackingSynchronizationActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class RemoteAuthorizationDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as PumpingApp

    @Test fun disclosureBackCancelAndExactDocumentExport() {
        assumeTrue(instrumentation is TrackingQualificationRunner &&
            InstrumentationRegistry.getArguments().getString("legalOfflineDisclosure") == "true")
        val runtime = TrackingSyncRuntime.get(app)
        assertFalse(runtime.options.value.enabled)
        assertFalse(runtime.hasRemoteAuthorization(DEFAULT_ARQS_RELAY))
        val document = LegalDocument.PRIVACY
        val uri = Uri.parse("content://${instrumentation.context.packageName}.synthetic-backup/synthetic-legal-copy.md")
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
                assertEquals("text/markdown", intent.type)
                assertEquals(document.fileName, intent.getStringExtra(Intent.EXTRA_TITLE))
                return Instrumentation.ActivityResult(Activity.RESULT_OK,
                    Intent().setData(uri).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            ActivityScenario.launch(TrackingSynchronizationActivity::class.java).use {
                val remote = compose.onNodeWithContentDescription("Remote synchronization")
                val pair = compose.onNodeWithText("Enable synchronization and pair")
                val enable = compose.onNodeWithText("Accept and continue")
                val terms = compose.onNodeWithContentDescription("Agree to the hosted Terms of Service")
                val collection = compose.onNodeWithContentDescription("Authorize collection for Remote")
                val sharing = compose.onNodeWithContentDescription("Authorize sharing for Remote")
                remote.performScrollTo().assertIsOn()
                pair.performScrollTo().performClick()
                enable.assertIsNotEnabled()
                terms.performScrollTo().assertIsOff().performClick()
                collection.performScrollTo().assertIsOff().performClick()
                sharing.performScrollTo().assertIsOff()
                enable.assertIsNotEnabled()
                compose.onNodeWithText(document.title).performScrollTo().performClick()
                compose.onNodeWithTag("legal-download").performClick() // labelled "Download" (followup 17 CP7)
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Copy saved.").fetchSemanticsNodes().isNotEmpty() }
                val exported = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                assertArrayEquals(document.bytes(app), exported)
                compose.onNodeWithTag("legal-reader-back").performClick()
                terms.performScrollTo().assertIsOn()
                collection.performScrollTo().assertIsOn()
                sharing.performScrollTo().assertIsOff().performClick()
                enable.assertIsEnabled()
                compose.onNodeWithText("Cancel").performClick()
                assertFalse(runtime.hasRemoteAuthorization(DEFAULT_ARQS_RELAY))
                assertFalse(runtime.options.value.remote)
                assertFalse(runtime.options.value.enabled)
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test fun offlineReaderAndLegacyRemoteUpgrade() {
        assumeTrue(instrumentation is TrackingQualificationRunner &&
            InstrumentationRegistry.getArguments().getString("legalOfflineUpgrade") == "true")
        val prefs = app.getSharedPreferences("tracking-sync-v1", 0)
        assertTrue("Expected legacy Remote intent from the baseline APK", prefs.getBoolean("remote", false))
        val runtime = TrackingSyncRuntime.get(app)
        assertTrue(runtime.options.value.ip)
        assertTrue(runtime.options.value.remote)
        assertFalse(runtime.options.value.effectiveRemote)
        assertFalse(runtime.hasRemoteAuthorization(DEFAULT_ARQS_RELAY))
        val intent = LegalDocument.TERMS.intent(app).apply { removeExtra("document") }
        ActivityScenario.launch<LegalDocumentsActivity>(intent).use {
            compose.onNodeWithText("Terms & Privacy").assertIsDisplayed()
            for (document in LegalDocument.entries) {
                // Same reader as Settings: compact chooser → reader with top-left Back; wide chooser | reader.
                compose.onNodeWithTag("legal-doc-${document.name}").performClick()
                compose.onNodeWithText("Download").assertIsDisplayed()
                compose.onNodeWithText(document.bytes(app).decodeToString()).assertExists()
                if (compose.onAllNodesWithTag("legal-reader-back").fetchSemanticsNodes().isNotEmpty())
                    compose.onNodeWithTag("legal-reader-back").performClick()
            }
        }
    }

    @Test fun acceptedHostedRegistrationAndWithdrawal() = runBlocking<Unit> {
        assumeTrue(instrumentation is TrackingQualificationRunner &&
            InstrumentationRegistry.getArguments().getString("legalHostedSynthetic") == "true")
        val runtime = withContext(Dispatchers.Main) { TrackingSyncRuntime.get(app) }
        val origin = DEFAULT_ARQS_RELAY
        assertFalse(runtime.hasRemoteAuthorization(origin))
        assertFalse(runtime.canDeleteRelay.value)
        try {
            runtime.authorizeRemote(origin, terms = true, collection = true, sharing = true)
            runtime.configure(runtime.options.value.copy(enabled = true, ip = true, remote = true, paused = false))
            runtime.retryRelay()
            assertTrue(runtime.canDeleteRelay.value)
            runtime.testRelayServer()
            assertTrue(runtime.checks.value.values.any { it.contains("accepted this device's registration") })
            runtime.withdrawRemoteAuthorization()
            assertTrue(runtime.options.value.ip)
            assertFalse(runtime.options.value.remote)
            assertTrue(runtime.canDeleteRelay.value)
            runtime.testRelayServer()
            assertTrue(runtime.checks.value.values.any { it.startsWith("Authorize the selected relay") })
        } finally {
            if (runtime.hasRemoteAuthorization(origin)) runtime.withdrawRemoteAuthorization()
            if (runtime.canDeleteRelay.value) {
                runtime.deleteRelayData(origin)
                assertEquals(RelayDeletion.DELETED, runtime.relayDeletion.value)
                assertFalse(runtime.canDeleteRelay.value)
            }
        }
    }
}
