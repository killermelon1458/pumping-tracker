package app.pumping.sync.transport.bt

import org.json.JSONArray
import org.json.JSONObject

/**
 * Inexpensive admission control for untrusted BLE wake events. Anyone can advertise the protocol UUID,
 * so a wake is only a hint. The gate runs before any database, key or radio work. It rejects events
 * while wake assistance is disabled, suppresses repeated tokens, coalesces bursts, backs off after
 * failures and caps sessions per hour. State is a small JSON document, so it survives the process
 * death that happens between wakes. Pure logic; the clock is a wall-clock millisecond value.
 */
internal class WakeGate(private var state: JSONObject = JSONObject()) {
    enum class Decision { ACCEPT, DISABLED, DUPLICATE, COOLDOWN, BUDGET, BUSY }

    fun encode(): String = state.toString()

    fun decide(enabled: Boolean, token: String, now: Long, inFlight: Boolean = false): Decision {
        if (!enabled) return Decision.DISABLED
        if (inFlight) return Decision.BUSY
        sanitize(now)
        val tokens = state.optJSONObject("tokens") ?: JSONObject()
        if (tokens.has(token)) return Decision.DUPLICATE
        if (now < state.optLong("cooldownUntil", 0)) return Decision.COOLDOWN
        val sessions = state.optJSONArray("sessions") ?: JSONArray()
        if (sessions.length() >= MAX_SESSIONS_PER_HOUR) return Decision.BUDGET
        tokens.put(token, now)
        sessions.put(now)
        state.put("tokens", tokens).put("sessions", sessions)
        return Decision.ACCEPT
    }

    /** Record the outcome of an accepted session. Success clears the failure streak. */
    fun finish(success: Boolean, now: Long) {
        val failures = if (success) 0 else state.optInt("failures", 0) + 1
        state.put("failures", failures)
        val pause = if (success) SUCCESS_COOLDOWN_MS
        else minOf(MAX_BACKOFF_MS, FAILURE_BACKOFF_MS shl (failures - 1).coerceAtMost(10))
        state.put("cooldownUntil", now + pause)
    }

    fun failures(): Int = state.optInt("failures", 0)

    /** Drops expired entries, and resets on a clock that moved backwards (a stored time later than now). */
    private fun sanitize(now: Long) {
        val tokens = state.optJSONObject("tokens") ?: JSONObject()
        val fresh = JSONObject()
        var skewed = false
        tokens.keys().forEach { key ->
            val seen = tokens.optLong(key)
            if (seen > now + CLOCK_SLACK_MS) skewed = true
            else if (now - seen < TOKEN_MEMORY_MS) fresh.put(key, seen)
        }
        val sessions = state.optJSONArray("sessions") ?: JSONArray()
        val recent = JSONArray()
        for (i in 0 until sessions.length()) {
            val at = sessions.optLong(i)
            if (at > now + CLOCK_SLACK_MS) skewed = true
            else if (now - at < HOUR_MS) recent.put(at)
        }
        if (skewed || state.optLong("cooldownUntil", 0) > now + MAX_BACKOFF_MS + CLOCK_SLACK_MS) {
            state = JSONObject().put("failures", state.optInt("failures", 0))
            return
        }
        // Bound the stored token set even under flooding.
        while (fresh.length() > MAX_TOKENS) fresh.remove(fresh.keys().asSequence().minByOrNull { fresh.optLong(it) }!!)
        state.put("tokens", fresh).put("sessions", recent)
    }

    companion object {
        const val TOKEN_MEMORY_MS = 10 * 60_000L
        const val SUCCESS_COOLDOWN_MS = 5_000L
        const val FAILURE_BACKOFF_MS = 15_000L
        const val MAX_BACKOFF_MS = 10 * 60_000L
        const val MAX_SESSIONS_PER_HOUR = 30
        const val MAX_TOKENS = 64
        private const val HOUR_MS = 3_600_000L
        private const val CLOCK_SLACK_MS = 60_000L

        fun decode(text: String?): WakeGate = WakeGate(runCatching { JSONObject(text ?: "{}") }.getOrElse { JSONObject() })
    }
}
