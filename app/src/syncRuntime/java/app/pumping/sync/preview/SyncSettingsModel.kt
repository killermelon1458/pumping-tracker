package app.pumping.sync.preview

import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatus

/**
 * Settings presentation states. Each is derived from persisted options and the published status; none is
 * inferred from timing or guessed. In particular CHECKING is shown instead of any pairing prompt until the
 * durable pairing has been read.
 */
internal enum class SyncScreenState {
    CHECKING,
    DISABLED,
    DISABLED_PAIRED,
    UNPAIRED,
    PAIRING,
    LINKING,
    OPERATIONAL,
    OFFLINE,
    PAUSED,
    UNAVAILABLE,
    RESET_REQUIRED,
}

internal fun syncScreenState(options: TrackingSyncOptions, status: TrackingSyncStatus, pairingInProgress: Boolean): SyncScreenState =
    when (status.pairing) {
        SyncPairing.RESET_REQUIRED -> SyncScreenState.RESET_REQUIRED
        SyncPairing.UNAVAILABLE -> SyncScreenState.UNAVAILABLE
        SyncPairing.UNKNOWN -> SyncScreenState.CHECKING
        else -> when {
            !options.enabled -> if (status.paired) SyncScreenState.DISABLED_PAIRED else SyncScreenState.DISABLED
            options.paused -> SyncScreenState.PAUSED
            status.pairing == SyncPairing.ABSENT -> if (pairingInProgress) SyncScreenState.PAIRING else SyncScreenState.UNPAIRED
            status.pairing == SyncPairing.LINKING -> SyncScreenState.LINKING
            status.offline -> SyncScreenState.OFFLINE
            else -> SyncScreenState.OPERATIONAL
        }
    }

/** Whether a control can be used, with the reason shown when it cannot and the reason is not otherwise visible. */
internal data class Availability(val enabled: Boolean, val reason: String? = null) {
    companion object {
        val READY = Availability(true)
        fun blocked(reason: String) = Availability(false, reason)
    }
}

internal fun ipPeerTest(options: TrackingSyncOptions, status: TrackingSyncStatus): Availability = when {
    !options.ip -> Availability.blocked("Turn on local network sync to test it.")
    !status.paired -> Availability.blocked("Available after pairing.")
    options.paused -> Availability.blocked("Resume synchronization to test.")
    else -> Availability.READY
}

internal fun relayPeerTest(options: TrackingSyncOptions, status: TrackingSyncStatus): Availability = when {
    !options.remote -> Availability.blocked("Turn on remote relay sync to test the paired device through it.")
    !status.paired -> Availability.blocked("Available after pairing. You can still test the relay server.")
    options.paused -> Availability.blocked("Resume synchronization to test.")
    else -> Availability.READY
}

/** The server check does not need pairing, only a valid address. */
internal fun relayServerTest(address: String): Availability =
    if (runCatching { relayOrigin(address) }.isSuccess) Availability.READY
    else Availability.blocked("Enter a valid https:// relay address.")

/** Pairing actions need the authoritative pairing (ABSENT) and running synchronization. */
internal fun pairingActions(options: TrackingSyncOptions, status: TrackingSyncStatus, identityReady: Boolean): Boolean =
    options.running && status.pairing == SyncPairing.ABSENT && identityReady

/** Relationship and sync summary line for the status card. Uses only causal freshness, never relay custody. */
internal fun syncProgressSummary(status: TrackingSyncStatus): String? = when {
    status.transferring -> "Syncing changes now…"
    status.pending > 0 && status.custody > 0 ->
        "${status.pending} ${if (status.pending == 1) "change" else "changes"} not yet confirmed by the paired device · " +
            "${status.custody} held by the relay"
    status.pending > 0 -> "${status.pending} ${if (status.pending == 1) "change" else "changes"} not yet confirmed by the paired device"
    else -> null
}
