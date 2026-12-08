package app.pumping

// PT-0020 regression: adapted from the independent startup audit (cc214ca,
// docs/sync/investigations/tests/SyncStartupStateAuditTest.kt) with its defect assertions inverted, plus
// the report's §6 requirements that can run without Android Keystore.
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.Settings
import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatus
import app.pumping.sync.TrackingSyncStatusStore
import app.pumping.sync.preview.LocalPairing
import app.pumping.sync.preview.SyncScreenState
import app.pumping.sync.preview.TrackingSyncRuntime
import app.pumping.sync.preview.syncScreenState
import app.pumping.ui.compactSyncLabel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class SyncStartupStateTest {
    private val app: PumpingApp get() = ApplicationProvider.getApplicationContext()
    private val now = 1_800_000_000_000L

    private fun forgetRuntime() {
        val field = TrackingSyncRuntime::class.java.getDeclaredField("runtime").apply { isAccessible = true }
        (field.get(null) as TrackingSyncRuntime?)?.let { old ->
            (TrackingSyncRuntime::class.java.getDeclaredField("scope").apply { isAccessible = true }.get(old) as CoroutineScope).cancel()
        }
        field.set(null, null)
        TrackingSyncRuntime.localPairingOverride = null
        TrackingSyncStatusStore.publish(TrackingSyncStatus())
    }

    private fun persist(enabled: Boolean, paused: Boolean = false) = check(
        app.getSharedPreferences("tracking-sync-v1", Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", enabled).putBoolean("paused", paused).commit(),
    )

    private fun status() = TrackingSyncStatusStore.status.value
    private fun label() = compactSyncLabel(status(), now, Settings())
    private fun tableExists(name: String) = app.db.openHelper.writableDatabase
        .query("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name)).use { it.moveToFirst() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Runs main-looper work until [condition] holds; runtime work hops between IO threads and the main looper. */
    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            idle()
            if (condition()) return
            check(System.currentTimeMillis() < deadline) { "Condition not reached; status=${status()}" }
            Thread.sleep(10)
        }
    }

    @Before fun processStart() = forgetRuntime()
    @After fun cleanup() = forgetRuntime()

    /** §6.1: process start with persisted enabled sync publishes UNKNOWN, never "Pair device". */
    @Test fun runtimeCreationPublishesUnknownPairingAndWithholdsThePill() {
        persist(enabled = true)
        TrackingSyncRuntime.get(app)
        assertTrue(status().enabled)
        assertEquals(SyncPairing.UNKNOWN, status().pairing)
        assertFalse(status().paired)
        assertNull(label())
        val options = TrackingSyncRuntime.get(app).options.value
        assertEquals(SyncScreenState.CHECKING, syncScreenState(options, status(), pairingInProgress = false))
    }

    /** §6.2: the durable pairing and its freshness are published although the pass loop cannot proceed. */
    @Test fun durablePairingIsPublishedBeforeTransportWork() {
        persist(enabled = true)
        val verified = now - 90_000
        TrackingSyncRuntime.localPairingOverride = { LocalPairing(SyncPairing.PAIRED, "Partner phone", mutualAt = verified) }
        val runtime = TrackingSyncRuntime.get(app)
        // Hold the pass lock, as a background job or a slow network pass would; the first pass cannot start.
        val passLock = TrackingSyncRuntime::class.java.getDeclaredField("passLock").apply { isAccessible = true }.get(runtime) as Mutex
        runBlocking { passLock.lock() }
        try {
            runtime.setForeground("test", true)
            await { status().pairing != SyncPairing.UNKNOWN }
            assertEquals(SyncPairing.PAIRED, status().pairing)
            assertEquals(verified, status().lastSynced)
            assertEquals("Partner phone", runtime.pairedName.value)
            assertNotEquals("Pair device", label())
            assertTrue(label()!!.startsWith("Last synced"))
        } finally {
            runtime.setForeground("test", false)
            passLock.unlock()
        }
    }

    /** §6.3: a job-started process publishes the pairing before its own transport work. */
    @Test fun backgroundPassPublishesPairingFirst() {
        persist(enabled = true)
        TrackingSyncRuntime.localPairingOverride = { LocalPairing(SyncPairing.LINKING, "Partner phone") }
        val runtime = TrackingSyncRuntime.get(app)
        // The identity itself cannot open under Robolectric (no Android Keystore), which stands in for transport
        // work that never completes: the pairing must already be published when it fails.
        runCatching { runBlocking { runtime.background() } }
        assertEquals(SyncPairing.LINKING, status().pairing)
        assertEquals("Review history", label())
    }

    /** §6.4: a start failure is reported as unavailable, never as an absent pairing. */
    @Test fun startFailureIsUnavailableNotPairDevice() {
        persist(enabled = true)
        TrackingSyncRuntime.localPairingOverride = { error("identity could not be opened") }
        val runtime = TrackingSyncRuntime.get(app)
        runtime.setForeground("test", true)
        await { status().pairing != SyncPairing.UNKNOWN }
        assertEquals(SyncPairing.UNAVAILABLE, status().pairing)
        assertEquals("Sync unavailable", label())
        assertTrue(status().actionable!!.isNotBlank())
        assertEquals(SyncScreenState.UNAVAILABLE, syncScreenState(runtime.options.value, status(), false))
        // Retrying after recovery replaces the failure with the durable answer (pass loop held, as in §6.2).
        val passLock = TrackingSyncRuntime::class.java.getDeclaredField("passLock").apply { isAccessible = true }.get(runtime) as Mutex
        runBlocking { passLock.lock() }
        try {
            TrackingSyncRuntime.localPairingOverride = { LocalPairing(SyncPairing.PAIRED) }
            runtime.start()
            await { status().pairing == SyncPairing.PAIRED }
            assertEquals("Waiting for sync", label())
        } finally {
            runtime.setForeground("test", false)
            passLock.unlock()
        }
    }

    /** §6.4: the recovery fence maps to reset-required. */
    @Test fun recoveryFenceRequiresResetInsteadOfPairing() {
        persist(enabled = true)
        app.db.openHelper.writableDatabase.apply {
            execSQL("CREATE TABLE IF NOT EXISTS tracking_identity_recovery (id INTEGER PRIMARY KEY NOT NULL)")
            execSQL("INSERT OR IGNORE INTO tracking_identity_recovery VALUES (1)")
        }
        val runtime = TrackingSyncRuntime.get(app)
        assertFalse(runBlocking { runtime.refreshPairing() })
        assertEquals(SyncPairing.RESET_REQUIRED, status().pairing)
        assertEquals("Sync needs reset", label())
        assertEquals(SyncScreenState.RESET_REQUIRED, syncScreenState(runtime.options.value, status(), false))
    }

    /** §6.5: a genuine absence is still detected, here for a never-enabled install, without creating anything. */
    @Test fun neverEnabledInstallIsAbsentWithoutCreatingSynchronizationStorage() {
        persist(enabled = false)
        val runtime = TrackingSyncRuntime.get(app)
        assertTrue(runBlocking { runtime.refreshPairing() })
        assertEquals(SyncPairing.ABSENT, status().pairing)
        assertFalse(tableExists("preview_inbox"))
        assertFalse(tableExists("tracking_identity_recovery"))
        assertNull(runtime.fingerprint.value)
        assertEquals(SyncScreenState.DISABLED, syncScreenState(runtime.options.value, status(), false))
        // Enabling with a genuinely absent pairing shows the pairing prompt.
        val enabled = runtime.options.value.copy(enabled = true)
        assertEquals("Pair device", compactSyncLabel(status().copy(enabled = true), now, Settings()))
        assertEquals(SyncScreenState.UNPAIRED, syncScreenState(enabled, status(), false))
    }

    /** A local read never overwrites a state already established by a pass or an explicit action. */
    @Test fun localReadDoesNotOverrideDeterminedState() {
        persist(enabled = true)
        val runtime = TrackingSyncRuntime.get(app)
        TrackingSyncStatusStore.publish(TrackingSyncStatus(enabled = true, pairing = SyncPairing.ABSENT))
        TrackingSyncRuntime.localPairingOverride = { LocalPairing(SyncPairing.PAIRED) }
        assertTrue(runBlocking { runtime.refreshPairing() })
        assertEquals(SyncPairing.ABSENT, status().pairing)
    }

    /** Paused installations still learn their pairing for settings, without starting transport. */
    @Test fun pausedInstallReadsPairingWithoutRunning() {
        persist(enabled = true, paused = true)
        val reads = CompletableDeferred<Unit>()
        TrackingSyncRuntime.localPairingOverride = { reads.complete(Unit); LocalPairing(SyncPairing.PAIRED, "Partner phone") }
        val runtime = TrackingSyncRuntime.get(app)
        runtime.setForeground("test", true)
        await { reads.isCompleted && status().pairing != SyncPairing.UNKNOWN }
        assertEquals(SyncPairing.PAIRED, status().pairing)
        assertEquals(SyncScreenState.PAUSED, syncScreenState(runtime.options.value, status(), false))
        runtime.setForeground("test", false)
    }

    /** Disabling keeps the pairing; it is not an unpair. */
    @Test fun disableKeepsTheEstablishedPairing() {
        persist(enabled = true, paused = true)
        TrackingSyncRuntime.localPairingOverride = { LocalPairing(SyncPairing.PAIRED, "Partner phone") }
        val runtime = TrackingSyncRuntime.get(app)
        assertTrue(runBlocking { runtime.refreshPairing() })
        runBlocking { runtime.disable() }
        assertFalse(runtime.options.value.enabled)
        assertFalse(app.getSharedPreferences("tracking-sync-v1", Context.MODE_PRIVATE).getBoolean("enabled", true))
        assertEquals(SyncPairing.PAIRED, status().pairing)
        assertEquals(SyncScreenState.DISABLED_PAIRED, syncScreenState(runtime.options.value, status(), false))
    }
}
