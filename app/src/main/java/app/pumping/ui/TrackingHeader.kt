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

private const val SYNCED_MS = 60_000L

/**
 * The sync badge. Its four states are settled by the owner (followup 22a; docs/gui/GUI_STANDARD.md, "Sync badge"):
 * changing them needs an explicit owner decision.
 *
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
    if (!status.enabled) return "Sync off"
    if (status.paused) return "Sync paused"
    if (status.transferring) return "Syncing"
    if (status.awaitingApproval) return "Review history"
    val time = status.lastSynced ?: return "Not yet synced"
    // Elapsed time is the only condition: pending changes, custody, notices, reviews and checks never remove "Synced".
    // The runtime has validated the timestamp against its clock. Compose's one-second tick can lag that event, so a slightly
    // newer time has age zero (PT-0025). One further ahead means the clock was set back, and proves nothing about now.
    if (now - time in -SYNCED_MS..<SYNCED_MS) return "Synced"
    val today = dayOf(maxOf(now, time))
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
                            Icon(Icons.Filled.Check, null, Modifier.size(13.dp).testTag("synced-check"))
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
internal fun TrackingHeaderRow(
    label: String,
    // Before [controls] so existing `TrackingHeaderRow(label) { controls }` calls keep their meaning.
    trailing: (@Composable () -> Unit)? = null,
    controls: (@Composable () -> Unit)?,
) {
    if (controls == null && trailing == null) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    if (controls == null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            trailing?.invoke()
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        // The trailing control (GUI builds only) takes its own share of the width before the fallback test.
        if (maxWidth.value / scale < (if (trailing == null) 280f else 320f)) {
            Column {
                if (trailing == null) Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    trailing()
                }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { controls() }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                controls()
                if (trailing == null) Spacer(Modifier.weight(1f))
                else Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { trailing() }
            }
        }
    }
}
