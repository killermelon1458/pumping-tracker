package app.pumping.sync.preview

import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.text.selection.SelectionContainer
import app.pumping.sync.transport.AndroidIpDiscovery
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import java.util.UUID
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.pumping.PumpingApp
import app.pumping.observability.Observation
import app.pumping.observability.ResultCode
import us.voidpoint.arqs.e2ee.RelationshipId
import java.time.LocalTime
import app.pumping.ui.PumpingTheme
import app.pumping.sync.transport.OpaqueSocketTransport
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel
import us.voidpoint.arqs.e2ee.InspectedArtifact
import us.voidpoint.arqs.e2ee.InspectedInvitation

internal fun pairingQr(text: String): Bitmap =
    BarcodeEncoder().encodeBitmap(text, BarcodeFormat.QR_CODE, 640, 640)

class SecurePreviewActivity : ComponentActivity() {
    internal companion object {
        // Instrumentation can open a disposable replica without touching the operator's preview.
        internal var instrumentationRelaySlot: String? = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fixtureSlot = instrumentationRelaySlot
        val slot = fixtureSlot ?: "device"
        val observer = (application as PumpingApp).observability::connection
        setContent {
            PumpingTheme(isSystemInDarkTheme()) {
                Surface(Modifier.fillMaxSize()) {
                    val scope = rememberCoroutineScope()
                    var preview by remember { mutableStateOf<SecurePreview?>(null) }
                    var transport by remember { mutableStateOf<OpaqueSocketTransport?>(null) }
                    var listener by remember { mutableStateOf<OpaqueSocketTransport.Listener?>(null) }
                    val discovery = remember { AndroidIpDiscovery(this@SecurePreviewActivity) }
                    val lan = remember { PreviewLan(discovery) }
                    val service = remember {
                        val prefs = getSharedPreferences("preview-lan", MODE_PRIVATE)
                        prefs.getString("service", null) ?: ("pumping-preview-" +
                            UUID.randomUUID().toString().replace("-", "").take(16)).also {
                            prefs.edit().putString("service", it).apply()
                        }
                    }
                    val transportSettings = remember { getSharedPreferences("preview-lan", MODE_PRIVATE) }
                    var lanEnabled by remember { mutableStateOf(fixtureSlot == null && transportSettings.getBoolean("enabled", true)) }
                    val relay = remember { previewRelay(this@SecurePreviewActivity, observer, slot) }
                    var relayEnabled by remember { mutableStateOf(relay?.enabled() == true) }
                    var relayServer by remember { mutableStateOf("") }
                    var relayStatus by remember { mutableStateOf("") }
                    var relayCustody by remember { mutableIntStateOf(0) }
                    val coordinatorWake = remember { Channel<Unit>(Channel.CONFLATED) }
                    var foreground by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
                    fun makeCard(artifact: String, relayHint: RelayHint? = null): String {
                        val card = if (lanEnabled) PairingCard.forListener(this@SecurePreviewActivity, artifact, service, PREVIEW_PORT)
                            else PairingCard(artifact, "", emptyList(), 0)
                        return card.copy(relay = relayHint).encode()
                    }
                    var scheduledAt by remember { mutableLongStateOf(0L) }
                    var pendingCount by remember { mutableIntStateOf(0) }
                    var receipts by remember { mutableIntStateOf(0) }
                    var lastConnected by remember { mutableStateOf<String?>(null) }
                    var lastPath by remember { mutableStateOf<String?>(null) }
                    var failureCount by remember { mutableIntStateOf(0) }
                    var checking by remember { mutableStateOf(false) }
                    var verifiedAt by remember { mutableStateOf<Long?>(null) }
                    var freshness by remember { mutableStateOf<FreshnessCheck?>(null) }
                    fun schedule() {
                        if (scheduledAt == 0L) scheduledAt = syncClock()
                        freshness = null
                        if (coordinatorWake.trySend(Unit).isSuccess) {
                            observer(app.pumping.observability.ObservationEvent(
                                Observation.PREVIEW_TRIGGER, ResultCode.STARTED))
                        }
                    }
                    var scannedCard by remember { mutableStateOf<PairingCard?>(null) }
                    var pendingScan by remember { mutableStateOf<String?>(null) }
                    var replace by remember { mutableStateOf<us.voidpoint.arqs.e2ee.RelationshipId?>(null) }
                    var external by remember { mutableStateOf(false) }
                    var manual by remember { mutableStateOf(false) }
                    var manualData by remember { mutableStateOf("") }
                    var advanced by remember { mutableStateOf(false) }
                    var lanStatus by remember { mutableStateOf("Waiting for pairing") }
                    var offered by remember { mutableStateOf<String?>(null) }
                    var scanned by remember { mutableStateOf<InspectedArtifact?>(null) }
                    var showFingerprint by rememberSaveable { mutableStateOf(false) }
                    var qrInstruction by rememberSaveable { mutableStateOf("") }
                    var automatic by remember { mutableStateOf(fixtureSlot == null && PreviewSyncJob.enabled(this@SecurePreviewActivity)) }
                    var host by remember { mutableStateOf(PreviewSyncJob.destination(this@SecurePreviewActivity).orEmpty()) }
                    var status by remember { mutableStateOf("Opening synthetic database…") }
                    var busy by remember { mutableStateOf(false) }
                    var count by remember { mutableStateOf("") }

                    fun task(action: suspend (SecurePreview) -> Unit) {
                        val connection = preview ?: return
                        if (busy) return
                        busy = true
                        scope.launch {
                            try {
                                action(connection)
                                count = connection.counts()
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                status = "Action failed. Check pairing or the network and retry."
                            } finally {
                                busy = false
                            }
                        }
                    }

                    LaunchedEffect(foreground) {
                        if (!foreground) return@LaunchedEffect
                        suspend fun openStore() {
                            try {
                                val opened = SecurePreview.open(this@SecurePreviewActivity, slot, observer)
                                opened.use {
                                    it.recoverInbox()
                                    count = it.counts()
                                    preview = it
                                    if (lanEnabled && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                        transport = OpaqueSocketTransport(observe = observer)
                                    }
                                    status = "Ready"
                                    kotlinx.coroutines.awaitCancellation()
                                }
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                status = "Synthetic security storage unavailable."
                            }
                        }
                        if (fixtureSlot != null) openStore()
                        else try {
                            PreviewSyncJob.storeLease.withLock { openStore() }
                        } finally {
                            PreviewSyncJob.trigger(this@SecurePreviewActivity)
                        }
                    }
                    DisposableEffect(lanEnabled) {
                        val watcher = LifecycleEventObserver { _, event ->
                            when (event) {
                                Lifecycle.Event.ON_START -> {
                                    foreground = true
                                    if (lanEnabled && preview != null && transport == null) {
                                        transport = OpaqueSocketTransport(observe = observer)
                                    }
                                }
                                Lifecycle.Event.ON_STOP -> {
                                    foreground = false
                                    preview = null
                                    transport?.close()
                                    transport = null
                                    if (listener != null) status = "Listener stopped in the background."
                                    listener = null
                                }
                                else -> Unit
                            }
                        }
                        lifecycle.addObserver(watcher)
                        onDispose {
                            lifecycle.removeObserver(watcher)
                            transport?.close()
                            transport = null
                        }
                    }

                    val live = transport
                    val replica = preview
                    LaunchedEffect(live, replica) {
                        if (live == null || replica == null) return@LaunchedEffect
                        try {
                            val owned = withContext(Dispatchers.IO) {
                                live.listen(null, PREVIEW_PORT) { packet ->
                                    runBlocking { replica.receive(packet) }.also {
                                        val applied = syncClock()
                                        scope.launch {
                                            if (!foreground || preview !== replica) return@launch
                                            count = replica.counts()
                                            observer.timing(Observation.PREVIEW_UI_UPDATE, applied)
                                        }
                                    }
                                }
                            }
                            listener = owned
                            try {
                                discovery.advertise(owned.port, service).collect { }
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                // Direct QR endpoints remain usable without discovery registration.
                                kotlinx.coroutines.awaitCancellation()
                            }
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            lanStatus = "Listener unavailable. Reopen this preview and retry."
                        }
                    }
                    LaunchedEffect(replica) {
                        replica?.committedChanges?.collect {
                            schedule()
                            if (fixtureSlot == null) PreviewSyncJob.trigger(this@SecurePreviewActivity)
                        }
                    }
                    DisposableEffect(foreground, lanEnabled, relayEnabled) {
                        val manager = getSystemService(ConnectivityManager::class.java)
                        val callback = object : ConnectivityManager.NetworkCallback() {
                            override fun onAvailable(network: Network) {
                                scope.launch { schedule() }
                            }
                            override fun onLost(network: Network) {
                                scope.launch { freshness = null }
                            }
                        }
                        val registered = if (foreground && (lanEnabled || relayEnabled)) {
                            try {
                                manager.registerDefaultNetworkCallback(callback)
                                true
                            } catch (_: SecurityException) {
                                false
                            }
                        } else false
                        onDispose { if (registered) manager.unregisterNetworkCallback(callback) }
                    }
                    val coordinator = remember(live) { PreviewCoordinator(observer) }
                    LaunchedEffect(live, replica, foreground, lanEnabled, relayEnabled) {
                        if (!foreground || replica == null || (!lanEnabled && !relayEnabled)) return@LaunchedEffect
                        var pollAt = 0L
                        var relayInterval = 8_000L
                        var failureInterval = 2_000L
                        var explicitWake = true
                        var followup = false
                        var activeRounds = 0
                        while (true) {
                            if (scheduledAt != 0L) {
                                observer.timing(Observation.PREVIEW_SCHEDULE, scheduledAt)
                                scheduledAt = 0L
                            }
                            val direct: (suspend (RelationshipId) -> app.pumping.sync.transport.OpaqueRoute?)? =
                                if (lanEnabled && live != null) { peer ->
                                    lan.connect(replica, peer, replica.peerRoute(peer),
                                        host.trim().takeIf { it.isNotEmpty() }, live) {
                                        lanStatus = "Identity approved. Looking for the peer on LAN…"
                                    }
                                } else null
                            checking = true
                            val result = try {
                                coordinator.advance(replica, direct, relay.takeIf { relayEnabled },
                                    pollDue = explicitWake || syncClock() >= pollAt, checkDirect = explicitWake || followup)
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                if (!foreground || preview !== replica) return@LaunchedEffect
                                status = "Synthetic state unavailable. Retrying queued synchronization."
                                delay(failureInterval)
                                failureInterval = (failureInterval * 2).coerceAtMost(60_000)
                                continue
                            } finally {
                                checking = false
                            }
                            if (result.freshness != null || result.direct != null) freshness = result.freshness
                            if (result.freshness == FreshnessCheck.VERIFIED) verifiedAt = replica.lastReconciliation.value
                            val progressed = result.directReceipts > 0 || result.relayReceipts > 0 || result.custody > relayCustody
                            pendingCount = result.pending
                            relayCustody = result.custody
                            receipts += result.directReceipts + result.relayReceipts
                            if (result.directReceipts > 0 || result.relayReceipts > 0) {
                                lastPath = if (result.relayReceipts > 0) "ARQS" else "LAN/IP"
                                lastConnected = LocalTime.now().withNano(0).toString()
                            }
                            if (result.direct == ResultCode.FAILURE || result.direct == ResultCode.TIMEOUT) failureCount++
                            lanStatus = when {
                                !result.paired -> "Waiting for pairing"
                                result.direct == ResultCode.SUCCESS -> "LAN authenticated. ${result.pending} changes pending."
                                result.direct != null -> "LAN peer unavailable. Pending changes stay queued."
                                else -> lanStatus
                            }
                            relayStatus = when {
                                !result.paired -> "ARQS enabled. Pair the devices to enroll the relay route."
                                result.relay == ResultCode.SUCCESS -> "ARQS relay checked. Application receipts clear pending sends."
                                result.relay != null -> "ARQS route unavailable. Pending changes stay queued."
                                else -> relayStatus
                            }
                            count = replica.counts()
                            if (result.relay != null) {
                                pollAt = syncClock() + relayInterval
                                relayInterval = if (progressed) 8_000 else (relayInterval * 2).coerceAtMost(60_000)
                            }
                            followup = result.freshness == FreshnessCheck.RECEIVED || result.directReceipts > 0
                            activeRounds = if (followup) activeRounds + 1 else 0
                            val idleWait = when {
                                followup -> if (activeRounds <= 4) 200L else 8_000L
                                result.pending > result.custody && progressed -> 250L
                                result.pending > result.custody -> failureInterval.also {
                                    failureInterval = (failureInterval * 2).coerceAtMost(60_000)
                                }
                                relayEnabled && result.paired -> (pollAt - syncClock()).coerceAtLeast(1_000L)
                                else -> Long.MAX_VALUE
                            }
                            explicitWake = withTimeoutOrNull(idleWait) { coordinatorWake.receive(); true } ?: false
                            if (explicitWake || progressed) {
                                relayInterval = 8_000L
                                failureInterval = 2_000L
                            }
                        }
                    }

                    fun inspectCard(text: String, fromExternalSource: Boolean) {
                        task {
                            try {
                                val card = PairingCard.decode(text.trim())
                                val approval = withContext(Dispatchers.IO) {
                                    val inspected = it.inspect(card.artifact)
                                    inspected to it.previousPairing(inspected)
                                }
                                scanned = approval.first
                                replace = approval.second
                                scannedCard = card
                                external = fromExternalSource
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                status = "Invalid or unsupported pairing data. Generate a new code in this version."
                            }
                        }
                    }

                    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
                        val text = result.contents
                        if (text == null) status = "Scan cancelled. Both devices can retry the same QR."
                        else pendingScan = text
                    }
                    LaunchedEffect(replica, pendingScan, busy) {
                        val text = pendingScan
                        if (replica != null && text != null && !busy) {
                            pendingScan = null
                            inspectCard(text, false)
                        }
                    }
                    val enabled = preview != null && !busy
                    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        Text("Synthetic synchronization", style = MaterialTheme.typography.headlineSmall)
                        Text("Use only these generated records. Pair while both test devices are physically present.")
                        Text(status)
                        if (lanEnabled) Text(lanStatus)
                        if (relayEnabled) Text(relayStatus)
                        preview?.let { replica ->
                            TextButton(onClick = { showFingerprint = !showFingerprint }) {
                                Text(if (showFingerprint) "Hide this device fingerprint" else "Show this device fingerprint")
                            }
                            if (showFingerprint) Text(replica.fingerprint())
                        }
                        Button(onClick = {
                            task {
                                val artifact = withContext(Dispatchers.IO) { it.invitation() }
                                val hint = try {
                                    relay?.invite()
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (_: Exception) {
                                    relayStatus = "Could not create an ARQS link invitation. Check the relay and generate a new invitation to retry."
                                    null
                                }
                                offered = makeCard(artifact, hint)
                                qrInstruction = "On the other device, tap Scan pairing QR and scan this invitation directly from this screen."
                                status = "Waiting for the other device to show its response QR."
                            }
                        }, enabled = enabled) { Text("Show invitation QR") }
                        Button(onClick = {
                            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setBeepEnabled(false).setOrientationLocked(false))
                        }, enabled = enabled) { Text("Scan pairing QR") }
                        TextButton(onClick = { manual = true }, enabled = enabled) { Text("Enter pairing data manually") }
                        offered?.takeIf { it.startsWith("{") }?.let { code ->
                            Text(qrInstruction)
                            val image = remember(code) { pairingQr(code).asImageBitmap() }
                            Image(image, "Pairing QR", Modifier.size(300.dp))
                            TextButton(onClick = {
                                val manualCard = PairingCard.decode(code).let { it.copy(relay = it.relay?.copy(code = null)) }.encode()
                                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Pumping pairing data", manualCard))
                                status = "Pairing data copied. Verify fingerprints separately if exchanging it externally."
                            }) { Text("Copy pairing data") }
                            TextButton(onClick = { offered = null }) { Text("Hide QR") }
                        }
                        Text(count)
                        if (lanEnabled || relayEnabled) {
                            Text(when {
                                checking -> "Checking for updates…"
                                pendingCount > 0 && pendingCount == relayCustody -> "Changes queued at the relay, awaiting the other device."
                                pendingCount > 0 -> "$pendingCount changes pending delivery."
                                freshness == FreshnessCheck.VERIFIED -> "Both devices reconciled at the last check."
                                freshness == FreshnessCheck.CHECKPOINT_REQUIRED -> "History recovery is needed. Remote freshness is unverified."
                                else -> "Remote freshness is unverified."
                            })
                            verifiedAt?.let {
                                val time = java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withNano(0)
                                Text("Last verified reconciliation · $time")
                            }
                            TextButton(onClick = { coordinator.retryDirect(); schedule() }, enabled = enabled) { Text("Sync now") }
                        }
                        Button(onClick = { task { it.seed(); status = "Synthetic session added." } }, enabled = enabled) {
                            Text("Add synthetic session")
                        }
                        Button(onClick = {
                            task { it.seedFeedingAndStash(); status = "Synthetic feed and stash withdrawal added." }
                        }, enabled = enabled) { Text("Add synthetic feed and stash") }
                        TextButton(onClick = { advanced = !advanced }) { Text("Connection options") }
                        if (advanced) {
                            Text(when {
                                lanEnabled && relayEnabled -> "LAN/IP and ARQS enabled"
                                relayEnabled -> "ARQS only"
                                lanEnabled -> "LAN/IP only"
                                else -> "All transports disabled"
                            })
                            Text("Last authenticated transport · ${lastPath ?: "none"}")
                            Text("Pending operations · $pendingCount · Authenticated receipts this screen · $receipts")
                            Text("Last successful exchange · ${lastConnected ?: "None"}")
                            Text("Interrupted authenticated routes this screen · $failureCount")
                            Text("Wi-Fi Direct and Google Nearby are unavailable in this preview.")
                            if (relay != null) {
                                Text("ARQS HTTPS relay · ${if (relayEnabled) "enabled" else "disabled"}")
                                if (relayEnabled) Text("Relay custody · $relayCustody awaiting application receipts")
                                if (!relayEnabled) OutlinedTextField(relayServer, { relayServer = it },
                                    label = { Text("Authorized HTTPS relay origin") }, singleLine = true)
                                TextButton(onClick = {
                                    task {
                                        if (relayEnabled) relay.disable() else relay.enable(relayServer)
                                        relayEnabled = relay.enabled()
                                        offered = null
                                        schedule()
                                    }
                                }, enabled = enabled && (relayEnabled || relayServer.isNotBlank())) {
                                    Text(if (relayEnabled) "Disable ARQS" else "Register synthetic device and enable ARQS")
                                }
                            }
                            TextButton(onClick = {
                                lanEnabled = !lanEnabled
                                transportSettings.edit().putBoolean("enabled", lanEnabled).apply()
                                if (!lanEnabled) {
                                    lanStatus = "LAN disabled on this device."
                                }
                                offered = null
                                schedule()
                            }) { Text(if (lanEnabled) "Disable LAN" else "Enable LAN") }
                            OutlinedTextField(host, { host = it }, label = { Text("Fallback host only · port 38493") }, singleLine = true)
                            TextButton(onClick = { coordinator.retryDirect(); schedule() }) { Text("Retry connection") }
                            TextButton(onClick = {
                                task {
                                    if (!automatic) withContext(Dispatchers.IO) { it.activeRelationship() }
                                    automatic = !automatic
                                    PreviewSyncJob.configure(this@SecurePreviewActivity, automatic, host.trim().ifEmpty { null })
                                }
                            }, enabled = enabled && fixtureSlot == null && (automatic || lanEnabled || relayEnabled)) {
                                Text(if (automatic) "Disable background sync" else "Enable background sync on unmetered networks")
                            }
                        }
                    }
                    if (manual) AlertDialog(
                        onDismissRequest = { manual = false },
                        title = { Text("Enter pairing data") },
                        text = { OutlinedTextField(manualData, { manualData = it.take(1801) }, label = { Text("Invitation or response") }) },
                        confirmButton = { TextButton(onClick = {
                            manual = false
                            inspectCard(manualData, true)
                            manualData = ""
                        }) { Text("Review data") } },
                        dismissButton = { TextButton(onClick = { manual = false }) { Text("Cancel") } },
                    )
                    scanned?.let { artifact ->
                        PairingApprovalDialog(
                            invitation = artifact is InspectedInvitation,
                            fingerprint = artifact.peerIdentityId.toHex(),
                            external = external,
                            replace = replace != null,
                            onCancel = {
                                scanned = null
                                status = "Pairing approval cancelled. Scan again when both devices are present."
                            },
                            onApprove = {
                                scanned = null
                                task { replica ->
                                    try {
                                        val paired = withContext(Dispatchers.IO) { replica.approvePhysicallyScanned(artifact, replace) }
                                        val card = requireNotNull(scannedCard)
                                        replica.rememberPeerRoute(paired.relationship, card)
                                        val relayHint = try {
                                            relay?.approve(paired.relationship, card.relay, paired.response != null)
                                        } catch (cancel: CancellationException) {
                                            throw cancel
                                        } catch (_: Exception) {
                                            relayStatus = "Identity was approved. ARQS enrollment failed. Verify both devices enabled the same relay and scan again."
                                            null
                                        }
                                        offered = paired.response?.let { makeCard(it, relayHint) }
                                        coordinator.retryDirect()
                                        schedule()
                                        qrInstruction = "On the device that made the invitation, tap Scan pairing QR and scan this response directly from this screen."
                                        status = if (paired.response != null) "Response ready. The other device still needs to approve it."
                                            else "Pairing complete. The devices can now exchange synthetic records."
                                    } catch (cancel: CancellationException) {
                                        throw cancel
                                    } catch (_: Exception) {
                                        status = "Pairing could not be completed. Check that the response belongs to the current invitation, or start with a new invitation."
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

}

@Composable
internal fun PairingApprovalDialog(
    invitation: Boolean,
    fingerprint: String,
    onCancel: () -> Unit,
    onApprove: () -> Unit,
    external: Boolean = false,
    replace: Boolean = false,
) {
    var details by remember { mutableStateOf(external) }
    var comparison by remember { mutableStateOf("") }
    val matches = comparison.filterNot { it.isWhitespace() || it == ':' || it == '-' }.equals(fingerprint, true)
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (invitation) "Approve invitation?" else "Approve response?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (external) {
                    Text("Verify the full peer fingerprint in person or over a separate authenticated channel. Do not rely on a fingerprint sent with the pairing data.")
                    OutlinedTextField(comparison, { comparison = it.take(160) }, label = { Text("Independently verified full fingerprint") })
                    if (!matches) Text("Approval requires the complete matching fingerprint.")
                } else Text("Approve only if you scanned this code directly from the intended device’s screen while the device is with you. Cancel if the code came from a message, photo, or another source.")
                if (replace) Text("This device is already known. Approving a new exchange replaces its previous pairing on this device. Approving the same exchange retries it.")
                Text(if (invitation) "After approving, show your response QR to the device that invited you."
                    else "Approval completes pairing for this invitation.")
                TextButton(onClick = { details = !details }) {
                    Text(if (details) "Hide peer fingerprint" else "Show peer fingerprint")
                }
                if (details) SelectionContainer { Text(fingerprint) }
            }
        },
        confirmButton = { TextButton(onClick = onApprove, enabled = !external || matches) {
            Text(if (external) "Approve verified device" else "I scanned it directly · Approve")
        } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
