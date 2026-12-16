package app.pumping

import app.pumping.sync.preview.ForegroundRelayActivation
import app.pumping.sync.preview.IntentSignal
import app.pumping.sync.preview.IntentState
import app.pumping.sync.preview.SyncTransport
import org.junit.Assert.*
import org.junit.Test

class TransportIntentTest {
    @Test fun onlyNewerAuthenticatedStateReplacesIntentionAndAckStaysWithinLocalRevision() {
        val unknown = IntentState().withLocal(3)
        assertTrue(unknown.allows(SyncTransport.RELAY))
        val off = unknown.withPeer(IntentSignal(4, 3, 1, 0))
        assertFalse(off.allows(SyncTransport.RELAY))
        assertTrue(off.allows(SyncTransport.IP))
        assertEquals(off, off.withPeer(IntentSignal(3, 3, 3, 999)))
        assertEquals(off, off.withPeer(IntentSignal(4, 3, 3, 0)))
        val localOff = off.withLocal(1)
        val enabled = localOff.withPeer(IntentSignal(5, 3, 3, localOff.revision))
        assertTrue(enabled.allows(SyncTransport.RELAY))
        assertEquals(1, enabled.enabled)
        assertFalse(enabled.pending)
        assertEquals(enabled, enabled.withLocal(1))
    }

    @Test fun oneActivationTokenSurvivesOverlappingActivityStartsButIsNotRenewed() {
        val activity = ForegroundRelayActivation()
        assertFalse(activity.consume())
        activity.enter()
        activity.enter()
        assertTrue(activity.consume())
        activity.enter()
        assertFalse(activity.consume())
        activity.leave()
        assertFalse(activity.consume())
        activity.enter()
        assertTrue(activity.consume())
        assertFalse(activity.consume())
    }
}
