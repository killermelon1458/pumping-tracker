package app.pumping.ui.lab

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/* Simulated Synchronization settings. No runtime, relay, authorization store or pairing is touched. */

@Composable
internal fun SyncPage(lab: LabState, back: () -> Unit) {
    val d = lab.demo
    var unpair by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    SimulatedWork(d)
    LabPage("Synchronization", lab.scroll(LabRoute.SYNC), back, subtitle = "Simulated — no device or relay is contacted") {
        // Status: a stable summary, separate from controls.
        LabGroup("Status") {
            row(leading = false) { ContentRow {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        d.unpaired -> StatusChip(StatusKind.INFO, "Not paired")
                        !d.syncEnabled -> StatusChip(StatusKind.PAUSED, "Sync off")
                        d.paused -> StatusChip(StatusKind.PAUSED, "Paused")
                        d.syncing -> StatusChip(StatusKind.INFO, "Syncing", busy = true)
                        else -> StatusChip(StatusKind.SUCCESS,
                            if (d.lastSyncedAgoMinutes == 0) "Synced just now" else "Last synced ${d.lastSyncedAgoMinutes} min ago")
                    }
                    if (d.pending > 0) StatusChip(StatusKind.PENDING, "${d.pending} waiting to send")
                    if (d.conflicts > 0) StatusChip(StatusKind.WARNING, "${d.conflicts} to review")
                }
                if (d.syncing) LabProgress("Sending changes: ${d.syncProgress} of 3", d.syncProgress, 3)
                LabPrimaryButton("Sync now", { d.syncing = true; d.syncProgress = 0 }, icon = Icons.Outlined.Sync,
                    enabled = d.syncEnabled && !d.paused && !d.unpaired, busy = d.syncing, busyText = "Syncing…")
                if (d.paused) PrerequisiteNote("Synchronization is paused.", "Resume", { d.paused = false }, indented = false)
                else if (!d.syncEnabled) PrerequisiteNote("Synchronization is off.", "Turn on", { d.syncEnabled = true }, indented = false)
            } }
            if (d.conflicts > 0) row { NavRow("Review conflicts", "${d.conflicts} record differs between devices", Icons.AutoMirrored.Outlined.CompareArrows,
                Accent.WARNING) { lab.open(LabRoute.GALLERY) } }
        }

        LabGroup("Connections") {
            row { SwitchRow("Synchronization", d.syncEnabled, { d.syncEnabled = it; if (!it) d.syncing = false },
                if (d.syncEnabled) "On for this device" else "Off. Pairing and records are kept", Icons.Outlined.Sync, Accent.INFO,
                enabled = !d.unpaired, reason = "Pair a device first.", resolveLabel = "Pair (demo)", resolve = { d.unpaired = false }) }
            row { SwitchRow("Local network (IP)", d.ip, { d.ip = it }, "Same Wi-Fi, hotspot or VPN", Icons.Outlined.Wifi,
                enabled = d.syncEnabled && !d.unpaired, reason = "Turn on Synchronization first.", resolveLabel = "Turn on", resolve = { d.syncEnabled = true }) }
            row { SwitchRow("Remote synchronization", d.remote, { on ->
                    if (!on) d.remote = false
                    else if (d.authorization == Authorization.GRANTED) d.remote = true
                    else d.disclosureOpen = true // resolvable prerequisite: open authorization, then continue
                },
                when (d.authorization) {
                    Authorization.GRANTED -> "Through ${d.server.removePrefix("https://")}"
                    Authorization.PENDING -> "Authorization pending"
                    Authorization.NONE -> "Needs authorization before first use"
                }, Icons.Outlined.Cloud, Accent.INFO,
                enabled = d.syncEnabled && !d.unpaired, reason = "Turn on Synchronization first.", resolveLabel = "Turn on", resolve = { d.syncEnabled = true }) }
            if (d.authorization == Authorization.PENDING) row(leading = false) { ContentRow {
                StatusBanner(StatusKind.PENDING, "Waiting for authorization", "Remote turns on once this relay authorization completes.",
                    "Complete (demo)") { d.authorization = Authorization.GRANTED; d.remote = true }
            } }
            row { SwitchRow("Use cellular data", d.cellular, { d.cellular = it }, "Otherwise Remote waits for Wi-Fi",
                Icons.Outlined.SignalCellularAlt, enabled = d.remote && d.syncEnabled,
                reason = "Applies only to Remote synchronization.", resolveLabel = "Turn on Remote", resolve = {
                    if (d.authorization == Authorization.GRANTED) { d.syncEnabled = true; d.remote = true } else d.disclosureOpen = true
                }) }
        }

        LabGroup("Diagnostics", footer = "Simulated checks alternate between success and failure so both can be judged.") {
            row(leading = false) { ContentRow {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabSecondaryButton("Test local connection", { d.localCheck = CheckResult.BUSY }, icon = Icons.Outlined.Wifi,
                        enabled = d.ip && d.syncEnabled, busy = d.localCheck == CheckResult.BUSY, busyText = "Testing…")
                    LabSecondaryButton("Test remote connection", { d.remoteCheck = CheckResult.BUSY }, icon = Icons.Outlined.Cloud,
                        enabled = d.remote && d.syncEnabled, busy = d.remoteCheck == CheckResult.BUSY, busyText = "Testing…")
                }
                CheckResultBanner("Local connection", d.localCheck)
                CheckResultBanner("Remote connection", d.remoteCheck)
                if (!d.remote) Text("Remote test needs Remote synchronization on.", style = MaterialTheme.typography.bodySmall,
                    color = LocalLabRoles.current.supporting)
            } }
        }

        LabGroup("Relay server") {
            row(leading = false) { ContentRow {
                val valid = d.serverDraft.startsWith("https://") && d.serverDraft.length > 8 && ' ' !in d.serverDraft
                LabTextField("Server address", d.serverDraft, { d.serverDraft = it.trim(); d.serverCheck = CheckResult.IDLE },
                    helper = if (d.serverDraft == d.server) "Saved" else "Not saved yet",
                    error = if (valid) null else "Use an https:// address",
                    busy = d.serverCheck == CheckResult.BUSY)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabPrimaryButton("Save", { d.server = d.serverDraft }, enabled = valid && d.serverDraft != d.server)
                    LabSecondaryButton("Test server", { d.serverCheck = CheckResult.BUSY }, enabled = valid,
                        busy = d.serverCheck == CheckResult.BUSY, busyText = "Testing…")
                    LabTextButton("Restore default", { d.serverDraft = LabDemo.DEFAULT_SERVER }, enabled = d.serverDraft != LabDemo.DEFAULT_SERVER)
                }
                CheckResultBanner("Relay server", d.serverCheck)
                Text("Checks only that the server answers. It does not register this device or test the paired device.",
                    style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
            } }
        }

        LabGroup("Manage") {
            row { SwitchRow("Pause synchronization", d.paused, { d.paused = it; if (it) d.syncing = false },
                if (d.paused) "Paused. Nothing is sent or received" else "Temporarily stop without changing settings",
                Icons.Outlined.PauseCircle, enabled = d.syncEnabled && !d.unpaired,
                reason = "Not applicable while synchronization is off.", resolveLabel = "Turn on", resolve = { d.syncEnabled = true }) }
            row { InfoRow("Paired device", if (d.unpaired) "None" else "Nursery phone", Icons.Outlined.Smartphone) }
        }

        DangerZone {
            row(leading = false) { ContentRow {
                Text("Unpair device", style = MaterialTheme.typography.bodyLarge)
                Text("Stops synchronization with Nursery phone. Records stay on both devices.", style = MaterialTheme.typography.bodyMedium,
                    color = LocalLabRoles.current.supporting)
                LabDestructiveButton("Unpair…", { unpair = true }, enabled = !d.unpaired)
                if (d.unpaired) Text("Already unpaired (demo).", style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
            } }
            row(leading = false) { ContentRow {
                Text("Reset synchronization identity", style = MaterialTheme.typography.bodyLarge)
                Text("Creates a new identity. Every pairing must be set up again. Records are kept.",
                    style = MaterialTheme.typography.bodyMedium, color = LocalLabRoles.current.supporting)
                LabDestructiveButton("Reset identity…", { reset = true })
            } }
        }
    }
    if (unpair) LabDialog("Unpair Nursery phone?", { unpair = false }, listOf(
        DialogAction("Cancel", ActionKind.TEXT) { unpair = false },
        DialogAction("Unpair", ActionKind.DESTRUCTIVE) { unpair = false; d.unpaired = true; d.syncing = false
            d.lastOutcome = "Unpairing simulated. The real pairing is unchanged." },
    ), icon = Icons.Outlined.LinkOff, iconTint = LocalLabRoles.current.destructive, tag = "unpair-dialog") {
        Text("Changes will no longer sync between the devices. You can pair again later.")
    }
    if (reset) LabDialog("Reset synchronization identity?", { reset = false }, listOf(
        DialogAction("Cancel", ActionKind.TEXT) { reset = false },
        DialogAction("Reset identity", ActionKind.DESTRUCTIVE) { reset = false; d.identityResets++
            d.lastOutcome = "Identity reset simulated. No keys or registrations were changed." },
    ), icon = Icons.Outlined.WarningAmber, iconTint = LocalLabRoles.current.destructive, tag = "reset-dialog") {
        Text("This device gets a new identity. Nursery phone must be paired again, and unsent changes wait until then.")
    }
}

