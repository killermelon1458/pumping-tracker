package app.pumping

import app.pumping.sync.preview.RelayInboxSlice
import app.pumping.sync.preview.drainMutedRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun foregroundDrainContinuesUntilEmptyThenWaitsAndRetriesFailuresWithBackoff() = runTest {
        val checks = mutableListOf<Long>()
        val worker = launch {
            drainMutedRelay {
                checks += testScheduler.currentTime
                when (checks.size) {
                    in 1..12 -> RelayInboxSlice.PROGRESSED
                    13 -> RelayInboxSlice.EMPTY
                    14, 15 -> RelayInboxSlice.RETRY
                    else -> RelayInboxSlice.EMPTY
                }
            }
        }
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals((0L..1_500L step 125L).toList(), checks)
        advanceTimeBy(119_999L)
        assertEquals(13, checks.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(121_500L, checks.last())
        advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(listOf(121_500L, 123_500L, 127_500L), checks.takeLast(3))
        worker.cancelAndJoin()
        advanceTimeBy(150_000L)
        assertEquals(16, checks.size)
    }
}
