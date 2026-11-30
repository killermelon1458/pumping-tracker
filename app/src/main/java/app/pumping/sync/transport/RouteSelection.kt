package app.pumping.sync.transport

import app.pumping.observability.*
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
    private val observe: (ObservationEvent) -> Unit = {},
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
        var previous: RouteKind? = null
        val start = System.nanoTime()
        fun completed(result: ResultCode, kind: RouteKind? = null) {
            observe(ObservationEvent(Observation.LOGICAL_EXCHANGE, result, kind?.metricPath,
                durationMs = (System.nanoTime() - start) / 1_000_000))
        }
        try {
            repeat(rounds) { round ->
                currentCoroutineContext().ensureActive()
                var attempted = false
                for (candidate in routes) {
                    currentCoroutineContext().ensureActive()
                    val kind = candidate.route.kind
                    val skip = when {
                        kind !in enabled() -> ResultCode.SKIPPED
                        !candidate.available() -> ResultCode.UNAVAILABLE
                        else -> null
                    }
                    if (skip != null) {
                        observe(ObservationEvent(Observation.ROUTE_SKIPPED, skip, kind.metricPath))
                        continue
                    }
                    attempted = true
                    val from = previous?.takeIf { it != kind }?.metricPath
                    val fallback = from != null
                    if (fallback) observe(ObservationEvent(Observation.ROUTE_FALLBACK, ResultCode.STARTED, kind.metricPath, fromPath = from))
                    previous = kind
                    try {
                        val response = candidate.route.exchange(unchanged.copyOf())
                        if (fallback) observe(ObservationEvent(Observation.ROUTE_FALLBACK, ResultCode.SUCCESS, kind.metricPath, fromPath = from))
                        completed(ResultCode.SUCCESS, kind)
                        return response
                    } catch (failure: TransportException) {
                        if (fallback) observe(ObservationEvent(Observation.ROUTE_FALLBACK, failure.metricResult(), kind.metricPath, fromPath = from))
                        if (failure.reason == TransportFailure.INVALID_FRAME) throw failure
                        last = failure
                    }
                }
                if (!attempted) throw last
                if (round + 1 < rounds) delay(retryDelayMillis * (round + 1))
            }
            throw last
        } catch (failure: Exception) {
            completed(failure.metricResult(), previous)
            throw failure
        }
    }
}
