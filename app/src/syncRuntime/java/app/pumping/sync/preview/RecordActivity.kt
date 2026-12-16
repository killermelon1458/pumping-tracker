package app.pumping.sync.preview

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest

private const val RECORD_ACTIVITY_HOLD_MS = 1_400L

internal fun recordActivityRemaining(last: Long, now: Long): Long =
    if (last > 0 && now >= last) (RECORD_ACTIVITY_HOLD_MS - (now - last)).coerceAtLeast(0L) else 0L

/** Only actual record progress starts or extends the display window. */
internal suspend fun observeRecordActivity(
    progress: StateFlow<Long>, now: () -> Long, publish: (Boolean) -> Unit,
) {
    try {
        progress.collectLatest { last ->
            val remaining = recordActivityRemaining(last, now())
            publish(remaining > 0)
            if (remaining > 0) {
                delay(remaining)
                publish(false)
            }
        }
    } finally {
        publish(false)
    }
}
