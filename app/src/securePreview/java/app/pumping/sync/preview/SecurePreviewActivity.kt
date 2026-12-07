package app.pumping.sync.preview

import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.NetworkCapabilities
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.viewModels
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import app.pumping.PumpingApp
import app.pumping.observability.LocalObservability.TestScope
import app.pumping.observability.TestReportControls
import app.pumping.observability.ObservationEvent
import app.pumping.observability.Observation
import org.json.JSONObject
import app.pumping.observability.ResultCode
import us.voidpoint.arqs.e2ee.RelationshipId
import app.pumping.ui.PumpingTheme
import app.pumping.sync.transport.OpaqueSocketTransport
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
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

/** Pairing material remains in memory across configuration changes, never in saved instance state. */
internal data class PairingReview(val text: String, val external: Boolean)

internal class PairingUiState : ViewModel() {
    var pendingScan by mutableStateOf<PairingReview?>(null)
    var reviewedBy by mutableStateOf<SecurePreview?>(null)
    var scannedCard by mutableStateOf<PairingCard?>(null)
    var replace by mutableStateOf<RelationshipId?>(null)
    var scanned by mutableStateOf<InspectedArtifact?>(null)
    var external by mutableStateOf(false)
    var offered by mutableStateOf<String?>(null)
    var qrInstruction by mutableStateOf("")
}

