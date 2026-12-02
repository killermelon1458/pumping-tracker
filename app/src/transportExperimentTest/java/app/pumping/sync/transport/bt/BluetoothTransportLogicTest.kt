package app.pumping.sync.transport.bt

import app.pumping.sync.transport.OpaqueFrame
import app.pumping.sync.transport.TransportException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BluetoothTransportLogicTest {
    @Test fun rendezvousRoundTripsPsmAndToken() {
        val token = byteArrayOf(1, 2, 3, 4)
        for (psm in listOf(1, 0x80, 0x1001, 0xFFFF)) {
            val (decodedPsm, decodedToken) = requireNotNull(BleRendezvous.decode(BleRendezvous.encode(psm, token)))
            assertEquals(psm, decodedPsm)
            assertArrayEquals(token, decodedToken)
        }
    }

    @Test fun rendezvousRejectsMalformedAndBeaconHints() {
        assertNull(BleRendezvous.decode(null))
        assertNull(BleRendezvous.decode(ByteArray(6)))
        assertNull(BleRendezvous.decode(byteArrayOf(2, 0, 1, 0, 0, 0, 0)))
        val beacon = BleRendezvous.encodeBeacon(byteArrayOf(9, 9, 9, 9))
        assertNull("A beacon has no listener and must not yield a connectable hint", BleRendezvous.decode(beacon))
        assertTrue(BleRendezvous.isBeacon(beacon))
        assertFalse(BleRendezvous.isBeacon(BleRendezvous.encode(0x81, byteArrayOf(9, 9, 9, 9))))
        assertTrue(runCatching { BleRendezvous.encode(0, ByteArray(4)) }.isFailure)
        assertTrue(runCatching { BleRendezvous.encode(0x10000, ByteArray(4)) }.isFailure)
    }

    @Test fun rendezvousTokensAreFresh() {
        val tokens = (1..64).map { BleRendezvous.newToken().toList() }.toSet()
        assertTrue(tokens.size > 60)
    }

    @Test fun probeVerifiesEchoAndAckAndRejectsTampering() {
        for (echo in listOf(true, false)) {
            val request = BtProbe.request(1_207, echo)
            val reply = BtProbe.reply(request)
            assertTrue(BtProbe.verify(request, reply))
            val tampered = reply.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
            assertFalse(BtProbe.verify(request, tampered))
        }
        assertTrue(runCatching { BtProbe.reply("XE".encodeToByteArray()) }.exceptionOrNull() is TransportException)
    }

    @Test fun trialStatsUseNearestRankAndCountFailures() {
        val stats = TrialStats.of((1..10).map { it * 10L }, failures = 2)
        assertEquals(12, stats.n)
        assertEquals(2, stats.failures)
        assertEquals(50L, stats.medianMs)
        assertEquals(90L, stats.p90Ms)
        assertEquals(100L, stats.maxMs)
        assertNull(TrialStats.of(emptyList(), 1).medianMs)
    }

    @Test fun deadlinesCoverTheLargestFrameAtTheRateFloor() {
        val worst = BluetoothStream.deadlineFor(OpaqueFrame.MAX_BYTES)
        assertTrue(worst > 8_000 + OpaqueFrame.MAX_BYTES / 30_000 * 1_000L) // measured ~30 KiB/s still fits
        assertEquals(8_000L, BluetoothStream.deadlineFor(0))
    }

    @Test fun goodputCountsBothDirections() {
        assertEquals(2.0, ExchangeSample(1_024, 1_024, 1_000, true).kibPerSecond!!, 1e-9)
        assertNull(ExchangeSample(1_024, 0, 1_000, false).kibPerSecond)
    }

    @Test fun offerEchoesOnlyItsRequestTokenAndNeverParsesAsRequest() {
        val token = byteArrayOf(1, 2, 3, 4)
        val offer = BleRendezvous.encodeOffer(0x00BE, token)
        assertEquals(8, offer.size)
        assertEquals(0x00BE, BleRendezvous.parseOffer(offer, token))
        assertNull(BleRendezvous.parseOffer(offer, byteArrayOf(1, 2, 3, 5)))
        // An offer is not a version-1 hint or a version-2 request, so it can neither wake nor be dialled as one.
        assertNull(BleRendezvous.parse(offer))
        val request = BleRendezvous.encodeRequest(BleRendezvous.FLAG_L2CAP, 0x00BE, token)
        assertNull(BleRendezvous.parseOffer(request, token))
        assertNull(BleRendezvous.parseOffer(offer.copyOf(7), token))
        assertNull(BleRendezvous.parseOffer(byteArrayOf(3, 0, 0, 0) + token, token))
        assertNull(BleRendezvous.parseOffer(byteArrayOf(3, 1, 0, 0x10) + token, token))
    }
}
