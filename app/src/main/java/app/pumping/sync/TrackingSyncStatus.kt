package app.pumping.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What this device has established about its tracking pairing. [UNKNOWN] is never shown as unpaired:
 * only [ABSENT], read from the durable relationship store, means that no pairing exists.
 */
internal enum class SyncPairing {
    /** Not yet read from local storage in this process. */
    UNKNOWN,
    /** The durable store has no active relationship. */
    ABSENT,
    /** A relationship exists, and the shared history still needs review or approval. */
    LINKING,
    /** A relationship exists and the shared dataset is authorized. */
    PAIRED,
    /** Synchronization could not open its identity or storage; see [TrackingSyncStatus.actionable]. */
    UNAVAILABLE,
    /** A recovery fence requires resetting the synchronization identity before pairing again. */
    RESET_REQUIRED,
}

/** UI projection of the active tracking runtime. Consent and data permissions live in its durable stores. */
internal data class TrackingSyncStatus(
    val enabled: Boolean = false,
    val paused: Boolean = false,
    val pairing: SyncPairing = SyncPairing.UNKNOWN,
    val transferring: Boolean = false,
    val pending: Int = 0,
    val custody: Int = 0,
    val mutualAt: Long? = null,
    val peerCoverageAt: Long? = null,
    val actionable: String? = null,
    /** Android reports no active network on this device. Says nothing about the paired device. */
    val offline: Boolean = false,
) {
    val paired: Boolean get() = pairing == SyncPairing.LINKING || pairing == SyncPairing.PAIRED
    val awaitingApproval: Boolean get() = pairing == SyncPairing.LINKING
    val lastSynced: Long? get() = listOfNotNull(mutualAt, peerCoverageAt).maxOrNull()
}

internal object TrackingSyncStatusStore {
    private val state = MutableStateFlow(TrackingSyncStatus())
    val status = state.asStateFlow()
    fun publish(status: TrackingSyncStatus) { state.value = status }
    /** Atomic read-modify-write, so concurrent publishers cannot overwrite each other's fields. */
    fun update(transform: (TrackingSyncStatus) -> TrackingSyncStatus) { state.update(transform) }
}
