package app.pumping.sync.preview

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

internal enum class RelayInboxSlice { EMPTY, PROGRESSED, RETRY, STOPPED }

/** Runs only under the foreground owner, outside the coordinator's LAN and database pass lock. */
internal suspend fun drainMutedRelay(checkInbox: suspend () -> RelayInboxSlice) {
    var retryMs = 2_000L
    while (true) {
        val result = try {
            withTimeoutOrNull(8_000L) { checkInbox() } ?: RelayInboxSlice.RETRY
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            RelayInboxSlice.RETRY
        }
        when (result) {
            RelayInboxSlice.STOPPED -> return
            RelayInboxSlice.EMPTY -> {
                retryMs = 2_000L
                delay(120_000L)
            }
            RelayInboxSlice.PROGRESSED -> {
                retryMs = 2_000L
                delay(125L)
            }
            RelayInboxSlice.RETRY -> {
                delay(retryMs)
                retryMs = (retryMs * 2).coerceAtMost(60_000L)
            }
        }
    }
}
