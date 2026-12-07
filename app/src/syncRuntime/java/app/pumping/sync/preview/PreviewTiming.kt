package app.pumping.sync.preview

import android.os.SystemClock
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.ResultCode

internal fun syncClock(): Long = SystemClock.elapsedRealtime()

internal fun ((ObservationEvent) -> Unit).timing(
    operation: Observation,
    start: Long,
    result: ResultCode = ResultCode.SUCCESS,
) = invoke(ObservationEvent(operation, result, durationMs = syncClock() - start))
