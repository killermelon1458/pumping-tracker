package app.pumping

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.pumping.sync.preview.RelayDeletion
import app.pumping.sync.preview.RelayDeletionState
import app.pumping.sync.preview.TrackingSyncRuntime
import app.pumping.sync.syncHash
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import us.voidpoint.arqs.IdentityDeleteResult

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class RelayDeletionStateTest {
    private val origin = "https://relay.example.test"
    private val node = UUID.randomUUID()
    private val endpoint = UUID.randomUUID()
    private val app: PumpingApp get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = app.getSharedPreferences("synthetic-arqs-route-track" +
        syncHash(origin).take(11), Context.MODE_PRIVATE)
    private fun state() = RelayDeletionState(prefs)

    private fun result(deleted: Boolean = true, id: UUID = node) =
        IdentityDeleteResult(deleted, id, 1, 1, 2, 1, 1, 1, 1)

    @Test fun survivesLostReplyAndRejectedRetryWithoutClearingCredentialOrFence() = runBlocking {
        state().begin(origin, node, endpoint)
        for (failure in listOf("lost reply after commit", "401 invalid key", "403 revoked", "404 unsupported", "malformed response")) {
            assertTrue(runCatching { state().confirm(origin, node, endpoint) { throw IOException(failure) } }.isFailure)
            assertEquals(RelayDeletion.PENDING, state().status)
            assertFalse(prefs.getBoolean("enabled", true))
        }
        assertTrue(runCatching { state().allowRegistration() }.isFailure)
        assertTrue(runCatching { state().finish { error("Deletion is still unconfirmed") } }.isFailure)
    }

    @Test fun refusesWrongServerRegistrationAndUnmatchedResponse() = runBlocking {
        state().begin(origin, node, endpoint)
        var requests = 0
        for ((server, id) in listOf("https://wrong.example.test" to node, origin to UUID.randomUUID())) {
            assertTrue(runCatching { state().confirm(server, id, endpoint) { requests++; result() } }.isFailure)
        }
        assertEquals(0, requests)
        assertFalse(state().confirm(origin, node, endpoint) { result(id = UUID.randomUUID()) })
        assertFalse(state().confirm(origin, node, endpoint) { result(deleted = false) })
        assertEquals(RelayDeletion.PENDING, state().status)
    }

    @Test fun confirmationPrecedesRestartableLocalCleanup() = runBlocking {
        prefs.edit().putString("peer:test", "synthetic-route").commit()
        state().begin(origin, node, endpoint)
        assertTrue(state().confirm(origin, node, endpoint) { result() })
        assertTrue(runCatching { state().finish { throw IOException("interrupted cleanup") } }.isFailure)
        assertEquals(RelayDeletion.CONFIRMED, state().status)
        assertTrue(prefs.contains("peer:test"))
        var requests = 0
        assertTrue(runCatching { state().confirm(origin, node, endpoint) { requests++; result() } }.isFailure)
        assertEquals(0, requests)
        state().finish { assertEquals(endpoint, it) }
        assertEquals(RelayDeletion.DELETED, state().status)
        assertFalse(prefs.contains("peer:test"))
        state().allowRegistration()
        assertEquals(RelayDeletion.NONE, state().status)
        assertFalse(prefs.getBoolean("enabled", false))
    }

    @Test fun restartWithOldRemotePreferenceStillFencesRemoteOnlyAndCombinedModes() {
        state().begin(origin, node, endpoint)
        val settings = app.getSharedPreferences("tracking-sync-v1", Context.MODE_PRIVATE)
        val runtimeConstructor = TrackingSyncRuntime::class.java.getDeclaredConstructor(PumpingApp::class.java)
            .apply { isAccessible = true }
        for (ip in listOf(false, true)) {
            check(settings.edit().putString("relay", origin).putBoolean("enabled", true)
                .putBoolean("remote", true).putBoolean("ip", ip).commit())
            val runtime = runtimeConstructor.newInstance(app)
            assertEquals(RelayDeletion.PENDING, runtime.relayDeletion.value)
            assertFalse(runtime.options.value.remote)
            assertEquals(ip, runtime.options.value.ip)
            assertEquals(ip, runtime.options.value.running)
        }
    }
}
