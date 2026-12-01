package app.pumping.sync.transport.bt

import android.os.SystemClock
import app.pumping.sync.transport.TransportException
import app.pumping.sync.transport.TransportFailure
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.ceil

/**
 * Fixed synthetic opaque-payload protocol for qualification. Bodies are random bytes, never records.
 * Request: 'B', mode ('E' echo | 'A' ack), random body. Echo replies with the reversed request;
 * ack replies with 'B','a' + SHA-256(request). The client verifies either form.
 */
internal object BtProbe {
    private val random = SecureRandom()

    fun request(size: Int, echo: Boolean): ByteArray {
        require(size >= 2)
        return ByteArray(size).also {
            random.nextBytes(it)
            it[0] = 'B'.code.toByte()
            it[1] = (if (echo) 'E' else 'A').code.toByte()
        }
    }

    /** Server-side reply. Throws on anything that is not a probe, which closes the session unanswered. */
    fun reply(request: ByteArray): ByteArray {
        if (request.size < 2 || request[0] != 'B'.code.toByte()) throw TransportException(TransportFailure.INVALID_FRAME)
        return when (request[1]) {
            'E'.code.toByte() -> request.reversedArray()
            'A'.code.toByte() -> byteArrayOf('B'.code.toByte(), 'a'.code.toByte()) + sha256(request)
            else -> throw TransportException(TransportFailure.INVALID_FRAME)
        }
    }

    fun verify(request: ByteArray, response: ByteArray): Boolean = when (request[1]) {
        'E'.code.toByte() -> response.contentEquals(request.reversedArray())
        else -> response.size == 34 && response.copyOfRange(2, 34).contentEquals(sha256(request))
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
}

/** Summary statistics over repeated trials. Percentiles use the nearest-rank method. */
internal data class TrialStats(val n: Int, val failures: Int, val medianMs: Long?, val p90Ms: Long?, val maxMs: Long?) {
    override fun toString() = "n=$n fail=$failures median=${medianMs}ms p90=${p90Ms}ms max=${maxMs}ms"

    companion object {
        fun of(durations: List<Long>, failures: Int): TrialStats {
            val sorted = durations.sorted()
            fun rank(p: Double) = sorted.getOrNull((ceil(p * sorted.size).toInt() - 1).coerceAtLeast(0))
            return TrialStats(durations.size + failures, failures, rank(0.5), rank(0.9), sorted.lastOrNull())
        }
    }
}

/** One measured exchange: application-layer bytes in both directions and wall time. */
internal data class ExchangeSample(val sent: Int, val received: Int, val ms: Long, val ok: Boolean, val failure: String? = null) {
    /** Application-layer goodput in KiB/s counting both directions; null for failed or zero-time samples. */
    val kibPerSecond: Double? get() = if (!ok || ms <= 0) null else (sent + received) / 1024.0 / (ms / 1000.0)
}

internal suspend fun BluetoothRoute.measured(size: Int, echo: Boolean): ExchangeSample {
    val request = BtProbe.request(size, echo)
    val start = SystemClock.elapsedRealtime()
    return try {
        val response = exchange(request, replyBudget = if (echo) size else 34)
        val ms = SystemClock.elapsedRealtime() - start
        ExchangeSample(size, response.size, ms, BtProbe.verify(request, response), if (BtProbe.verify(request, response)) null else "MISMATCH")
    } catch (failure: Exception) {
        if (failure is kotlinx.coroutines.CancellationException) throw failure
        ExchangeSample(size, 0, SystemClock.elapsedRealtime() - start, false, failure.reasonName())
    }
}
