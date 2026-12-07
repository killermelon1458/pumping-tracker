package app.pumping.sync.preview

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pumping.BuildConfig
import app.pumping.PumpingApp
import app.pumping.data.Settings
import app.pumping.observability.LocalObservability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.pumping.sync.TrackingSyncStatusStore
import app.pumping.ui.CardBlock
import app.pumping.ui.Heading
import app.pumping.ui.PumpingTheme
import app.pumping.ui.dateTime
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import us.voidpoint.arqs.e2ee.InspectedInvitation

class TrackingSynchronizationActivity : ComponentActivity() {
    private val pairing by viewModels<PairingUiState>()
    private val owner = "synchronization:${System.identityHashCode(this)}"

    override fun onStart() {
        super.onStart()
        if (BuildConfig.TRACKING_SYNC) TrackingSyncRuntime.get(this).setForeground(owner, true)
    }

    override fun onStop() {
        if (BuildConfig.TRACKING_SYNC) TrackingSyncRuntime.get(this).setForeground(owner, false)
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing && BuildConfig.TRACKING_SYNC) {
            pairing.offered?.let { TrackingSyncRuntime.get(this).cancelDisplayedInvitation(it) }
        }
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.TRACKING_SYNC) {
            finish()
            return
        }
        val runtime = TrackingSyncRuntime.get(this)
        setContent {
            val settings by (application as PumpingApp).settings.settings.collectAsStateWithLifecycle(Settings())
            PumpingTheme(settings.dark) {
                Surface(Modifier.fillMaxSize().systemBarsPadding()) { SyncSettings(runtime, settings) }
            }
        }
    }

    @Composable
    private fun SyncSettings(runtime: TrackingSyncRuntime, settings: Settings) {
        val scope = rememberCoroutineScope()
        val options by runtime.options.collectAsStateWithLifecycle()
        val status by TrackingSyncStatusStore.status.collectAsStateWithLifecycle()
        val preview by runtime.preview.collectAsStateWithLifecycle()
        val relayNotice by runtime.relayNotice.collectAsStateWithLifecycle()
        val connectionTest by runtime.connectionTest.collectAsStateWithLifecycle()
        val fingerprint by runtime.fingerprint.collectAsStateWithLifecycle()
        var busy by remember { mutableStateOf(false) }
        var notice by remember { mutableStateOf<String?>(null) }
        var selectedIp by rememberSaveable { mutableStateOf(true) }
        var selectedRemote by rememberSaveable { mutableStateOf(true) }
        var advanced by rememberSaveable { mutableStateOf(false) }
        var server by rememberSaveable { mutableStateOf(options.relayOrigin) }
        val pairedName by runtime.pairedName.collectAsStateWithLifecycle()
        var deviceName by rememberSaveable(options.deviceName) { mutableStateOf(options.deviceName) }
        var unpair by rememberSaveable { mutableStateOf(false) }
        var resetIdentity by rememberSaveable { mutableStateOf(false) }
        var manual by rememberSaveable { mutableStateOf(false) }
        var replaceReview by rememberSaveable { mutableStateOf<String?>(null) }
        var replacementBackupStamp by rememberSaveable { mutableStateOf<String?>(null) }
        var manualText by remember { mutableStateOf("") }
        val review = pairing.pendingScan
        fun setReview(value: PairingReview?) { pairing.pendingScan = value }
        fun run(action: suspend () -> Unit) {
            if (busy) return
            busy = true
            notice = null
            scope.launch {
                try { action() }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { notice = "Could not complete this action. Check the settings and try again." }
                finally { busy = false }
            }
        }
        val replacementBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            val stamp = replacementBackupStamp
            replacementBackupStamp = null
            if (uri != null && stamp != null) run {
                runtime.approveMerge(stamp, JoinChoice.REPLACE) { backup ->
                    withContext(Dispatchers.IO) {
                        requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(backup) }
                        requireNotNull(contentResolver.openInputStream(uri)).use { input ->
                            val original = java.security.MessageDigest.getInstance("SHA-256").digest(backup)
                            val saved = java.security.MessageDigest.getInstance("SHA-256")
                            val buffer = ByteArray(8192)
                            var bytes = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                bytes += count
                                require(bytes <= backup.size)
                                saved.update(buffer, 0, count)
                            }
                            require(bytes == backup.size.toLong() && saved.digest().contentEquals(original))
                        }
                    }
                }
                notice = "Recovery backup saved. Replacement can continue once both devices have approved."
            }
        }
        val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) run {
                withContext(Dispatchers.IO) {
                    requireNotNull(contentResolver.openOutputStream(uri)).use {
                        (application as PumpingApp).observability.export(
                            if (BuildConfig.CONNECTION_ANALYTICS) LocalObservability.Stream.CONNECTIONS
                            else LocalObservability.Stream.DIAGNOSTICS, it)
                    }
                }
                notice = "Synchronization report saved."
            }
        }
        val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
            setReview(result.contents?.let { PairingReview(it, false) })
            if (result.contents == null) notice = "Scan cancelled. You can retry the same QR."
        }
        LaunchedEffect(review) {
            val scan = review
            pairing.scanned = null
            if (scan != null) {
                try {
                    pairing.scanned = runtime.inspect(scan.text)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    setReview(null)
                    notice = "This pairing data is invalid or belongs to an expired exchange."
                }
            }
        }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Heading("Synchronization") { TextButton(onClick = ::finish) { Text("Back") } }
            CardBlock {
                OutlinedTextField(deviceName, { deviceName = it.take(48) },
                    label = { Text("This device's name") }, singleLine = true)
                if (deviceName.trim() != options.deviceName) TextButton(enabled = !busy, onClick = {
                    run { runtime.nameDevice(deviceName) }
                }) { Text("Save device name") }
            }
            if (!options.enabled) {
                CardBlock {
                    Text("Keep tracking records in sync on your two devices. Only your paired devices can read encrypted updates.")
                    Text("Remote sync can hold encrypted updates until an offline device returns. Sync may also run in the background.")
                    SettingToggle("Local/IP", selectedIp, !busy) { selectedIp = it }
                    SettingToggle("Remote sync", selectedRemote, !busy) { selectedRemote = it }
                    Button(enabled = !busy && (selectedIp || selectedRemote), onClick = {
                        run { runtime.configure(options.copy(enabled = true, paused = false, ip = selectedIp, remote = selectedRemote)) }
                    }) { Text("Enable synchronization") }
                }
            } else {
                CardBlock {
                    Text(when {
                        options.paused -> "Paused"
                        !status.paired -> "Pair a device"
                        status.awaitingApproval -> "Device trusted · review shared history"
                        else -> "Paired device"
                    }, style = MaterialTheme.typography.titleMedium)
                    if (status.paired) Text("Paired device: ${pairedName ?: "Name not received"}")
                    status.lastSynced?.let { Text("Last synced ${dateTime(it, settings)}") }
                    status.mutualAt?.let { Text("Both devices verified ${dateTime(it, settings)}") }
                    status.peerCoverageAt?.let { Text("Peer history covered through ${dateTime(it, settings)}") }
                    if (status.pending > 0) Text("${status.pending} changes pending · ${status.custody} awaiting device")
                    TextButton(enabled = !busy, onClick = {
                        run { runtime.configure(options.copy(paused = !options.paused)) }
                    }) { Text(if (options.paused) "Resume" else "Pause") }
                    TextButton(enabled = options.running, onClick = { run { runtime.syncNow() } }) { Text("Sync now") }
                    if (status.paired) TextButton(enabled = !busy, onClick = { unpair = true }) {
                        Text(if (status.awaitingApproval) "Cancel linking" else "Unpair device")
                    }
                }
                CardBlock {
                    SettingToggle("Local/IP", options.ip, !busy) { run { runtime.configure(options.copy(ip = it)) } }
                    TextButton(enabled = options.running && options.ip && !busy, onClick = {
                        run { runtime.testConnection(remote = false) }
                    }) { Text("Test IP connection") }
                    SettingToggle("Remote sync", options.remote, !busy) { run { runtime.configure(options.copy(remote = it)) } }
                    TextButton(enabled = options.running && options.remote && !busy, onClick = {
                        run { runtime.testConnection(remote = true) }
                    }) { Text("Test remote connection") }
                    connectionTest?.let { Text(it) }
                    relayNotice?.let {
                        Text(it)
                        TextButton(enabled = options.running && options.remote && !busy, onClick = { run { runtime.retryRelay() } }) {
                            Text("Retry remote setup")
                        }
                    }
                    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced settings" else "Advanced settings") }
                    if (advanced) {
                        if (options.ip) {
                            val endpoints = runtime.currentIpCandidates()
                            Text("Local/IP addresses")
                            SelectionContainer {
                                Text(endpoints.takeIf { it.isNotEmpty() }?.joinToString(" · ") ?: "No usable address detected")
                            }
                            Text("If a new VPN route cannot be found, reconnect using a route the pair already knows.")
                        }
                        SettingToggle("Allow remote sync on cellular", options.cellular, !busy) {
                            run { runtime.configure(options.copy(cellular = it)) }
                        }
                        OutlinedTextField(server, { server = it.take(255) }, label = { Text("HTTPS relay address") }, singleLine = true)
                        TextButton(enabled = !busy && server != options.relayOrigin, onClick = {
                            run {
                                val origin = relayOrigin(server)
                                runtime.configure(options.copy(relayOrigin = origin))
                            }
                        }) { Text("Save relay address") }
                        fingerprint?.let { SelectionContainer { Text("This device’s fingerprint: $it") } }
                    }
                }
                if (options.running && (!status.paired || pairing.offered != null)) CardBlock {
                    if (!status.paired) {
                        Button(enabled = !busy && fingerprint != null, onClick = {
                            run {
                                pairing.offered?.let(runtime::cancelDisplayedInvitation)
                                pairing.offered = runtime.invitation()
                                pairing.qrInstruction = "On the other device, tap Scan pairing QR, scan this invitation, then approve it to show the response code."
                            }
                        }) { Text("Show invitation QR") }
                        Button(enabled = !busy && fingerprint != null, onClick = {
                            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setCaptureActivity(PairingScannerActivity::class.java)
                                .setPrompt("Center the whole QR code. Move back slightly if it looks blurred.")
                                .setBeepEnabled(false).setOrientationLocked(false))
                        }) { Text("Scan pairing QR") }
                        TextButton(enabled = !busy, onClick = { manual = true }) { Text("Enter pairing data manually") }
                    }
                    pairing.offered?.let { code ->
                        val qrSection = remember { BringIntoViewRequester() }
                        Column(Modifier.bringIntoViewRequester(qrSection)) {
                            Text(pairing.qrInstruction)
                            val bitmap = remember(code) { pairingQr(code).asImageBitmap() }
                            val side = (LocalConfiguration.current.screenHeightDp * 0.66f).coerceAtMost(340f).dp
                            Image(bitmap, "Pairing QR", Modifier.sizeIn(maxWidth = side).fillMaxWidth().aspectRatio(1f))
                        }
                        LaunchedEffect(code) {
                            androidx.compose.runtime.withFrameNanos { }
                            qrSection.bringIntoView()
                        }
                        TextButton(onClick = {
                            val card = PairingCard.decode(code)
                            val safe = card.copy(relay = card.relay?.copy(code = null)).encode()
                            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Pumping pairing data", safe))
                            notice = "Copied. Verify the peer fingerprint independently when exchanging pairing data."
                        }) { Text("Copy pairing data") }
                        TextButton(onClick = {
                            runtime.cancelDisplayedInvitation(code)
                            pairing.offered = null
                        }) { Text("Hide QR") }
                    }
                }
                if (options.running && status.awaitingApproval) CardBlock {
                    Text("Review shared history", style = MaterialTheme.typography.titleMedium)
                    if (preview == null) Text("Waiting for an authenticated history preview from the paired device.")
                    preview?.let { reviewState ->
                        val count = reviewState.counts
                        if (count.comparisonAvailable) {
                            Text("${count.existingRows} existing items · ${count.newRows} new · ${count.identicalRows} identical")
                            Text("${count.differingRows} differing items · ${count.peerDeletionMarkers} deletion markers on the other device")
                        } else {
                            Text("${count.existingRows} items on this device · ${count.peerRows} on the other device")
                            Text("${count.peerDeletionMarkers} deletion markers on the other device")
                            Text("This larger history will be compared during synchronization. Conflicts appear for review.")
                        }
                        Text("Both devices must approve. Similar entries may need review after the histories are combined.")
                        if (reviewState.approved) Text(when (reviewState.choice) {
                            JoinChoice.MERGE -> "Merge approved. Waiting for the other device."
                            JoinChoice.REPLACE -> "Replacement approved. Waiting for the other device's records."
                            JoinChoice.SHARE -> "Sharing approved. Waiting for the other device to finish replacing its records."
                        })
                        if (!reviewState.approved && (!reviewState.choiceLocked || reviewState.choice == JoinChoice.MERGE)) {
                            Button(enabled = !busy, onClick = { run { runtime.approveMerge(reviewState.stamp) } }) {
                                Text("Merge records")
                            }
                        }
                        if (!reviewState.approved && (!reviewState.choiceLocked || reviewState.choice == JoinChoice.REPLACE)) {
                            if (reviewState.choiceLocked) Text("Review your current records and save a new recovery backup to continue replacing them.")
                            TextButton(enabled = !busy, onClick = { replaceReview = reviewState.stamp }) {
                                Text("Replace this device's records")
                            }
                        }
                        if (reviewState.requestedReplacement && !reviewState.approved && (!reviewState.choiceLocked || reviewState.choice == JoinChoice.SHARE)) {
                            Text("The other device asked to replace its history with yours. Your own records will be kept.")
                            TextButton(enabled = !busy, onClick = {
                                run { runtime.approveMerge(reviewState.stamp, JoinChoice.SHARE) }
                            }) { Text("Share this device's history") }
                        }
                    }
                }
            }
            TextButton(enabled = !busy, onClick = { resetIdentity = true }) { Text("Reset synchronization identity") }
            TextButton(enabled = !busy, onClick = { export.launch("pumping-synchronization-report.json") }) {
                Text("Export synchronization report")
            }
            notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        replaceReview?.let { stamp ->
            AlertDialog(
                onDismissRequest = { replaceReview = null },
                title = { Text("Replace this device's records?") },
                text = { Text("This device will adopt the other device's shared tracking history. Save a recovery backup of your current records first. The other device must also approve.") },
                confirmButton = { TextButton(onClick = {
                    replaceReview = null
                    replacementBackupStamp = stamp
                    replacementBackup.launch("Pumping-before-replacement-" + System.currentTimeMillis() + ".json")
                }) { Text("Save backup and request replacement") } },
                dismissButton = { TextButton(onClick = { replaceReview = null }) { Text("Cancel") } },
            )
        }
        if (manual) AlertDialog(onDismissRequest = { manual = false; manualText = "" },
            title = { Text("Enter pairing data") },
            text = { OutlinedTextField(manualText, { manualText = it.take(1800) }, label = { Text("Pairing data") }) },
            confirmButton = { TextButton(onClick = {
                setReview(PairingReview(manualText.trim(), true))
                manual = false
                manualText = ""
            }) { Text("Review") } },
            dismissButton = { TextButton(onClick = { manual = false; manualText = "" }) { Text("Cancel") } })
        pairing.scanned?.let { artifact ->
            val scan = review ?: return@let
            PairingApprovalDialog(invitation = artifact is InspectedInvitation,
                fingerprint = artifact.peerIdentityId.toHex(), external = scan.external,
                onCancel = { setReview(null); pairing.scanned = null },
                onApprove = {
                    setReview(null)
                    pairing.scanned = null
                    run {
                        pairing.offered = runtime.approve(scan.text)
                        pairing.qrInstruction = "On the device that showed the invitation, tap Scan pairing QR and scan this response. Approve the response there to finish pairing."
                    }
                })
        }
        if (resetIdentity) AlertDialog(
            onDismissRequest = { resetIdentity = false },
            title = { Text("Reset synchronization identity?") },
            text = { Text("Your tracking records stay on this device. The current pairing will end, and you will need to pair again to share changes.") },
            confirmButton = { TextButton(onClick = {
                resetIdentity = false
                run {
                    runtime.resetIdentity()
                    pairing.offered = null
                    notice = "Synchronization identity reset. Enable synchronization to pair again."
                }
            }) { Text("Reset identity") } },
            dismissButton = { TextButton(onClick = { resetIdentity = false }) { Text("Cancel") } },
        )
        if (unpair) AlertDialog(onDismissRequest = { unpair = false }, title = { Text("Disconnect this device?") },
            text = { Text("Your records stay on this device. Disconnecting cannot erase records the other device already received.") },
            confirmButton = { TextButton(onClick = {
                unpair = false
                run { runtime.unpair(); pairing.offered = null }
            }) { Text("Disconnect") } },
            dismissButton = { TextButton(onClick = { unpair = false }) { Text("Cancel") } })
    }
}

@Composable
private fun SettingToggle(label: String, value: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Switch(value, change, modifier = Modifier.semantics { contentDescription = label }, enabled = enabled)
        Text(label)
    }
}
