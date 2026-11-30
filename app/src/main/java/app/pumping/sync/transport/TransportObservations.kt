package app.pumping.sync.transport

import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode

internal val RouteKind.metricPath: PathKind get() = when (this) {
    RouteKind.IP -> PathKind.IP
    RouteKind.WIFI_DIRECT -> PathKind.WIFI_DIRECT
    RouteKind.ARQS -> PathKind.ARQS
}

internal fun Exception.metricResult(): ResultCode = when (this) {
    is kotlinx.coroutines.TimeoutCancellationException -> ResultCode.TIMEOUT
    is kotlinx.coroutines.CancellationException -> ResultCode.CANCELLED
    is TransportException -> when (reason) {
        TransportFailure.UNAVAILABLE -> ResultCode.UNAVAILABLE
        TransportFailure.PERMISSION -> ResultCode.PERMISSION
        TransportFailure.BUSY -> ResultCode.BUSY
        TransportFailure.TIMEOUT -> ResultCode.TIMEOUT
        TransportFailure.DISCONNECTED -> ResultCode.DISCONNECTED
        TransportFailure.INVALID_FRAME -> ResultCode.INVALID
    }
    else -> ResultCode.FAILURE
}
