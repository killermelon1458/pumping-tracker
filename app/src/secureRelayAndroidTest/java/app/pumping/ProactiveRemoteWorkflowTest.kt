package app.pumping

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.data.Session
import app.pumping.observability.LocalObservability
import app.pumping.sync.preview.DEFAULT_ARQS_RELAY
import app.pumping.sync.preview.RelayDeletion
import app.pumping.sync.preview.TrackingSynchronizationActivity
import app.pumping.sync.preview.TrackingSyncRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ProactiveRemoteWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as PumpingApp
    private val args get() = InstrumentationRegistry.getArguments()

    private fun requireScenario(name: String) {
        assumeTrue(instrumentation is TrackingQualificationRunner && args.getString("proactiveScenario") == name)
    }

    private fun node(text: String) = compose.onNodeWithText(text)
    private fun waitFor(text: String) = compose.waitUntil(20_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun accept() {
        for (choice in listOf("Agree to the hosted Terms of Service", "Authorize collection for Remote", "Authorize sharing for Remote")) {
            compose.onNodeWithContentDescription(choice).performScrollTo().assertIsOff().performClick()
        }
        node("Accept and continue").assertIsEnabled().performClick()
    }

    @Test fun localSetupThenExplicitServerCheck() {
        requireScenario("setup")
        val runtime = TrackingSyncRuntime.get(app)
        ActivityScenario.launch(TrackingSynchronizationActivity::class.java).use {
            waitFor("Enable synchronization and pair")
            compose.onNodeWithContentDescription("Local network (IP)").assertIsOn()
            compose.onNodeWithContentDescription("Remote synchronization").assertIsOn()
            node("Enable synchronization and pair").performScrollTo().performClick()
            waitFor("Enable remote synchronization")
            node("Accept and continue").assertIsNotEnabled()
            node("Cancel").performClick()
            assertFalse(runtime.options.value.enabled)
            node("Enable synchronization and pair").performScrollTo().performClick()
            node("Continue with local only").performClick()
            compose.waitUntil(20_000) { runtime.options.value.enabled }
            assertTrue(runtime.options.value.ip)
            assertFalse(runtime.options.value.remote)
            assertFalse(runtime.canDeleteRelay.value)
            node("Advanced").performScrollTo().performClick()
            node("Test relay server").performScrollTo().performClick()
            waitFor("Enable remote synchronization")
            assertFalse(runtime.hasRemoteAuthorization(DEFAULT_ARQS_RELAY))
            node("Cancel").performClick()
            compose.onNodeWithContentDescription("Remote synchronization").performScrollTo().performClick()
            waitFor("Enable remote synchronization")
            accept()
            compose.waitUntil(30_000) { runtime.options.value.effectiveRemote }
            compose.waitUntil(30_000) { runtime.canDeleteRelay.value }
        }
    }

    @Test fun legacyMainLaunchAndSafePause() {
        requireScenario("legacy")
        val runtime = TrackingSyncRuntime.get(app)
        val origin = runtime.options.value.relayOrigin
        assertTrue(runtime.options.value.remote)
        assertFalse(runtime.options.value.effectiveRemote)
        val fingerprint = runBlocking {
            runtime.refreshPairing()
            runtime.fingerprint.value
        }
        val paired = args.getString("paired") == "true"
        if (paired) {
            assertNotNull(fingerprint)
            assertTrue(runBlocking { runtime.hasRelayRoute() })
            assertTrue(runtime.canDeleteRelay.value)
            assertFalse(runtime.options.value.ip)
        }
        app.observability.setAnalytics(true)
        app.observability.clear(LocalObservability.Stream.CONNECTIONS)
        if (!runtime.options.value.ip) assertFalse(runBlocking { runtime.background() })
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("Updated Terms & Privacy")
            node("Decline and delete relay data").performClick()
            if (runtime.canDeleteRelay.value) {
                waitFor("Delete relay data?")
                node("Cancel").performClick()
                waitFor("Updated Terms & Privacy")
                assertTrue(runtime.canDeleteRelay.value)
            } else {
                waitFor("Continue")
                node("Continue").performClick()
                return@use
            }
            node("Pause Remote and continue").performClick()
            assertTrue(runtime.options.value.remote)
            assertFalse(runtime.options.value.effectiveRemote)
            assertTrue(runtime.canDeleteRelay.value)
            assertEquals(fingerprint, runtime.fingerprint.value)
        }
        assertFalse(runtime.needsRemoteUpdate())
        assertTrue(runtime.options.value.remote)
        assertFalse(app.observability.connectionSummary().contains("ARQS"))
    }

    @Test fun acceptFromPairedSynchronization() {
        requireScenario("resume")
        val runtime = TrackingSyncRuntime.get(app)
        val dataset = runBlocking { app.repository.sync.localState().dataset }
        assertTrue(runBlocking { runtime.refreshPairing() && runtime.hasRelayRoute() })
        val fingerprint = runtime.fingerprint.value
        ActivityScenario.launch(TrackingSynchronizationActivity::class.java).use {
            waitFor("Review Remote authorization")
            node("Review Remote authorization").performScrollTo().performClick()
            accept()
            compose.waitUntil(30_000) { runtime.options.value.effectiveRemote }
            assertTrue(runBlocking { runtime.hasRelayRoute() })
            assertEquals(fingerprint, runtime.fingerprint.value)
            assertEquals(dataset, runBlocking { app.repository.sync.localState().dataset })
        }
    }

    @Test fun pairedConvergence() = runBlocking<Unit> {
        requireScenario("exchange")
        val mine = checkNotNull(args.getString("mutation"))
        val other = if (mine == "test-upgraded") "test-older" else "test-upgraded"
        ActivityScenario.launch(MainActivity::class.java).use {
            val start = if (mine == "test-upgraded") 1_706_000_000_000L else 1_708_000_000_000L
            app.repository.saveSession(Session(id = mine, start = start, end = start + 60_000L, activeSeconds = 60, volume = 21_000))
            withTimeout(90_000) {
                while (app.repository.dao.session(other) == null) delay(500)
            }
            assertNotNull(app.repository.dao.session(mine))
        }
    }

    @Test fun cleanup() = runBlocking<Unit> {
        requireScenario("cleanup")
        val runtime = withContext(Dispatchers.Main) { TrackingSyncRuntime.get(app) }
        if (runtime.canDeleteRelay.value) {
            runtime.deleteRelayData(runtime.options.value.relayOrigin)
            assertEquals(RelayDeletion.DELETED, runtime.relayDeletion.value)
            assertFalse(runtime.canDeleteRelay.value)
        }
    }
}
