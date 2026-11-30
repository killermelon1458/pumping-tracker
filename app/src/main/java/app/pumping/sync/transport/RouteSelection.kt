package app.pumping.sync.transport

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Availability is a snapshot of route conditions and confers no authority to send data. */
internal data class RouteCandidate(val route: OpaqueRoute, val available: () -> Boolean)

/**
 * The caller supplies routes for a single destination. Replies are opaque. The caller owns
 * verification and durable acceptance and must keep the same envelope bytes when retrying.
 */
internal class RouteSelection(
    private val priority: List<RouteKind> = listOf(RouteKind.IP, RouteKind.WIFI_DIRECT, RouteKind.ARQS),
    private val retryDelayMillis: Long = 250,
) {
    init {
        require(priority.distinct().size == priority.size)
        require(retryDelayMillis >= 0)
    }

    suspend fun exchange(
        message: ByteArray,
        candidates: List<RouteCandidate>,
        enabled: () -> Set<RouteKind>,
        rounds: Int = 2,
    ): ByteArray {
        require(rounds in 1..3 && candidates.size <= 8)
        OpaqueFrame.validateLength(message.size)
        val unchanged = message.copyOf()
        val routes = priority.flatMap { kind -> candidates.filter { it.route.kind == kind } }
        var last = TransportException(TransportFailure.UNAVAILABLE)
        repeat(rounds) { round ->
            currentCoroutineContext().ensureActive()
            if (routes.none { it.route.kind in enabled() && it.available() }) throw last
            for (candidate in routes) {
                currentCoroutineContext().ensureActive()
                if (candidate.route.kind !in enabled() || !candidate.available()) continue
                try {
                    return candidate.route.exchange(unchanged.copyOf())
                } catch (failure: TransportException) {
                    if (failure.reason == TransportFailure.INVALID_FRAME) throw failure
                    last = failure
                }
            }
            if (round + 1 < rounds) delay(retryDelayMillis * (round + 1))
        }
        throw last
    }
}
