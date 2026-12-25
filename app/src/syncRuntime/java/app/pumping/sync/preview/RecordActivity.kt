package app.pumping.sync.preview

import app.pumping.sync.TrackingSyncStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest

/** Followup 22a rule 1: between batches of incomplete work "Syncing" holds for a gap of up to 45 seconds. */
internal const val RECORD_ACTIVITY_GAP_MS = 45_000L
/** One record over a local network is confirmed within milliseconds. Its "Syncing" is still drawn, for one second. */
internal const val RECORD_ACTIVITY_VISIBLE_MS = 1_000L

/** Records moving: when it [started], when the [last] one moved, and whether a confirmation has since [completed] the work. */
internal data class RecordActivity(val started: Long, val last: Long, val completed: Boolean = false) {
    fun remaining(now: Long): Long = when {
        now < last -> 0L
        completed -> (started + RECORD_ACTIVITY_VISIBLE_MS - now).coerceAtLeast(0L)
        else -> (last + RECORD_ACTIVITY_GAP_MS - now).coerceAtLeast(0L)
    }
}

internal fun RecordActivity?.moved(now: Long): RecordActivity =
    if (this != null && remaining(now) > 0) copy(last = now, completed = false) else RecordActivity(now, now)

/** Only actual record progress starts or extends the display window (docs/gui/GUI_STANDARD.md, sync badge). */
internal suspend fun observeRecordActivity(
    activity: StateFlow<RecordActivity?>, now: () -> Long, publish: (Boolean) -> Unit,
) {
    try {
        activity.collectLatest { current ->
            val remaining = current?.remaining(now()) ?: 0L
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

/** The activity ends together with the confirmation that ended it, so no older time shows between the two. */
internal fun SecurePreview.withActivity(current: TrackingSyncStatus, active: Boolean): TrackingSyncStatus =
    if (!current.paired || current.awaitingApproval) current.copy(transferring = active)
    else current.copy(transferring = active, mutualAt = lastReconciliation.value ?: current.mutualAt,
        peerCoverageAt = lastPeerCoverage.value ?: current.peerCoverageAt)
