package app.pumping.sync.transport

/** Limits failed direct probes while an enrolled relay can still carry work. */
internal class CombinedIpRetry {
    private var failures = 0
    private var nextAttemptAt = 0L

    fun mayAttempt(now: Long, relayReady: Boolean) = !relayReady || now >= nextAttemptAt

    fun connected() {
        failures = 0
        nextAttemptAt = 0L
    }

    fun unavailable(now: Long) {
        failures = (failures + 1).coerceAtMost(4)
        nextAttemptAt = now + (5_000L shl (failures - 1)).coerceAtMost(30_000L)
    }
}
