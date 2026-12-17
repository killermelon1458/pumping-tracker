package app.pumping

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.Backup
import app.pumping.legal.HOSTED_RELAY_ORIGIN
import app.pumping.legal.LegalDocument
import app.pumping.legal.RemoteAuthorizationStore
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class RemoteAuthorizationTest {
    private val app: PumpingApp get() = ApplicationProvider.getApplicationContext()
    private fun store() = RemoteAuthorizationStore(app, allowDevelopmentGrants = true)

    @Test fun separateChoicesScopeRevisionRestartAndWithdrawal() {
        val hosted = HOSTED_RELAY_ORIGIN
        val custom = "https://relay.example.test:8443"
        val state = store()
        assertFalse(state.allows(hosted))
        assertTrue(runCatching { state.grant(hosted, false, true, true) }.isFailure)
        assertTrue(runCatching { state.grant(hosted, true, false, true) }.isFailure)
        assertTrue(runCatching { state.grant(hosted, true, true, false) }.isFailure)
        assertTrue(runCatching { state.grant(custom, true, true, true) }.isFailure)
        assertFalse(state.allows(hosted))
        state.grant(hosted, true, true, true)
        assertTrue(store().allows(hosted))
        assertFalse(store().allows(custom))
        assertFalse(RemoteAuthorizationStore(app, allowDevelopmentGrants = false).allows(hosted))
        state.grant(custom, false, true, true)
        assertFalse(store().allows("https://relay.example.test"))
        val prefs = app.getSharedPreferences("remote-service-authorization", Context.MODE_PRIVATE)
        check(prefs.edit().putString("revision:$hosted", "previous-disclosure").commit())
        assertFalse(store().allows(hosted))
        assertTrue(store().allows(custom))
        state.withdraw(custom)
        assertFalse(store().allows(custom))
        assertTrue(prefs.getLong("withdrawn:$custom", 0L) > 0L)
    }

    @Test fun packagedDraftsMatchOwnerBytesAndAuthorizationIsOutsideBackup() = runBlocking {
        val digests = listOf(
            "185b3c790c0f4f81b117aa2e35f495e5c817ed37ec5d876bc4532c1fad010e8d",
            "dc41a82e5624485c7cfe0611900198daefc6f232d560deb9306c78c81ecb9768",
            "03c0e1c5f251b5c6312976fa173cdd1f45850d169dd72f78aed150f4a7c5c296",
        )
        assertEquals(digests, LegalDocument.entries.map { document ->
            MessageDigest.getInstance("SHA-256").digest(document.bytes(app)).joinToString("") { "%02x".format(it) }
        })
        val origin = "https://private-backup-marker.example.test"
        store().grant(origin, false, true, true)
        val backup = Backup(app.repository, app.settings).export()
        assertFalse(backup.contains(origin))
        assertFalse(backup.contains("custom-draft-v1"))
        assertFalse(backup.contains("remote-service-authorization"))
    }
}
