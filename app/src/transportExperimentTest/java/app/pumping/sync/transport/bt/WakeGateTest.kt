package app.pumping.sync.transport.bt

import app.pumping.sync.transport.bt.WakeGate.Decision
import app.pumping.sync.transport.session.SessionWire
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WakeGateTest {
    private val t0 = 1_800_000_000_000L

    @Test fun disabledRejectsBeforeAnythingElse() {
        val gate = WakeGate()
        assertEquals(Decision.DISABLED, gate.decide(false, "aa", t0))
        assertEquals(Decision.ACCEPT, gate.decide(true, "aa", t0))
        assertEquals(Decision.DISABLED, gate.decide(false, "bb", t0 + 60_000))
    }

    @Test fun repeatedTokenIsSuppressedAndForgottenLater() {
        val gate = WakeGate()
        assertEquals(Decision.ACCEPT, gate.decide(true, "aa", t0))
        gate.finish(true, t0 + 1_000)
        assertEquals(Decision.DUPLICATE, gate.decide(true, "aa", t0 + 30_000))
        assertEquals(Decision.ACCEPT, gate.decide(true, "aa", t0 + WakeGate.TOKEN_MEMORY_MS + 1))
    }

    @Test fun successCoalescesAndFailuresBackOffExponentiallyWithACap() {
        val gate = WakeGate()
        assertEquals(Decision.ACCEPT, gate.decide(true, "a", t0))
        gate.finish(true, t0)
        assertEquals(Decision.COOLDOWN, gate.decide(true, "b", t0 + 4_000))
        assertEquals(Decision.ACCEPT, gate.decide(true, "c", t0 + 5_001))
        var now = t0 + 5_001
        var expected = WakeGate.FAILURE_BACKOFF_MS
        repeat(8) { i ->
            gate.finish(false, now)
            assertEquals(Decision.COOLDOWN, gate.decide(true, "x$i", now + expected - 1))
            now += expected
            assertEquals(Decision.ACCEPT, gate.decide(true, "y$i", now))
            expected = minOf(WakeGate.MAX_BACKOFF_MS, expected * 2)
        }
        gate.finish(true, now)
        assertEquals(0, gate.failures())
    }

    @Test fun hourlyBudgetBoundsFlooding() {
        val gate = WakeGate()
        var now = t0
        repeat(WakeGate.MAX_SESSIONS_PER_HOUR) {
            assertEquals(Decision.ACCEPT, gate.decide(true, "t$it", now))
            gate.finish(true, now)
            now += WakeGate.SUCCESS_COOLDOWN_MS
        }
        assertEquals(Decision.BUDGET, gate.decide(true, "over", now))
        assertEquals(Decision.ACCEPT, gate.decide(true, "later", now + 3_600_000))
    }

    @Test fun stateSurvivesEncodingAndToleratesCorruptionAndClockSkew() {
        val gate = WakeGate()
        gate.decide(true, "aa", t0)
        gate.finish(false, t0)
        val copy = WakeGate.decode(gate.encode())
        assertEquals(Decision.COOLDOWN, copy.decide(true, "bb", t0 + 1))
        assertEquals(Decision.ACCEPT, WakeGate.decode("not json").decide(true, "aa", t0))
        // A clock that moved back by a day must not leave the gate stuck in cooldown.
        assertEquals(Decision.ACCEPT, copy.decide(true, "cc", t0 - 86_400_000L))
    }

    @Test fun inFlightSessionIsBusy() = assertEquals(Decision.BUSY, WakeGate().decide(true, "aa", t0, inFlight = true))

    @Test fun tokenMemoryIsBoundedUnderFlood() {
        val gate = WakeGate()
        repeat(500) { gate.decide(true, "f$it", t0 + it) }
        assertTrue(gate.encode().length < 8_000)
    }

    @Test fun syncRequestAdvertRoundTripsAndRejectsMalformed() {
        val token = byteArrayOf(5, 6, 7, 8)
        val both = BleRendezvous.parse(BleRendezvous.encodeRequest(BleRendezvous.FLAG_L2CAP or BleRendezvous.FLAG_LAN, 0x85, token))!!
        assertEquals(2, both.version)
        assertTrue(both.l2cap && both.lan)
        assertEquals(0x85, both.psm)
        assertArrayEquals(token, both.token)
        val lanOnly = BleRendezvous.parse(BleRendezvous.encodeRequest(BleRendezvous.FLAG_LAN, 0, token))!!
        assertTrue(lanOnly.lan && !lanOnly.l2cap)
        assertNull("LAN-only request is not a connectable hint", BleRendezvous.decode(BleRendezvous.encodeRequest(BleRendezvous.FLAG_LAN, 0, token)))
        assertNull(BleRendezvous.parse(byteArrayOf(2, 4, 0, 0, 1, 2, 3, 4))) // unknown flag
        assertNull(BleRendezvous.parse(byteArrayOf(2, 1, 0, 0, 1, 2, 3, 4))) // L2CAP without PSM
        assertNull(BleRendezvous.parse(byteArrayOf(2, 2, 0, 9, 1, 2, 3, 4))) // PSM without L2CAP
        assertNull(BleRendezvous.parse(byteArrayOf(3, 1, 0, 9, 1, 2, 3, 4)))
        assertTrue(runCatching { BleRendezvous.encodeRequest(BleRendezvous.FLAG_L2CAP, 0, token) }.isFailure)
    }

    @Test fun sessionWireFramesOpsAndPayloads() {
        val frame = SessionWire.frame(SessionWire.DELIVER, byteArrayOf(9, 8))
        assertEquals(SessionWire.DELIVER, SessionWire.op(frame))
        assertArrayEquals(byteArrayOf(9, 8), SessionWire.payload(frame))
        assertTrue(runCatching { SessionWire.op(ByteArray(0)) }.isFailure)
    }

    /**
     * Worst-case background cost of forged wake requests (anyone can advertise one). Every forged request carries
     * a fresh token, arrives every 2 s for 24 h, and its accepted session fails after the full session budget.
     * Each accepted session would spend expedited-job quota (documented: 10 min a day in the frequent and rare
     * buckets, 15 min working set, 30 min active). The gate must keep the forged spend bounded; this pins the
     * bound so a gate change that loosens it is noticed. Measured with today's constants: see the assertion.
     */
    @Test fun forgedFloodSpendIsBoundedByFailureBackoff() {
        val gate = WakeGate()
        var now = t0
        var accepted = 0
        var busyUntil = 0L
        var n = 0
        while (now < t0 + 24 * 3_600_000L) {
            if (now >= busyUntil && gate.decide(true, "forged${n++}", now) == Decision.ACCEPT) {
                accepted++
                busyUntil = now + BleWake.SESSION_BUDGET_MS
                gate.finish(false, busyUntil)
            }
            now += 2_000
        }
        val spentMinutes = accepted * BleWake.SESSION_BUDGET_MS / 60_000.0
        // After the backoff reaches its 10-minute cap, about 6 forged sessions an hour get through.
        assertTrue("accepted=$accepted spent=${spentMinutes}min", accepted in 140..150)
        // That is about 48 minutes of session time a day: more than any bucket's documented expedited quota, so a
        // sustained forged flood can exhaust it. The receiver then falls back to the broadcast window (L2CAP still
        // works there; LAN under Battery Saver does not). See BLE_ASSISTED_SYNC_QUALIFICATION, quota section.
        assertTrue(spentMinutes > 30)
    }

    @Test fun repeatedFailuresStopSpendingExpeditedQuotaUntilASuccess() {
        val gate = WakeGate()
        var now = t0
        repeat(WakeGate.FAILED_EXPEDITED_PER_DAY) {
            assertTrue(gate.expeditedAllowed(now))
            gate.finish(false, now)
            now += 60_000
        }
        assertEquals(false, gate.expeditedAllowed(now))
        // Survives the process death between wakes.
        assertEquals(false, WakeGate.decode(gate.encode()).expeditedAllowed(now))
        // A day later the oldest failures have aged out.
        assertTrue(gate.expeditedAllowed(t0 + 24 * 3_600_000L + 1))
        // A genuine (successful) session restores expedited execution at once.
        gate.finish(true, now)
        assertTrue(gate.expeditedAllowed(now))
    }

    @Test fun forgedFloodQuotaSpendWithProtection() {
        val gate = WakeGate()
        var now = t0
        var expedited = 0
        var busyUntil = 0L
        var n = 0
        while (now < t0 + 24 * 3_600_000L) {
            if (now >= busyUntil) {
                val allowed = gate.expeditedAllowed(now)
                if (gate.decide(true, "forged${n++}", now) == Decision.ACCEPT) {
                    if (allowed) expedited++
                    busyUntil = now + BleWake.SESSION_BUDGET_MS
                    gate.finish(false, busyUntil)
                }
            }
            now += 2_000
        }
        // At most the protection threshold of forged sessions a day spend expedited quota (about 3 min).
        assertTrue("expedited=$expedited", expedited <= WakeGate.FAILED_EXPEDITED_PER_DAY + 1)
        assertTrue(expedited * BleWake.SESSION_BUDGET_MS / 60_000.0 < 5)
    }
}
