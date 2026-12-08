package app.pumping.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.pumping.data.Settings
import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatus
import app.pumping.domain.dayOf
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Compact header label, or null while the pairing has not been read yet (the pill is withheld rather than
 * guessing). Freshness keeps its causal meaning: only mutual verification or authenticated peer coverage
 * count as synced; relay acceptance and custody never do.
 */
internal fun compactSyncLabel(status: TrackingSyncStatus, now: Long, settings: Settings): String? {
    when (status.pairing) {
        SyncPairing.UNKNOWN -> return null
        SyncPairing.UNAVAILABLE -> return "Sync unavailable"
        SyncPairing.RESET_REQUIRED -> return "Sync needs reset"
        SyncPairing.ABSENT -> return "Pair device"
        SyncPairing.LINKING, SyncPairing.PAIRED -> Unit
    }
    if (status.transferring) return "Syncing"
    if (status.awaitingApproval) return "Review history"
    val time = status.lastSynced?.takeIf { it <= now } ?: return "Waiting for sync"
    if (now - time < 60_000 && status.pending == 0 && status.custody == 0 && status.actionable == null) return "Synced"
    val today = dayOf(now)
    val day = dayOf(time)
    return "Last synced " + when {
        day == today -> clock(time, settings)
        day == today.minusDays(1) -> "yesterday"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "MMM d" else "MMM d, yyyy", Locale.getDefault()))
    }
}

@Composable
internal fun CompactSyncControls(
    status: TrackingSyncStatus, showSync: Boolean, count: Int, now: Long, settings: Settings,
    openSync: () -> Unit, openConflicts: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val label = if (showSync) compactSyncLabel(status, now, settings) else null
        if (label != null) {
            Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = openSync)
                .testTag("tracking-sync-status")
                .semantics { contentDescription = "Synchronization: $label" }, contentAlignment = Alignment.Center) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Row(Modifier.padding(horizontal = 9.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (label == "Syncing") {
                            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                            Spacer(Modifier.width(4.dp))
                        } else if (label == "Synced") {
                            Icon(Icons.Filled.Check, null, Modifier.size(13.dp))
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(label, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        if (count > 0) Row(
            Modifier.heightIn(min = 48.dp).widthIn(min = 32.dp).clickable(role = Role.Button, onClick = openConflicts)
                .testTag("sync-conflict-banner").semantics {
                    contentDescription = "$count unresolved ${if (count == 1) "conflict" else "conflicts"}"
                },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.error) {
                Icon(Icons.Filled.PriorityHigh, null, Modifier.size(19.dp).padding(2.dp), tint = MaterialTheme.colorScheme.onError)
            }
            if (count >= 2) Text(" $count", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun TrackingHeaderRow(label: String, controls: (@Composable () -> Unit)?) {
    if (controls == null) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        if (maxWidth.value / scale < 280f) {
            Column {
                Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { controls() }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                controls()
                Spacer(Modifier.weight(1f))
            }
        }
    }
}
