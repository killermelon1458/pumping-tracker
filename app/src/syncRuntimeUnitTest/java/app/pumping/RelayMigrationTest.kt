package app.pumping

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.pumping.legal.RemoteAuthorizationStore
import app.pumping.sync.preview.DEFAULT_ARQS_RELAY
import app.pumping.sync.preview.PreviewRelayPort
import app.pumping.sync.preview.RelayDeletion
import app.pumping.sync.preview.RelayHint
import app.pumping.sync.preview.RelayRegistration
import app.pumping.sync.preview.RelayServerChange
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.preview.TrackingSyncRuntime
import java.util.UUID
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import us.voidpoint.arqs.e2ee.RelationshipId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class RelayMigrationTest {
    private val app: PumpingApp get() = ApplicationProvider.getApplicationContext()
    private val custom = "https://relay.example.test:8443"

    private class Relay(val origin: String, var registered: Boolean) : PreviewRelayPort {
        var phase = RelayDeletion.NONE
        var deleteConfirms = true
        var reachable = true
        var registrationUsable = true
        var healthCalls = 0
        var deletionCalls = 0
        var ordinary = 0
        var disableCalls = 0
        override val routeChanges = emptyFlow<Unit>()
        override fun registration() = when (phase) {
            RelayDeletion.PENDING -> RelayRegistration.DELETION_PENDING
            RelayDeletion.CONFIRMED -> RelayRegistration.DELETION_CONFIRMED
            RelayDeletion.DELETED -> RelayRegistration.DELETED
            RelayDeletion.NONE -> if (registered) RelayRegistration.RETAINED else RelayRegistration.NEVER
        }
        override fun deletion() = phase
        override fun hasRegistration() = registered && registrationUsable
        override suspend fun configuredOrigin() = origin
        override suspend fun checkServer(server: String): Boolean {
            assertEquals(origin, server)
            healthCalls++
            return reachable
        }
        override suspend fun beginDeletion(origin: String) {
            assertEquals(this.origin, origin)
            assertTrue(registered)
            phase = RelayDeletion.PENDING
        }
        override suspend fun confirmDeletion(origin: String): Boolean {
            assertEquals(this.origin, origin)
            deletionCalls++
            if (deleteConfirms) phase = RelayDeletion.CONFIRMED
            return deleteConfirms
        }
        override suspend fun finishDeletion(discardAttempts: suspend (UUID) -> Unit) {
            assertEquals(RelayDeletion.CONFIRMED, phase)
            registered = false
            phase = RelayDeletion.DELETED
        }
        override fun enabled() = false
        override suspend fun enable(server: String, retryUnconfirmed: Boolean) { ordinary++ }
        override suspend fun disable() { disableCalls++ }
        override fun hasRoute(peer: RelationshipId) = false
        override suspend fun invite(): RelayHint? = null
        override suspend fun approve(peer: RelationshipId, hint: RelayHint?, responding: Boolean): RelayHint? = null
        override suspend fun cycle(replica: SecurePreview, submitPending: Boolean, pollInbox: Boolean, checkProgress: Boolean): Boolean {
            ordinary++
            return false
        }
    }

    private fun runtime(old: Relay, other: Relay, remote: Boolean, ip: Boolean, authorized: Boolean = true): TrackingSyncRuntime {
        val authorization = RemoteAuthorizationStore(app, allowDevelopmentGrants = true)
        if (authorized) {
            for (origin in listOf(old.origin, other.origin)) {
                authorization.grant(origin, terms = origin == DEFAULT_ARQS_RELAY, collection = true, sharing = true)
            }
        }
        val prefs = app.getSharedPreferences("tracking-sync-v1", Context.MODE_PRIVATE)
        check(prefs.edit().putString("relay", old.origin).putBoolean("remote", remote)
            .putBoolean("enabled", true).putBoolean("ip", ip).commit())
        return TrackingSyncRuntime(app, authorization) {
            if (it == old.origin) old else other.also { server -> assertEquals(server.origin, it) }
        }
    }

    @Test fun legacyRemoteIntentCannotReachEitherRelayButExplicitDeletionCan() = runBlocking {
        val old = Relay(DEFAULT_ARQS_RELAY, registered = true)
        val other = Relay(custom, registered = false)
        val runtime = runtime(old, other, remote = true, ip = false, authorized = false)
        assertTrue(runtime.options.value.remote)
        assertFalse(runtime.options.value.effectiveRemote)
        runtime.configure(runtime.options.value.copy(cellular = false))
        assertTrue(app.getSharedPreferences("tracking-sync-v1", Context.MODE_PRIVATE).getBoolean("remote", false))
        assertTrue(old.registered)
        runtime.requestNow()
        assertFalse(runtime.background())
        runtime.testRelayServer()
        runtime.testRelayServer(other.origin)
        assertTrue(runCatching { runtime.retryRelay() }.isFailure)
        assertTrue(runCatching { runtime.testConnection(remote = true) }.isFailure)
        assertTrue(runCatching { runtime.changeRelayServer(old.origin, other.origin) }.isFailure)
        assertEquals(0, old.healthCalls + other.healthCalls + old.ordinary + other.ordinary)
        assertEquals(0, old.deletionCalls + other.deletionCalls)

        runtime.deleteRelayData(old.origin)
        assertEquals(1, old.deletionCalls)
        assertEquals(RelayDeletion.DELETED, old.phase)
        assertEquals(0, old.healthCalls + other.healthCalls + old.ordinary + other.ordinary + other.deletionCalls)
    }

    @Test fun authorizationIsPerOriginAndWithdrawalClosesOrdinaryRequests() = runBlocking {
        val old = Relay(DEFAULT_ARQS_RELAY, registered = true)
        val other = Relay(custom, registered = false)
        val runtime = runtime(old, other, remote = false, ip = true, authorized = false)
        runtime.authorizeRemote(old.origin, terms = true, collection = true, sharing = true)
        assertFalse(runtime.options.value.remote)
        assertFalse(runtime.hasRemoteAuthorization(other.origin))
        runtime.configure(runtime.options.value.copy(remote = true))
        runtime.testRelayServer()
        assertEquals(1, old.healthCalls)
        runtime.withdrawRemoteAuthorization()
        assertTrue(runtime.options.value.ip)
        assertFalse(runtime.options.value.remote)
        assertFalse(runtime.hasRemoteAuthorization(old.origin))
        assertTrue(old.registered)
        runtime.testRelayServer()
        assertTrue(runCatching { runtime.retryRelay() }.isFailure)
        assertEquals(1, old.healthCalls)
        assertEquals(0, old.deletionCalls + other.healthCalls + old.ordinary + other.ordinary)
    }

    @Test fun unresolvedDeletionKeepsSelectionAndOldCredentialAcrossRestart() = runBlocking {
        val old = Relay(DEFAULT_ARQS_RELAY, registered = true)
        val other = Relay(custom, registered = false)
        var runtime = runtime(old, other, remote = true, ip = true)
        old.deleteConfirms = false
        assertEquals(RelayServerChange.CLEANUP_REQUIRED, runtime.changeRelayServer(old.origin, other.origin))
        assertEquals(old.origin, runtime.options.value.relayOrigin)
        assertTrue(runtime.options.value.running)
        assertFalse(runtime.options.value.remote)
        assertTrue(old.registered)
        assertEquals(0, other.ordinary)
        assertEquals(0, other.deletionCalls)

        // Restart with stale saved enabled-remote intent. The persisted old-slot fence wins.
        runtime = runtime(old, other, remote = true, ip = true)
        assertFalse(runtime.options.value.remote)
        assertTrue(runtime.options.value.ip)
        old.deleteConfirms = true
        assertEquals(RelayServerChange.CHANGED, runtime.changeRelayServer(old.origin, other.origin))
        assertEquals(other.origin, runtime.options.value.relayOrigin)
        assertFalse(runtime.options.value.remote)
        assertEquals(RelayDeletion.DELETED, old.phase)
        assertEquals(2, old.deletionCalls)
        assertEquals(0, other.ordinary)
    }

    @Test fun unavailableDestinationLeavesOldRegistrationAndRemoteIntentUntouched() = runBlocking {
        val old = Relay(custom, registered = true)
        val other = Relay(DEFAULT_ARQS_RELAY, registered = false)
        val runtime = runtime(old, other, remote = true, ip = false)
        other.reachable = false
        assertEquals(RelayServerChange.DESTINATION_UNREACHABLE, runtime.changeRelayServer(old.origin, other.origin))
        assertTrue(runtime.options.value.running && runtime.options.value.remote)
        assertEquals(old.origin, runtime.options.value.relayOrigin)
        assertEquals(0, old.deletionCalls)
        assertTrue(old.registered)
    }

    @Test fun customToDefaultKeepsRemoteOffAndSameOriginMakesNoRequests() = runBlocking {
        val old = Relay(custom, registered = true)
        val target = Relay(DEFAULT_ARQS_RELAY, registered = true)
        val runtime = runtime(old, target, remote = false, ip = true)
        assertEquals(RelayServerChange.CHANGED, runtime.changeRelayServer(old.origin, "https://RELAY.example.test:8443/"))
        assertEquals(0, old.deletionCalls)
        assertEquals(0, target.healthCalls)
        assertEquals(RelayServerChange.CHANGED, runtime.changeRelayServer(old.origin, target.origin))
        assertFalse(runtime.options.value.remote)
        assertTrue(runtime.options.value.ip)
        assertEquals(target.origin, runtime.options.value.relayOrigin)
        assertTrue(target.registered)
        assertEquals(0, target.deletionCalls)
        assertTrue(target.disableCalls > 0)
        assertEquals(0, target.ordinary)
    }
}
