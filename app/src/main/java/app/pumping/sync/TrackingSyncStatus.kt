package app.pumping.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** UI projection of the active tracking runtime. Consent and data permissions live in its durable stores. */
internal data class TrackingSyncStatus(
    val enabled: Boolean = false,
    val paused: Boolean = false,
    val paired: Boolean = false,
    val awaitingApproval: Boolean = false,
    val transferring: Boolean = false,
    val pending: Int = 0,
    val custody: Int = 0,
    val mutualAt: Long? = null,
    val peerCoverageAt: Long? = null,
    val actionable: String? = null,
) {
    val lastSynced: Long? get() = listOfNotNull(mutualAt, peerCoverageAt).maxOrNull()
}

internal object TrackingSyncStatusStore {
    private val state = MutableStateFlow(TrackingSyncStatus())
    val status = state.asStateFlow()
    fun publish(status: TrackingSyncStatus) { state.value = status }
}