@Composable
private fun CheckResultBanner(name: String, result: CheckResult) {
    when (result) {
        CheckResult.PASSED -> StatusBanner(StatusKind.SUCCESS, "$name: answered (simulated)")
        CheckResult.FAILED -> StatusBanner(StatusKind.ERROR, "$name: no answer (simulated)",
            "Check the network and try again. Records are safe and keep waiting.")
        else -> Unit
    }
}

/** Drives demo-only timers: busy states, check results and a three-step determinate transfer. */
@Composable
private fun SimulatedWork(d: LabDemo) {
    LaunchedEffect(d.syncing) {
        if (!d.syncing) return@LaunchedEffect
        while (d.syncProgress < 3) { delay(700); d.syncProgress++ }
        d.pending = 0; d.lastSyncedAgoMinutes = 0; d.syncing = false
    }
    suspend fun finish(set: (CheckResult) -> Unit) { delay(1_200); set(if (d.checksRun++ % 2 == 0) CheckResult.PASSED else CheckResult.FAILED) }
    LaunchedEffect(d.localCheck) { if (d.localCheck == CheckResult.BUSY) finish { d.localCheck = it } }
    LaunchedEffect(d.remoteCheck) { if (d.remoteCheck == CheckResult.BUSY) finish { d.remoteCheck = it } }
    LaunchedEffect(d.serverCheck) { if (d.serverCheck == CheckResult.BUSY) finish { d.serverCheck = it } }
}

