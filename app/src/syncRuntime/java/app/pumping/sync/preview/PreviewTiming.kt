package app.pumping.sync.preview

import android.os.SystemClock
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.ResultCode

internal fun syncClock(): Long = SystemClock.elapsedRealtime()

/** Tests replace this to move the wall clock together with the virtual elapsed clock. The app never does. */
@Volatile internal var wallClockSource: () -> Long = System::currentTimeMillis
/** Calendar time, for everything that compares or shows when a confirmation happened. */
internal fun wallClock(): Long = wallClockSource()

internal fun ((ObservationEvent) -> Unit).timing(
    operation: Observation,
    start: Long,
    result: ResultCode = ResultCode.SUCCESS,
) = invoke(ObservationEvent(operation, result, durationMs = syncClock() - start))
