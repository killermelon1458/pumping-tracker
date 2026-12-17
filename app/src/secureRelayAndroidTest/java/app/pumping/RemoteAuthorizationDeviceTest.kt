package app.pumping

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.legal.LegalDocument
import app.pumping.legal.LegalDocumentsActivity
import app.pumping.sync.preview.DEFAULT_ARQS_RELAY
import app.pumping.sync.preview.RelayDeletion
import app.pumping.sync.preview.TrackingSyncRuntime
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

    @Test fun offlineReaderAndLegacyRemoteUpgrade() {
        assumeTrue(instrumentation is TrackingQualificationRunner &&
            InstrumentationRegistry.getArguments().getString("legalOfflineUpgrade") == "true")
        val prefs = app.getSharedPreferences("tracking-sync-v1", 0)
        assertTrue("Expected legacy Remote intent from the baseline APK", prefs.getBoolean("remote", false))
        val runtime = TrackingSyncRuntime.get(app)
        assertTrue(runtime.options.value.ip)
        assertFalse(runtime.options.value.remote)
        assertFalse(runtime.hasRemoteAuthorization(DEFAULT_ARQS_RELAY))
        val intent = LegalDocument.TERMS.intent(app).apply { removeExtra("document") }
        ActivityScenario.launch<LegalDocumentsActivity>(intent).use {
            compose.onNodeWithText("Terms & Privacy").assertIsDisplayed()
            for (document in LegalDocument.entries) {
                compose.onNodeWithText(document.title).performClick()
                compose.onNodeWithText("Save a copy").assertIsDisplayed()
                compose.onNodeWithText(document.bytes(app).decodeToString()).assertExists()
                compose.onNodeWithText("Back").performClick()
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
            assertTrue(runtime.checks.value.values.any { it.startsWith("Enable authorized Remote") })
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
