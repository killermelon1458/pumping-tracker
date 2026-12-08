package app.pumping

import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatus
import app.pumping.sync.preview.DEFAULT_ARQS_RELAY
import app.pumping.sync.preview.OfferKind
import app.pumping.sync.preview.SyncScreenState
import app.pumping.sync.preview.TrackingSyncOptions
import app.pumping.sync.preview.ipPeerTest
import app.pumping.sync.preview.pairingActions
import app.pumping.sync.preview.qrSteps
import app.pumping.sync.preview.relayPeerTest
import app.pumping.sync.preview.relayServerTest
import app.pumping.sync.preview.syncProgressSummary
import app.pumping.sync.preview.syncScreenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncSettingsModelTest {
    private val on = TrackingSyncOptions(enabled = true, paused = false, ip = true, remote = true, cellular = true,
        relayOrigin = DEFAULT_ARQS_RELAY, deviceName = "")
    private fun status(pairing: SyncPairing, change: (TrackingSyncStatus) -> TrackingSyncStatus = { it }) =
        change(TrackingSyncStatus(enabled = true, pairing = pairing))

    @Test fun everyStateComesFromOptionsAndTheDurablePairing() {
        fun state(options: TrackingSyncOptions, status: TrackingSyncStatus, inProgress: Boolean = false) =
            syncScreenState(options, status, inProgress)
        val off = on.copy(enabled = false)
        assertEquals(SyncScreenState.CHECKING, state(on, status(SyncPairing.UNKNOWN)))
        assertEquals(SyncScreenState.CHECKING, state(off, status(SyncPairing.UNKNOWN)))
        assertEquals(SyncScreenState.DISABLED, state(off, status(SyncPairing.ABSENT)))
        assertEquals(SyncScreenState.DISABLED_PAIRED, state(off, status(SyncPairing.PAIRED)))
        assertEquals(SyncScreenState.UNPAIRED, state(on, status(SyncPairing.ABSENT)))
        assertEquals(SyncScreenState.PAIRING, state(on, status(SyncPairing.ABSENT), inProgress = true))
        assertEquals(SyncScreenState.LINKING, state(on, status(SyncPairing.LINKING)))
        assertEquals(SyncScreenState.OPERATIONAL, state(on, status(SyncPairing.PAIRED)))
        assertEquals(SyncScreenState.OFFLINE, state(on, status(SyncPairing.PAIRED) { it.copy(offline = true) }))
        assertEquals(SyncScreenState.PAUSED, state(on.copy(paused = true), status(SyncPairing.PAIRED)))
        assertEquals(SyncScreenState.PAUSED, state(on.copy(paused = true), status(SyncPairing.ABSENT)))
        assertEquals(SyncScreenState.UNAVAILABLE, state(on, status(SyncPairing.UNAVAILABLE)))
        assertEquals(SyncScreenState.RESET_REQUIRED, state(off, status(SyncPairing.RESET_REQUIRED)))
    }

    @Test fun pairingActionsNeedAnEstablishedAbsenceRunningSyncAndAnIdentity() {
        assertTrue(pairingActions(on, status(SyncPairing.ABSENT), identityReady = true))
        assertFalse(pairingActions(on, status(SyncPairing.ABSENT), identityReady = false))
        for (pairing in SyncPairing.entries - SyncPairing.ABSENT) {
            assertFalse(pairing.name, pairingActions(on, status(pairing), identityReady = true))
        }
        assertFalse(pairingActions(on.copy(paused = true), status(SyncPairing.ABSENT), true))
        assertFalse(pairingActions(on.copy(enabled = false), status(SyncPairing.ABSENT), true))
    }

    @Test fun peerTestsNeedAPairingAndTheirConnectionWhileTheServerTestDoesNot() {
        val unpaired = status(SyncPairing.ABSENT)
        val paired = status(SyncPairing.PAIRED)
        assertFalse(ipPeerTest(on, unpaired).enabled)
        assertNotNull(ipPeerTest(on, unpaired).reason)
        assertFalse(relayPeerTest(on, unpaired).enabled)
        assertTrue(relayServerTest(on.relayOrigin).enabled)
        assertTrue(ipPeerTest(on, paired).enabled)
        assertTrue(relayPeerTest(on, paired).enabled)
        assertTrue(ipPeerTest(on, status(SyncPairing.LINKING)).enabled)
        assertFalse(ipPeerTest(on.copy(ip = false), paired).enabled)
        assertTrue(relayPeerTest(on.copy(ip = false), paired).enabled)
        assertFalse(relayPeerTest(on.copy(remote = false), paired).enabled)
        assertFalse(ipPeerTest(on.copy(paused = true), paired).enabled)
        assertFalse(relayPeerTest(on, status(SyncPairing.UNKNOWN)).enabled)
        for (address in listOf("", "http://arqs.voidpoint.us", "https://", "https://relay.example/path", "ftp://x")) {
            assertFalse(address, relayServerTest(address).enabled)
        }
        assertTrue(relayServerTest("https://relay.example:8443").enabled)
    }

    @Test fun progressSummaryNeverCallsRelayCustodySynced() {
        assertNull(syncProgressSummary(status(SyncPairing.PAIRED)))
        assertEquals("Syncing changes now…", syncProgressSummary(status(SyncPairing.PAIRED) { it.copy(transferring = true) }))
        assertEquals("1 change not yet confirmed by the paired device",
            syncProgressSummary(status(SyncPairing.PAIRED) { it.copy(pending = 1) }))
        assertEquals("3 changes not yet confirmed by the paired device · 2 held by the relay",
            syncProgressSummary(status(SyncPairing.PAIRED) { it.copy(pending = 3, custody = 2) }))
    }

    @Test fun guidedQrInstructionsTellEachDeviceWhatRemains() {
        val invitation = qrSteps(OfferKind.INVITATION)
        assertTrue(invitation.any { "Scan pairing QR" in it })
        assertTrue(invitation.last().contains("Scan response"))
        val response = qrSteps(OfferKind.RESPONSE)
        assertTrue(response.first().contains("device that showed the invitation"))
        assertTrue(response.last().contains("review the shared history"))
    }
}