/**
 * Three-action Remote authorization disclosure (demo). Short primary text, document links that return here with the
 * choices preserved, two independent unchecked acknowledgments, and compact stacked actions.
 */
@Composable
internal fun RemoteDisclosure(lab: LabState) {
    val d = lab.demo
    if (!d.disclosureOpen) return
    fun doc(route: LabRoute) { d.disclosureOpen = false; d.reopenDisclosure = true; lab.open(route) }
    fun close() { d.disclosureOpen = false; d.ackDocuments = false; d.ackHosted = false }
    LabDialog("Enable remote synchronization", { close() }, listOf(
        DialogAction("Accept and continue", ActionKind.PRIMARY, enabled = d.ackDocuments && d.ackHosted) {
            close(); d.authorization = Authorization.PENDING
        },
        DialogAction("Continue with local only", ActionKind.SECONDARY) { close(); d.ip = true; d.remote = false },
        DialogAction("Cancel", ActionKind.TEXT) { close() },
    ), icon = Icons.Outlined.Cloud, tag = "remote-disclosure") {
        StatusBanner(StatusKind.WARNING, "Demo disclosure", "Not the approved legal text. Nothing is recorded as accepted.")
        Text("Remote sends encrypted pumping, feeding and stash changes through ${d.server.removePrefix("https://")} " +
            "while your devices are apart. The relay sees addresses, timing and sizes, not your records.")
        LinkText("Read the ", "Terms of Service", ",", { doc(LabRoute.DOC_TERMS) })
        LinkText("", "Privacy Policy", " and", { doc(LabRoute.DOC_PRIVACY) })
        LinkText("", "Consumer Health Data Privacy Policy", ".", { doc(LabRoute.DOC_HEALTH) })
        AckRow("I have read the documents above", d.ackDocuments, { d.ackDocuments = it }, "ack-documents")
        AckRow("I agree to hosted relay delivery", d.ackHosted, { d.ackHosted = it }, "ack-hosted")
        if (!(d.ackDocuments && d.ackHosted)) Text("Check both to accept. Local only needs neither.",
            style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
    }
}
