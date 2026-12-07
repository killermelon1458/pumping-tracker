package app.pumping

import app.pumping.sync.transport.CombinedIpRetry
import org.junit.Assert.*
import org.junit.Test

class CombinedIpRetryTest {
    @Test fun relayAvailabilityAllowsBoundedCooldownWithoutSuppressingIpOnlyWork() {
        val retry = CombinedIpRetry()
        assertTrue(retry.mayAttempt(0, relayReady = true))
        retry.unavailable(0)
        assertFalse(retry.mayAttempt(4_999, relayReady = true))
        assertTrue(retry.mayAttempt(4_999, relayReady = false))
        assertTrue(retry.mayAttempt(5_000, relayReady = true))
        retry.unavailable(5_000)
        assertFalse(retry.mayAttempt(14_999, relayReady = true))
        assertTrue(retry.mayAttempt(15_000, relayReady = true))
        retry.unavailable(15_000)
        retry.unavailable(35_000)
        assertTrue(retry.mayAttempt(65_000, relayReady = true))
        retry.connected()
        assertTrue(retry.mayAttempt(35_000, relayReady = true))
    }
}