class SecurePreviewActivity : ComponentActivity() {
    private val pairing by viewModels<PairingUiState>()
    internal companion object {
        // Instrumentation can open a disposable replica without touching the operator's preview.
        internal var instrumentationRelaySlot: String? = null
        internal var instrumentationLanEnabled = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fixtureSlot = instrumentationRelaySlot
        val slot = fixtureSlot ?: "device"
        val observer = (application as PumpingApp).observability.testObserver(TestScope.SYNTHETIC_SYNC)
        setContent {
            PumpingTheme(isSystemInDarkTheme()) {
                Surface(Modifier.fillMaxSize()) {
                    val scope = rememberCoroutineScope()
                    var preview by remember { mutableStateOf<SecurePreview?>(null) }
                    var storeWork by remember { mutableStateOf<CompletableJob?>(null) }
                    var transport by remember { mutableStateOf<OpaqueSocketTransport?>(null) }
                    var listener by remember { mutableStateOf<OpaqueSocketTransport.Listener?>(null) }
                    val discovery = remember { AndroidIpDiscovery(this@SecurePreviewActivity) }
                    val lan = remember { PreviewLan(discovery, this@SecurePreviewActivity, observer) }
                    val service = remember {
                        val prefs = getSharedPreferences("preview-lan", MODE_PRIVATE)
                        prefs.getString("service", null) ?: ("pumping-preview-" +
                            UUID.randomUUID().toString().replace("-", "").take(16)).also {
                            prefs.edit().putString("service", it).apply()
                        }
                    }
                    val transportSettings = remember { getSharedPreferences("preview-lan", MODE_PRIVATE) }
                    var lanEnabled by remember { mutableStateOf(if (fixtureSlot == null) transportSettings.getBoolean("enabled", true) else instrumentationLanEnabled) }
                    val relay = remember { previewRelay(this@SecurePreviewActivity, observer, slot) }
                    var relayEnabled by remember { mutableStateOf(relay?.enabled() == true) }
                    var relayServer by rememberSaveable { mutableStateOf(DEFAULT_ARQS_RELAY) }
                    var relayRetry by rememberSaveable { mutableStateOf(false) }
                    var relayAddressEdited by rememberSaveable { mutableStateOf(false) }
                    LaunchedEffect(relay) {
                        val configured = try {
                            relay?.configuredOrigin()
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            null
                        }
                        if (!relayAddressEdited && configured != null) relayServer = configured
                    }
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
                    var scannedCard by pairing::scannedCard
                    var pendingScan by pairing::pendingScan
                    var replace by pairing::replace
                    var external by pairing::external
                    var manual by rememberSaveable { mutableStateOf(false) }
                    var manualData by remember { mutableStateOf("") }
                    var advanced by remember { mutableStateOf(false) }
                    var lanStatus by remember { mutableStateOf("Waiting for pairing") }
                    var offered by pairing::offered
                    var scanned by pairing::scanned
                    var showFingerprint by rememberSaveable { mutableStateOf(false) }
                    var qrInstruction by pairing::qrInstruction
                    var automatic by remember { mutableStateOf(fixtureSlot == null && PreviewSyncJob.enabled(this@SecurePreviewActivity)) }
                    var host by remember { mutableStateOf(PreviewSyncJob.destination(this@SecurePreviewActivity).orEmpty()) }
                    var status by remember { mutableStateOf("Opening synthetic database…") }
                    var busy by remember { mutableStateOf(false) }
                    var count by remember { mutableStateOf("") }

                    fun task(action: suspend (SecurePreview) -> Unit) {
                        val connection = preview ?: return
                        val work = storeWork ?: return
                        if (busy) return
                        busy = true
                        scope.launch {
                            try {
                                withStoreWork(work) {
                                    action(connection)
                                    count = connection.counts()
                                }
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                status = "Action failed. Check pairing or the network and retry."
                            } finally {
                                busy = false
                            }
                        }
                    }

                    fun setRelay(retry: Boolean = false) {
                        val carrier = relay ?: return
                        task {
                            val start = syncClock()
                            relayStatus = if (relayEnabled) "Disabling ARQS…" else "Preparing this device for ARQS…"
                            val outcome = try {
                                if (relayEnabled) carrier.disable() else carrier.enable(relayServer, retry)
                                relayEnabled = carrier.enabled()
                                relayStatus = if (relayEnabled) "This device is registered for ARQS. Preparing its peer route…" else "ARQS disabled."
                                offered = null
                                schedule()
                                ResultCode.SUCCESS
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: UnconfirmedRelayRegistration) {
                                relayRetry = true
                                relayStatus = "The relay did not confirm registration. Automatic retries are paused."
                                ResultCode.PENDING
                            } catch (_: Exception) {
                                relayStatus = "Could not enable ARQS. Check the HTTPS address and connection, then try again."
                                ResultCode.FAILURE
                            }
                            observer.timing(Observation.PREVIEW_RELAY_ACTIVATION, start, outcome)
                        }
                    }

                    LaunchedEffect(Unit) {
                        suspend fun openStore() {
                            val started = syncClock()
                            try {
                                val opened = SecurePreview.open(this@SecurePreviewActivity, slot, observer)
                                opened.use {
                                    val work = SupervisorJob()
                                    try {
                                        it.recoverInbox()
                                        count = it.counts()
                                        storeWork = work
                                        preview = it
                                        if (lanEnabled && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                            transport = OpaqueSocketTransport(observe = observer)
                                        }
                                        observer.timing(Observation.PREVIEW_STORE_OPEN, started)
                                        status = "Ready"
                                        kotlinx.coroutines.awaitCancellation()
                                    } finally {
                                        // Socket callbacks and coordinator work can still be unwinding after disconnect.
                                        withContext(NonCancellable) { work.cancelAndJoin() }
                                    }
                                }
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (failure: Exception) {
                                observer.timing(Observation.PREVIEW_STORE_OPEN, started, ResultCode.FAILURE)
                                android.util.Log.w("PumpingSyncPreview",
                                    "Store open failed: ${failure.javaClass.simpleName}/${failure.cause?.javaClass?.simpleName}")
                                status = "Synthetic security storage unavailable."
                            }
                        }
                        // A stopped Compose window can miss the false value of a UI state key.
                        // Subscribe to the lifecycle itself so the previous store closes before reopening.
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            if (fixtureSlot != null) openStore()
                            else try {
                                PreviewSyncJob.storeLease.withLock { openStore() }
                            } finally {
                                PreviewSyncJob.trigger(this@SecurePreviewActivity)
                            }
                        }
                    }
                    DisposableEffect(lanEnabled) {
                        val watcher = LifecycleEventObserver { _, event ->
                            when (event) {
                                Lifecycle.Event.ON_START -> {
                                    observer(ObservationEvent(Observation.PREVIEW_LIFECYCLE, ResultCode.FOREGROUND))
                                    foreground = true
                                    if (lanEnabled && preview != null && transport == null) {
                                        transport = OpaqueSocketTransport(observe = observer)
                                    }
                                }
                                Lifecycle.Event.ON_STOP -> {
                                    observer(ObservationEvent(Observation.PREVIEW_LIFECYCLE, ResultCode.BACKGROUND))
                                    foreground = false
                                    preview = null
                                    storeWork = null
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
                    val work = storeWork
                    LaunchedEffect(live, replica, work) {
                        if (live == null || replica == null || work == null) return@LaunchedEffect
                        val openedAt = syncClock()
                        try {
                            val owned = withContext(Dispatchers.IO) {
                                live.listen(null, PREVIEW_PORT) { packet ->
                                    runBlocking(work) { replica.receive(packet, relay) }.also {
                                        val applied = syncClock()
                                        scope.launch {
                                            if (!foreground || preview !== replica) return@launch
                                            count = withStoreWork(work) { replica.counts() }
                                            observer.timing(Observation.PREVIEW_UI_UPDATE, applied)
                                        }
                                    }
                                }
                            }
                            listener = owned
                            observer.timing(Observation.PREVIEW_LISTENER, openedAt)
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
                        } catch (failure: Exception) {
                            observer.timing(Observation.PREVIEW_LISTENER, openedAt,
                                if (failure.cause is java.net.BindException) ResultCode.BUSY else ResultCode.FAILURE)
                            lanStatus = "Listener unavailable. Reopen this preview and retry."
                        }
                    }
                    LaunchedEffect(replica) {
                        replica?.committedChanges?.collect {
                            schedule()
                            if (fixtureSlot == null) PreviewSyncJob.trigger(this@SecurePreviewActivity)
                        }
                    }
                    LaunchedEffect(replica) {
                        // Serving a peer can change this device without advancing its local-writer sequence.
                        // Only new incoming work wakes a fresh check; probes and duplicate deliveries stay quiet.
                        replica?.directInboundProgress?.collect { schedule() }
                    }
                    LaunchedEffect(relay) { relay?.routeChanges?.collect { schedule() } }
                    LaunchedEffect(replica) {
                        replica?.lastSuccessfulPath?.collect { success ->
                            if (success != null) {
                                lastPath = if (success.first == app.pumping.observability.PathKind.ARQS) "ARQS" else "LAN/IP"
                                lastConnected = java.time.Instant.ofEpochMilli(success.second)
                                    .atZone(java.time.ZoneId.systemDefault()).toLocalTime().withNano(0).toString()
                            }
                        }
                    }
                    DisposableEffect(foreground, lanEnabled, relayEnabled) {
                        val manager = getSystemService(ConnectivityManager::class.java)
                        val callback = object : ConnectivityManager.NetworkCallback() {
                            override fun onAvailable(network: Network) {
                                scope.launch { schedule() }
                            }
                            override fun onLost(network: Network) {
                                scope.launch { schedule() }
                            }
                        }
                        val registered = if (foreground && (lanEnabled || relayEnabled)) {
                            try {
                                if (lanEnabled) manager.registerNetworkCallback(NetworkRequest.Builder()
                                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
                                else manager.registerDefaultNetworkCallback(callback)
                                true
                            } catch (_: SecurityException) {
                                false
                            }
                        } else false
                        onDispose { if (registered) manager.unregisterNetworkCallback(callback) }
                    }
                    val coordinator = remember(live) { PreviewCoordinator(observer) }
                    LaunchedEffect(live, replica, work, foreground, lanEnabled, relayEnabled) {
                        if (!foreground || replica == null || work == null || (!lanEnabled && !relayEnabled)) return@LaunchedEffect
                        var pollAt = 0L
                        var relayInterval = 8_000L
                        var failureInterval = 2_000L
                        var explicitWake = true
                        var followup = false
                        var activeRounds = 0
                        var retryPull = 0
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
                                withStoreWork(work) {
                                    coordinator.advance(replica, direct, relay.takeIf { relayEnabled },
                                        pollDue = explicitWake || syncClock() >= pollAt, checkDirect = explicitWake || followup)
                                }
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
                            val relayProgress = result.relayReceipts > 0 || result.receivedViaRelay > 0 || result.custody > relayCustody
                            val directProgress = result.directProgress
                            val progressed = directProgress || relayProgress
                            pendingCount = result.pending
                            relayCustody = result.custody
                            receipts += result.directReceipts + result.relayReceipts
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
                                result.relay == ResultCode.UNAVAILABLE && result.relayRouteReady == false ->
                                    "ARQS peer route needed. Enable LAN/IP and ARQS on both paired devices once."
                                result.relay != null -> "ARQS route unavailable. Pending changes stay queued."
                                else -> relayStatus
                            }
                            count = withStoreWork(work) { replica.counts() }
                            if (result.relay != null) {
                                pollAt = syncClock() + if (relayProgress) 800L else relayInterval
                                relayInterval = if (relayProgress) 8_000 else (relayInterval * 2).coerceAtMost(60_000)
                            }
                            val stalledPull = (explicitWake || followup) &&
                                (result.direct != null && result.direct != ResultCode.SUCCESS ||
                                    result.freshness == FreshnessCheck.DIFFERENT)
                            retryPull = if (directProgress || explicitWake) 0 else retryPull
                            if (stalledPull && !directProgress) retryPull++
                            followup = result.needsDirectFollowup ||
                                (stalledPull && retryPull <= 3)
                            activeRounds = if (followup) activeRounds + 1 else 0
                            val idleWait = when {
                                followup && directProgress -> if (activeRounds <= 4) 100L else 500L
                                followup -> (1_000L shl retryPull).coerceAtMost(8_000L)
                                relayProgress && relayEnabled -> 800L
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

                    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
                        val text = result.contents
                        if (text == null) status = "Scan cancelled. Both devices can retry the same QR."
                        else pendingScan = PairingReview(text, false)
                    }
                    LaunchedEffect(replica, pendingScan) {
                        val store = replica ?: return@LaunchedEffect
                        val request = pendingScan
                        val card = if (request == null) scannedCard else null
                        if (request == null && (card == null || pairing.reviewedBy === store)) return@LaunchedEffect
                        try {
                            val available = card ?: PairingCard.decode(requireNotNull(request).text.trim())
                            val approval = withContext(Dispatchers.IO) {
                                val inspected = store.inspectForReview(available.artifact)
                                inspected to store.previousPairing(inspected)
                            }
                            scannedCard = available
                            scanned = approval.first
                            replace = approval.second
                            external = request?.external ?: external
                            pairing.reviewedBy = store
                            pendingScan = null
                            observer(ObservationEvent(Observation.PREVIEW_PAIRING, ResultCode.PENDING))
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (failure: Exception) {
                            scannedCard = null
                            scanned = null
                            pendingScan = null
                            status = if (failure is UnavailablePairingReview)
                                "This response belongs to an expired, cancelled or missing invitation. Show a new invitation QR."
                            else "Invalid or unsupported pairing data. Generate a new code in this version."
                            observer(ObservationEvent(Observation.PREVIEW_PAIRING, ResultCode.INVALID))
                        }
                    }
                    val enabled = preview != null && !busy
                    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        Text("Synthetic synchronization", style = MaterialTheme.typography.headlineSmall)
                        Text("Use only these generated records. Pair while both test devices are physically present.")
                        Text(status)
                        if (lanEnabled) Text(lanStatus)
                        if (relayStatus.isNotBlank()) Text(relayStatus)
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
                                .setCaptureActivity(PairingScannerActivity::class.java)
                                .setPrompt("Center the whole QR code. Move back slightly if it looks blurred.")
                                .setBeepEnabled(false).setOrientationLocked(false))
                        }, enabled = enabled) { Text("Scan pairing QR") }
                        TextButton(onClick = { manual = true }, enabled = enabled) { Text("Enter pairing data manually") }
                        offered?.takeIf { it.startsWith("{") }?.let { code ->
                            Text(qrInstruction)
                            val image = remember(code) { pairingQr(code).asImageBitmap() }
                            val side = (LocalConfiguration.current.screenHeightDp * 0.70f).coerceAtMost(340f).dp
                            Image(image, "Pairing QR", Modifier.sizeIn(maxWidth = side).fillMaxWidth().aspectRatio(1f))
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
                        TestReportControls(TestScope.SYNTHETIC_SYNC) {
                            JSONObject().put("lanEnabled", lanEnabled).put("arqsEnabled", relayEnabled)
                                .put("pendingOperations", pendingCount).put("relayCustody", relayCustody)
                                .put("sessionReceiptCount", receipts).put("interruptedRoutes", failureCount)
                                .put("freshness", freshness?.name ?: "UNVERIFIED")
                                .put("lastVerifiedMillis", verifiedAt ?: JSONObject.NULL)
                                .put("checking", checking).put("lastPath", lastPath ?: JSONObject.NULL)
                        }
                        if (relay != null) TextButton(onClick = { setRelay() }, enabled = enabled) {
                            Text(if (relayEnabled) "Disable ARQS relay" else "Enable ARQS relay")
                        }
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
                                if (!relayEnabled) OutlinedTextField(relayServer, { relayAddressEdited = true; relayServer = it },
                                    label = { Text("Authorized HTTPS relay origin") }, singleLine = true)

                            }
                            TextButton(onClick = {
                                lanEnabled = !lanEnabled
                                if (fixtureSlot == null) transportSettings.edit().putBoolean("enabled", lanEnabled).apply()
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
                    if (relayRetry) AlertDialog(
                        onDismissRequest = { relayRetry = false },
                        title = { Text("Registration unconfirmed") },
                        text = { Text("The relay may have created a device before the connection ended. Retrying can create an additional test registration.") },
                        confirmButton = { TextButton(onClick = { relayRetry = false; setRelay(retry = true) }) { Text("Retry registration") } },
                        dismissButton = { TextButton(onClick = { relayRetry = false }) { Text("Cancel") } },
                    )
                    if (manual) AlertDialog(
                        onDismissRequest = { manual = false },
                        title = { Text("Enter pairing data") },
                        text = { OutlinedTextField(manualData, { manualData = it.take(1801) }, label = { Text("Invitation or response") }) },
                        confirmButton = { TextButton(onClick = {
                            manual = false
                            pendingScan = PairingReview(manualData, true)
                            manualData = ""
                        }) { Text("Review data") } },
                        dismissButton = { TextButton(onClick = { manual = false }) { Text("Cancel") } },
                    )
                    scanned?.takeIf { replica != null && pairing.reviewedBy === replica && pendingScan == null }?.let { artifact ->
                        PairingApprovalDialog(
                            invitation = artifact is InspectedInvitation,
                            fingerprint = artifact.peerIdentityId.toHex(),
                            external = external,
                            replace = replace != null,
                            onCancel = {
                                scanned = null
                                scannedCard = null
                                pairing.reviewedBy = null
                                observer(ObservationEvent(Observation.PREVIEW_PAIRING, ResultCode.CANCELLED))
                                status = "Pairing approval cancelled. Scan again when both devices are present."
                            },
                            onApprove = {
                                task { replica ->
                                    scanned = null
                                    val card = requireNotNull(scannedCard)
                                    scannedCard = null
                                    pairing.reviewedBy = null
                                    try {
                                        val paired = withContext(Dispatchers.IO) { replica.approvePhysicallyScanned(artifact, replace) }
                                        replica.rememberPeerRoute(paired.relationship, card)
                                        val relayHint = try {
                                            relay?.approve(paired.relationship, card.relay, paired.response != null)
                                        } catch (cancel: CancellationException) {
                                            throw cancel
                                        } catch (_: Exception) {
                                            relayStatus = "Identity was approved. ARQS enrollment can retry when both devices enable LAN/IP and the same relay."
                                            null
                                        }
                                        offered = paired.response?.let { makeCard(it, relayHint) }
                                        observer(ObservationEvent(Observation.PREVIEW_PAIRING, ResultCode.SUCCESS))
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

private suspend fun <T> withStoreWork(owner: Job, action: suspend () -> T): T {
    val request = CoroutineScope(currentCoroutineContext().minusKey(Job) + owner).async { action() }
    return try {
        request.await()
    } finally {
        request.cancel()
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
