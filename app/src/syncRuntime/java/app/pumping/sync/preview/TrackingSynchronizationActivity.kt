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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import app.pumping.sync.SyncPairing
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import app.pumping.BuildConfig
import app.pumping.PumpingApp
import app.pumping.data.Settings
import app.pumping.legal.LegalDocument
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
    private val requiredUpdate get() = intent.getBooleanExtra("requiredRemoteUpdate", false)
    private val pairing by viewModels<PairingUiState>()
    private val owner = "synchronization:${System.identityHashCode(this)}"

    override fun onStart() {
        super.onStart()
        if (BuildConfig.TRACKING_SYNC && !requiredUpdate) TrackingSyncRuntime.get(this).setForeground(owner, true)
    }

    override fun onStop() {
        if (BuildConfig.TRACKING_SYNC && !requiredUpdate) TrackingSyncRuntime.get(this).setForeground(owner, false)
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
                if (requiredUpdate) RequiredRemoteUpdate(runtime)
                else Surface(Modifier.fillMaxSize().systemBarsPadding()) { SyncSettings(runtime, settings) }
            }
        }
    }

    @Composable
    private fun RequiredRemoteUpdate(runtime: TrackingSyncRuntime) {
        val options by runtime.options.collectAsStateWithLifecycle()
        val mayDelete by runtime.canDeleteRelay.collectAsStateWithLifecycle()
        val deletion by runtime.relayDeletion.collectAsStateWithLifecycle()
        val scope = rememberCoroutineScope()
        val origin = options.relayOrigin
        var confirmDelete by rememberSaveable { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var message by rememberSaveable { mutableStateOf<String?>(null) }
        fun finishPaused() {
            runtime.deferRemoteUpdate(origin)
            finish()
        }
        fun perform(action: suspend () -> Unit) {
            if (busy) return
            busy = true
            scope.launch {
                try { action() }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { message = "The action could not finish. Review the relay in Synchronization settings." }
                finally { busy = false }
            }
        }
        if (message != null) {
            AlertDialog(onDismissRequest = ::finishPaused, title = { Text("Remote synchronization") },
                text = { Text(message.orEmpty()) },
                confirmButton = { TextButton(onClick = ::finishPaused) { Text("Continue") } })
        } else if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { if (!busy) confirmDelete = false },
                title = { Text("Delete relay data?") },
                text = { Text("Delete this device’s live relay registration and queued data at $origin. Local records, caregiver pairing and independently enabled IP stay available. This cannot recall peer copies or remove every log or other copy.") },
                confirmButton = {
                    TextButton(enabled = !busy && mayDelete, onClick = {
                        perform {
                            runtime.deferRemoteUpdate(origin)
                            runtime.deleteRelayData(origin)
                            if (runtime.relayDeletion.value == RelayDeletion.DELETED) finish()
                            else message = "Relay deletion could not be confirmed. Retry in Synchronization settings. This device keeps its credential for that retry."
                        }
                    }) { Text("Delete relay data") }
                },
                dismissButton = { TextButton(enabled = !busy, onClick = { confirmDelete = false }) { Text("Cancel") } },
            )
        } else {
            RemoteAuthorizationDialog(
                origin = origin, title = "Updated Terms & Privacy",
                dismiss = { if (!busy) finishPaused() },
                alternative = "Pause Remote and continue",
                onAlternative = ::finishPaused,
                cancelLabel = null,
                decline = {
                    if (mayDelete && deletion == RelayDeletion.NONE) confirmDelete = true
                    else message = "This device has no available credential for new deletion. Review Relay registrations in Synchronization settings or contact support@voidpoint.us privately for help."
                },
                explanation = "Remote requires authorization before resuming. Pause keeps local tracking, any enabled IP sync and the retained registration. Live packets may expire. Delete relay data remains available in Synchronization settings.",
                busy = busy,
            ) { terms, collection, sharing ->
                perform {
                    runtime.authorizeRemote(origin, terms, collection, sharing)
                    val current = runtime.options.value
                    if (current.relayOrigin == origin && current.remote) runtime.configure(current)
                    finish()
                }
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
        val deletion by runtime.relayDeletion.collectAsStateWithLifecycle()
        val canDeleteRelay by runtime.canDeleteRelay.collectAsStateWithLifecycle()
        val registration by runtime.relayRegistration.collectAsStateWithLifecycle()
        val repairStatus by runtime.relayRepair.collectAsStateWithLifecycle()
        val relayProof by runtime.relayProof.collectAsStateWithLifecycle()
        val healthyRelay by produceState(false, relayProof, repairStatus) {
            val remaining = relayProof?.let { 90_000L - (syncClock() - it) } ?: 0L
            value = repairStatus == RelayRepairStatus.RECONNECTED && remaining > 0
            if (value) delay(remaining)
            value = false
        }
        val relayInventory by runtime.relayInventory.collectAsStateWithLifecycle()
        var migrationTarget by rememberSaveable { mutableStateOf<String?>(null) }
        var authorizationOrigin by rememberSaveable { mutableStateOf<String?>(null) }
        var authorizationAction by rememberSaveable { mutableStateOf("") }
        var withdrawAuthorization by rememberSaveable { mutableStateOf(false) }
        var inactiveDeleteOrigin by rememberSaveable { mutableStateOf<String?>(null) }
        var reconnect by rememberSaveable { mutableStateOf(false) }
        var repairCode by remember { mutableStateOf("") }
        var repairOffer by remember { mutableStateOf<RelayRepairCode?>(null) }
        val deletionUnresolved = deletion == RelayDeletion.PENDING || deletion == RelayDeletion.CONFIRMED
        val remoteAvailable = deletion == RelayDeletion.NONE
        var deleteRelayOrigin by rememberSaveable { mutableStateOf<String?>(null) }
        val checks by runtime.checks.collectAsStateWithLifecycle()
        val fingerprint by runtime.fingerprint.collectAsStateWithLifecycle()
        var busy by remember { mutableStateOf(false) }
        var remoteTest by remember { mutableStateOf<Job?>(null) }
        var notice by remember { mutableStateOf<String?>(null) }
        var selectedIp by rememberSaveable(options.ip) { mutableStateOf(options.ip) }
        var selectedRemote by rememberSaveable { mutableStateOf(options.remote || runtime.proposesRemote()) }
        var advanced by rememberSaveable { mutableStateOf(false) }
        var server by rememberSaveable(options.relayOrigin) { mutableStateOf(options.relayOrigin) }
        val pairedName by runtime.pairedName.collectAsStateWithLifecycle()
        // Not keyed on the saved value: autosave trims, and resetting the field mid-typing would drop a trailing space.
        var deviceName by rememberSaveable { mutableStateOf(options.deviceName) }
        LaunchedEffect(advanced, options.relayOrigin, registration) {
            if (advanced) runtime.refreshRelayInventory()
        }
        var unpair by rememberSaveable { mutableStateOf(false) }
        var resetIdentity by rememberSaveable { mutableStateOf(false) }
        var disable by rememberSaveable { mutableStateOf(false) }
        var manual by rememberSaveable { mutableStateOf(false) }
        var replaceReview by rememberSaveable { mutableStateOf<String?>(null) }
        var replacementBackupStamp by rememberSaveable { mutableStateOf<String?>(null) }
        var manualText by remember { mutableStateOf("") }
        val review = pairing.pendingScan
        fun setReview(value: PairingReview?) { pairing.pendingScan = value }
        fun run(action: suspend () -> Unit) {
            if (busy) return
            remoteTest?.cancel()
            remoteTest = null
            busy = true
            notice = null
            scope.launch {
                try { action() }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { notice = "Could not complete this action. Check the settings and try again." }
                finally { busy = false }
            }
        }
        fun pendingName(): String? = cleanDeviceName(deviceName).takeIf { it != options.deviceName }
        /** Saves a valid pending name first, so pairing and later messages use it. */
        suspend fun flushName() { pendingName()?.let { runtime.nameDevice(it) } }
        LaunchedEffect(deviceName) {
            if (pendingName() == null) return@LaunchedEffect
            delay(NAME_SAVE_DELAY_MS)
            try { flushName() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { notice = "Could not save the device name. The previous name is kept." }
        }
        val currentName by rememberUpdatedState(deviceName)
        val savedName by rememberUpdatedState(options.deviceName)
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                // Leaving the screen never loses a typed name.
                if (event == Lifecycle.Event.ON_STOP && cleanDeviceName(currentName) != savedName) runtime.nameDeviceDetached(currentName)
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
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
        fun redeemRepair(text: String, qr: Boolean) = run {
            try {
                runtime.submitRelayRepair(text, qr)
                repairCode = ""
                reconnect = false
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                notice = "Could not use this relay code. Check that both devices selected the same server, or ask the other device to create a fresh code."
                reconnect = false
            }
        }
        val repairScanner = rememberLauncherForActivityResult(ScanContract()) { result ->
            result.contents?.let { redeemRepair(it, true) }
        }
        suspend fun saveServer(destination: String) {
            notice = when (runtime.changeRelayServer(options.relayOrigin, destination)) {
                RelayServerChange.CHANGED -> "Relay server saved."
                RelayServerChange.DESTINATION_UNREACHABLE -> "The new relay did not answer. The current server is still selected."
                RelayServerChange.CLEANUP_REQUIRED -> "Old relay deletion is unconfirmed. Retry deletion before changing servers."
                RelayServerChange.OLD_REGISTRATION_UNAVAILABLE -> "The old registration could not be recovered. The current server is still selected. Contact its operator privately."
                RelayServerChange.DESTINATION_CLEANUP_REQUIRED -> "Finish the outstanding deletion for the destination in Relay registrations first."
            }
        }
        fun changeServer(destination: String) = run { saveServer(destination) }
        fun chooseServer(destination: String) {
            if (destination == options.relayOrigin) return
            if (registration in setOf(RelayRegistration.NEVER, RelayRegistration.DELETED) &&
                !(options.running && options.remote)) changeServer(destination)
            else migrationTarget = destination
        }
        fun requestAuthorization(origin: String, action: String) {
            authorizationAction = action
            authorizationOrigin = origin
        }

        val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
            setReview(result.contents?.let { PairingReview(it, false) })
            if (result.contents == null) notice = if (pairing.offered != null && pairing.offeredKind == OfferKind.INVITATION)
                "Scan cancelled. Your invitation is still valid: scan the response again or show the invitation."
                else "Scan cancelled. Nothing was changed."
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
                    notice = "This isn't a valid Pumping pairing code, or its exchange has expired or was cancelled. Nothing was changed."
                }
            }
        }

        val screen = syncScreenState(options, status, pairing.offered != null && pairing.offeredKind == OfferKind.INVITATION)
        val identityReady = fingerprint != null
        val canPair = pairingActions(options, status, identityReady) && !busy
        fun scan(prompt: String) {
            pendingName()?.let(runtime::nameDeviceDetached)
            pairing.qrOpen = false
            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setCaptureActivity(PairingScannerActivity::class.java)
                .setPrompt(prompt).setBeepEnabled(false).setOrientationLocked(false))
        }
        fun showInvitation() = run {
            flushName()
            pairing.offered?.let(runtime::cancelDisplayedInvitation)
            pairing.offer(runtime.invitation(), OfferKind.INVITATION)
        }
        fun cancelPairing() {
            pairing.offered?.let(runtime::cancelDisplayedInvitation)
            pairing.clearOffer()
            notice = "Pairing cancelled. The invitation can no longer be used."
        }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Heading("Synchronization") { TextButton(onClick = ::finish) { Text("Back") } }
            CardBlock(Modifier.testTag("sync-device-name")) {
                CardTitle("This device")
                OutlinedTextField(deviceName, { deviceName = it.take(48) }, Modifier.fillMaxWidth().testTag("device-name"),
                    label = { Text("Device name") }, singleLine = true,
                    supportingText = { Text(if (pendingName() == null) "Shown on the paired device. Saved automatically." else "Shown on the paired device. Saving…") })
            }
            notice?.let { NoticeText(it) }
            CardBlock(Modifier.testTag("sync-status-card")) {
                when (screen) {
                    SyncScreenState.CHECKING -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            CardTitle("Checking pairing…")
                        }
                        Text("Reading this device's saved pairing. Pairing controls appear once it is known.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SyncScreenState.DISABLED -> {
                        CardTitle("Sync between caregivers")
                        Text("Keep pumping, feeding and stash records up to date on two devices, such as yours and another caregiver's. Updates are end‑to‑end encrypted for the one device you pair with.")
                        Text("Devices connect directly over local Wi‑Fi or another IP network, including VPNs such as Tailscale. An optional remote relay holds encrypted updates while the other device is away.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SettingToggle("Local network (IP)", "Same Wi‑Fi, hotspot or VPN", selectedIp, !busy) { selectedIp = it }
                        SettingToggle("Remote synchronization", "Sync when the devices are apart", selectedRemote, !busy && remoteAvailable) { selectedRemote = it }
                        if (selectedRemote) ReasonText("Uses the relay server set in Advanced: ${options.relayOrigin}")
                        if (!remoteAvailable) ReasonText("Review relay deletion in Advanced before turning Remote on.")
                        PrimaryAction("Enable synchronization and pair", !busy && (selectedIp || selectedRemote)) {
                            if (selectedRemote && !runtime.hasRemoteAuthorization(options.relayOrigin)) {
                                requestAuthorization(options.relayOrigin, "setup")
                            } else run {
                                flushName()
                                runtime.configure(options.copy(enabled = true, paused = false, ip = selectedIp, remote = selectedRemote,
                                    deviceName = cleanDeviceName(deviceName)))
                            }
                        }
                        if (!selectedIp && !selectedRemote) ReasonText("Choose at least one way to connect.")
                    }
                    SyncScreenState.DISABLED_PAIRED -> {
                        CardTitle("Synchronization is off")
                        Text("Paired with ${pairedName ?: "a device whose name has not been received"}. The pairing and your records are kept while sync is off.")
                        PrimaryAction("Turn synchronization on", !busy) {
                            if (options.remote && !options.remoteAuthorized) requestAuthorization(options.relayOrigin, "resume")
                            else run { runtime.configure(options.copy(enabled = true, paused = false)) }
                        }
                    }
                    SyncScreenState.UNPAIRED -> {
                        CardTitle("Pair with the other device")
                        Text("Pairing links this device with one device you trust. With both devices together, one shows a QR code and the other scans it, then each approves the other. Nothing is shared until you review the shared history.")
                        PrimaryAction("Show invitation QR", canPair) { showInvitation() }
                        SecondaryAction("Scan pairing QR", canPair) { scan("Scan the invitation QR on the other device.") }
                        TextButton(enabled = canPair, onClick = { manual = true }) { Text("Enter pairing data manually") }
                        if (!identityReady) ReasonText("Preparing this device's secure identity…")
                        TextButton(enabled = !busy, onClick = { run { runtime.disable(); notice = "Setup cancelled. Synchronization is off and nothing was shared." } }) {
                            Text("Cancel setup and turn sync off")
                        }
                    }
                    SyncScreenState.PAIRING -> {
                        CardTitle("Pairing in progress")
                        Text("Your invitation is ready. When the other device shows its response code, scan it here to finish.")
                        PrimaryAction("Scan response", !busy) { scan("Scan the response QR on the other device.") }
                        SecondaryAction("Show invitation again", !busy) { pairing.qrOpen = true }
                        TextButton(enabled = !busy, onClick = ::cancelPairing) { Text("Cancel pairing") }
                    }
                    SyncScreenState.LINKING -> {
                        CardTitle("Device trusted · review shared history")
                        Text("Paired with ${pairedName ?: "a device whose name has not been received yet"}. Records are shared only after both devices approve the shared history below.")
                        if (pairing.offered != null && pairing.offeredKind == OfferKind.RESPONSE) {
                            Text("If the inviting device has not scanned your response yet, show it again.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            SecondaryAction("Show response QR again", !busy) { pairing.qrOpen = true }
                        }
                    }
                    SyncScreenState.OPERATIONAL, SyncScreenState.OFFLINE -> {
                        CardTitle("Paired with ${pairedName ?: "your other device"}")
                        Text(status.lastSynced?.let { "Last synced ${dateTime(it, settings)}" } ?: "Waiting for the first sync with the paired device.")
                        syncProgressSummary(status)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (screen == SyncScreenState.OFFLINE) Text("This device is offline. Changes sync when a connection returns.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        PrimaryAction("Sync now", options.running && !busy && !status.transferring) { run { runtime.syncNow() } }
                    }
                    SyncScreenState.PAUSED -> {
                        CardTitle("Synchronization paused")
                        if (status.paired) Text("Paired with ${pairedName ?: "your other device"}.")
                        Text("Nothing is sent or received until you resume. The pairing and your records are kept.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        status.lastSynced?.let { Text("Last synced ${dateTime(it, settings)}") }
                        PrimaryAction("Resume", !busy) {
                            if (options.remote && !options.remoteAuthorized) requestAuthorization(options.relayOrigin, "resume")
                            else run { runtime.configure(options.copy(paused = false)) }
                        }
                    }
                    SyncScreenState.UNAVAILABLE -> {
                        CardTitle("Synchronization couldn't start")
                        Text(status.actionable ?: "This device's synchronization storage could not be opened.")
                        Text("Your tracking records are not affected.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        PrimaryAction("Retry", !busy) { notice = null; runtime.start() }
                    }
                    SyncScreenState.RESET_REQUIRED -> {
                        CardTitle("Synchronization needs a reset")
                        Text("An earlier unpair or reset did not finish. Your tracking records stay on this device. Reset the synchronization identity to pair again.")
                        PrimaryAction("Reset synchronization identity", !busy) { resetIdentity = true }
                    }
                }
            }
            if (options.running && status.awaitingApproval) ReviewCard(runtime, preview, busy, ::run) { replaceReview = it }
            val determined = screen !in setOf(SyncScreenState.CHECKING, SyncScreenState.UNAVAILABLE, SyncScreenState.RESET_REQUIRED)
            if (options.enabled && determined) CardBlock(Modifier.testTag("sync-connections")) {
                CardTitle("Connections")
                SettingToggle("Local network (IP)", "Same Wi‑Fi, hotspot or VPN", options.ip, !busy) { value ->
                    if (value || options.remote) run { runtime.configure(options.copy(ip = value)) }
                    else notice = "Keep at least one connection on, or turn synchronization off below."
                }
                Text("Finds the paired device automatically on the same Wi‑Fi or hotspot. Over a VPN such as Tailscale, Pumping uses the VPN address the other device shared when you paired; it does not discover new VPN addresses.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val ipTest = ipPeerTest(options, status)
                if (options.ip) CheckAction("Test local connection to paired device", ipTest.enabled && !busy, ipTest.reason, checks[ConnectionCheck.IP_PEER]) {
                    run { runtime.testConnection(remote = false) }
                }
                HorizontalDivider()
                SettingToggle("Remote synchronization", "Sync when the devices are apart", options.effectiveRemote, !busy && remoteAvailable) { value ->
                    if (value && !runtime.hasRemoteAuthorization(options.relayOrigin)) requestAuthorization(options.relayOrigin, "enable")
                    else if (value || options.ip) run { runtime.configure(options.copy(remote = value)) }
                    else notice = "Keep at least one connection on, or turn synchronization off below."
                }
                Text("The relay holds end‑to‑end encrypted updates until the paired device collects them. It can see network addresses, timing and message sizes.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (options.remote && !options.remoteAuthorized && remoteAvailable) {
                    ReasonText("Remote is paused until you authorize this relay. Local tracking and enabled IP are available.")
                    SecondaryAction("Review Remote authorization", !busy) { requestAuthorization(options.relayOrigin, "enable") }
                }
                if (!remoteAvailable) ReasonText("Review relay deletion in Advanced before turning Remote on.")
                if (options.effectiveRemote) {
                    SettingToggle("Use cellular data", "Otherwise the relay is used only on unmetered networks", options.cellular, !busy) {
                        run { runtime.configure(options.copy(cellular = it)) }
                    }
                    ReasonText("Relay server: ${options.relayOrigin}. Change it or test it in Advanced.")
                }
                val relayTest = relayPeerTest(options, status)
                if (status.paired && !status.awaitingApproval) CheckAction("Test remote connection to paired device",
                    !busy && remoteTest == null && remoteAvailable && (!options.remoteAuthorized || relayTest.enabled),
                    if (!remoteAvailable) "Review relay deletion in Advanced." else relayTest.reason, checks[ConnectionCheck.RELAY_PEER]) {
                    if (!options.remoteAuthorized) requestAuthorization(options.relayOrigin, "test-peer")
                    else {
                        remoteTest = scope.launch {
                            try { runtime.testConnection(remote = true) }
                            catch (cancel: CancellationException) { throw cancel }
                            catch (_: Exception) { notice = "The remote connection test could not finish." }
                            finally { remoteTest = null }
                        }
                    }
                }
                if (status.paired && !status.awaitingApproval && remoteAvailable) {
                    when (repairStatus) {
                        RelayRepairStatus.WAITING -> ReasonText("Waiting for the paired caregiver to verify this relay connection.")
                        RelayRepairStatus.EXPIRED -> ReasonText("Relay reconnection expired. Ask the other device for a fresh code.")
                        RelayRepairStatus.CLEANUP_PENDING -> ReasonText("A failed relay link is awaiting cleanup. Retry when the server is reachable.")
                        RelayRepairStatus.ROUTE_UNAVAILABLE -> ReasonText("The previous relay route is unavailable. Reconnect to the existing caregiver.")
                        RelayRepairStatus.RECONNECTED, RelayRepairStatus.IDLE -> Unit
                    }
                    if (repairStatus == RelayRepairStatus.WAITING) {
                        if (repairOffer != null) SecondaryAction("Show link code again", !busy) { reconnect = true }
                        SecondaryAction("Cancel relay reconnection", !busy) {
                            run { runtime.cancelRelayRepair(); repairOffer = null; reconnect = false }
                        }
                    } else if (repairStatus == RelayRepairStatus.CLEANUP_PENDING) {
                        SecondaryAction("Retry link cleanup", !busy && options.running) {
                            run { runtime.retryRelayRepairCleanup() }
                        }
                    } else if (!healthyRelay) {
                        SecondaryAction("Reconnect remote synchronization", !busy && (!options.remoteAuthorized || options.running && options.effectiveRemote) &&
                            registration !in setOf(RelayRegistration.DENIED, RelayRegistration.UNREADABLE)) {
                            if (!options.remoteAuthorized) requestAuthorization(options.relayOrigin, "reconnect")
                            else reconnect = true
                        }
                        if (options.remoteAuthorized && !options.effectiveRemote) ReasonText("Turn on Remote to reconnect the paired device.")
                    }
                }
                relayNotice?.let {
                    NoticeText(it)
                    SecondaryAction("Retry remote setup", options.running && options.remote && !busy &&
                        registration !in setOf(RelayRegistration.DENIED, RelayRegistration.UNREADABLE)) { run { runtime.retryRelay() } }
                }
            }
            if (determined && (options.enabled || status.paired)) CardBlock(Modifier.testTag("sync-manage")) {
                CardTitle("Manage")
                if (options.enabled) {
                    if (options.paused) SecondaryAction("Resume synchronization", !busy && (options.ip || options.remote)) {
                        if (options.remote && !options.remoteAuthorized) requestAuthorization(options.relayOrigin, "resume")
                        else run { runtime.configure(options.copy(paused = false)) }
                    }
                    else SecondaryAction("Pause synchronization", !busy) { run { runtime.configure(options.copy(paused = true)) } }
                    ReasonText("Pause stops syncing on this device until you resume. Nothing is removed.")
                    if (status.pairing != SyncPairing.ABSENT) {
                        SecondaryAction("Turn synchronization off", !busy) { disable = true }
                        ReasonText("Keeps the pairing and your records. Turn it back on to continue.")
                    }
                }
                if (status.paired) {
                    DestructiveAction(if (status.awaitingApproval) "Cancel linking" else "Unpair device", !busy) { unpair = true }
                }
            }
            CardBlock(Modifier.testTag("sync-advanced")) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { advanced = !advanced },
                    verticalAlignment = Alignment.CenterVertically) {
                    CardTitle("Advanced", Modifier.weight(1f))
                    Icon(if (advanced) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (advanced) "Hide advanced" else "Show advanced")
                }
                if (advanced) {
                    // Before registration, saving an address while sync is off stays local.
                    Text("ARQS relay server", fontWeight = FontWeight.SemiBold)
                    Text("Remote synchronization exchanges end‑to‑end encrypted updates through this ARQS server. You can use the default server or one you host.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val typed = relayServerTest(server)
                    OutlinedTextField(server, { server = it.take(255) }, Modifier.fillMaxWidth().testTag("relay-server"), singleLine = true,
                        label = { Text("Server address") }, isError = !typed.enabled,
                        supportingText = { Text(typed.reason ?: "Default: $DEFAULT_ARQS_RELAY") })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SecondaryAction("Save address", !busy && !deletionUnresolved && typed.enabled && relayOrigin(server) != options.relayOrigin) {
                            chooseServer(relayOrigin(server))
                        }
                        if (options.relayOrigin != DEFAULT_ARQS_RELAY || server != DEFAULT_ARQS_RELAY) TextButton(enabled = !busy && !deletionUnresolved, onClick = {
                            server = DEFAULT_ARQS_RELAY
                            chooseServer(DEFAULT_ARQS_RELAY)
                        }) { Text("Restore default") }
                    }
                    val canTestServer = typed.enabled && !busy && remoteAvailable && relayOrigin(server) == options.relayOrigin
                    CheckAction("Test relay server", canTestServer,
                        if (canTestServer) null else "Save the selected address and resolve any relay deletion before testing.",
                        checks[ConnectionCheck.RELAY_SERVER]) {
                        if (!options.remoteAuthorized) requestAuthorization(options.relayOrigin, "test-server")
                        else run { runtime.testRelayServer(options.relayOrigin) }
                    }
                    ReasonText("Checks only that the server answers. It does not register this device or test the paired device.")
                    if (runtime.hasRemoteAuthorization(options.relayOrigin)) {
                        SecondaryAction("Withdraw Remote authorization", !busy) { withdrawAuthorization = true }
                    }
                    HorizontalDivider()
                    when (deletion) {
                        RelayDeletion.NONE -> if (canDeleteRelay) {
                            DestructiveAction("Delete relay data", !busy) { deleteRelayOrigin = options.relayOrigin }
                        }
                        RelayDeletion.PENDING -> {
                            ReasonText("Deletion at ${options.relayOrigin} could not be confirmed. Remote sync is off and this device has kept its registration credential. Retry when the server is reachable. If it still cannot be confirmed, contact the relay operator privately. Keep your credentials and tracking records private.")
                            SecondaryAction("Retry relay deletion", !busy) {
                                run { runtime.deleteRelayData(options.relayOrigin) }
                            }
                        }
                        RelayDeletion.CONFIRMED -> {
                            ReasonText("Relay deletion is confirmed. This device still needs to finish cleaning up its local relay setup.")
                            SecondaryAction("Finish relay cleanup", !busy) {
                                run { runtime.deleteRelayData(options.relayOrigin) }
                            }
                        }
                        RelayDeletion.DELETED -> {
                            ReasonText("This device's live relay data was deleted at ${options.relayOrigin}. Remote sync is off.")
                            SecondaryAction("Set up remote synchronization again", !busy) {
                                if (runtime.hasRemoteAuthorization(options.relayOrigin)) {
                                    run { runtime.reactivateRelay(options.relayOrigin) }
                                } else requestAuthorization(options.relayOrigin, "reactivate")
                            }
                        }
                    }
                    if (relayInventory.any { it.origin != options.relayOrigin }) {
                        HorizontalDivider()
                        Text("Relay registrations", fontWeight = FontWeight.SemiBold)
                        for (entry in relayInventory.filter { it.origin != options.relayOrigin }) {
                            if (entry.origin == null) {
                                ReasonText("An older registration could not be identified. Its stored files are kept.")
                                continue
                            }
                            Text(entry.origin, style = MaterialTheme.typography.bodySmall)
                            when (entry.state) {
                                RelayRegistration.DELETION_PENDING, RelayRegistration.DELETION_CONFIRMED -> {
                                    ReasonText(if (entry.state == RelayRegistration.DELETION_PENDING)
                                        "Deletion is unconfirmed." else "Server deletion is confirmed. Local cleanup is pending.")
                                    SecondaryAction("Retry cleanup", !busy) {
                                        run { runtime.cleanInactiveRelay(entry.origin) }
                                    }
                                }
                                RelayRegistration.ACTIVE, RelayRegistration.RETAINED, RelayRegistration.DENIED -> {
                                    ReasonText("Stored registration. Ordinary sync uses the selected server.")
                                    DestructiveAction("Delete stored relay data", !busy) { inactiveDeleteOrigin = entry.origin }
                                }
                                RelayRegistration.ENROLLING, RelayRegistration.UNREADABLE ->
                                    ReasonText("This registration could not be verified. Its stored files are kept.")
                                RelayRegistration.DELETED -> ReasonText("Deletion confirmed.")
                                RelayRegistration.NEVER -> Unit
                            }
                        }
                    }
                    if (options.enabled && determined) {
                        if (options.ip) {
                            Text("This device's IP addresses", fontWeight = FontWeight.SemiBold)
                            val endpoints = remember(options) { runtime.currentIpCandidates() }
                            SelectionContainer { Text(endpoints.takeIf { it.isNotEmpty() }?.joinToString(" · ") ?: "No usable address detected") }
                        }
                    }
                    fingerprint?.let {
                        Text("This device's fingerprint", fontWeight = FontWeight.SemiBold)
                        SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    val failure = screen == SyncScreenState.UNAVAILABLE || screen == SyncScreenState.RESET_REQUIRED
                    if (options.enabled || identityReady || failure) {
                        SecondaryAction("Export synchronization report", !busy) { export.launch("pumping-synchronization-report.json") }
                        ReasonText("Connection and diagnostic events for troubleshooting. Review the file before sharing it.")
                    }
                    if (identityReady || failure) {
                        DestructiveAction("Reset synchronization identity", !busy) { resetIdentity = true }
                    }
                }
            }
        }
        pairing.offered?.takeIf { pairing.qrOpen }?.let { code ->
            PairingQrScreen(code, pairing.offeredKind,
                onScanResponse = { scan("Scan the response QR on the other device.") },
                onCopy = {
                    val card = PairingCard.decode(code)
                    val safe = card.copy(relay = card.relay?.copy(code = null)).encode()
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Pumping pairing data", safe))
                    notice = "Pairing data copied. Verify the other device's fingerprint independently before approving it."
                },
                onClose = { pairing.qrOpen = false },
                onCancelPairing = ::cancelPairing)
        }
        authorizationOrigin?.let { origin ->
            val action = authorizationAction
            RemoteAuthorizationDialog(
                origin = origin,
                title = if (action == "migration") "Authorize this relay" else "Enable remote synchronization",
                dismiss = { authorizationOrigin = null },
                alternative = "Continue with local only",
                onAlternative = {
                    authorizationOrigin = null
                    if (action in setOf("setup", "resume", "enable")) run {
                        if (action == "setup") flushName()
                        runtime.configure(runtime.options.value.copy(enabled = true, paused = false, ip = true, remote = false))
                    } else notice = "Remote action canceled. You can pair or synchronize over IP."
                },
                explanation = when (action) {
                    "test-server" -> if (options.enabled && options.remote && !options.paused)
                        "Continuing checks this server and resumes the Remote synchronization that you previously requested."
                    else "Continuing authorizes a check of the selected server. The check does not register or turn on Remote."
                    "test-peer" -> "Continuing turns on Remote for this device and tests the existing pairing."
                    "reconnect" -> "Continuing turns on Remote and opens relay reconnection for your existing pairing."
                    else -> null
                },
            ) { terms, collection, sharing ->
                authorizationOrigin = null
                run {
                    runtime.authorizeRemote(origin, terms, collection, sharing)
                    when (action) {
                        "setup" -> {
                            flushName()
                            runtime.configure(options.copy(enabled = true, paused = false, ip = selectedIp, remote = true,
                                deviceName = cleanDeviceName(deviceName)))
                        }
                        "enable", "resume" -> runtime.configure(runtime.options.value.copy(enabled = true, remote = true, paused = false))
                        "test-server" -> {
                            val current = runtime.options.value
                            if (current.enabled && current.remote && !current.paused) runtime.configure(current)
                            runtime.testRelayServer(origin)
                        }
                        "test-peer" -> {
                            runtime.configure(runtime.options.value.copy(remote = true, paused = false))
                            runtime.testConnection(remote = true)
                        }
                        "reconnect" -> {
                            runtime.configure(runtime.options.value.copy(remote = true, paused = false))
                            reconnect = true
                        }
                        "reactivate" -> runtime.reactivateRelay(origin)
                        "migration" -> saveServer(origin)
                    }
                }
            }
        }
        if (withdrawAuthorization) AlertDialog(
            onDismissRequest = { withdrawAuthorization = false },
            title = { Text("Withdraw Remote authorization?") },
            text = { Text("This stops Remote on this device. Local records and any enabled IP connection remain available. Use Delete relay data separately to request removal of the live registration and queued material. Copies already delivered to the paired device remain there.") },
            confirmButton = { TextButton(onClick = {
                withdrawAuthorization = false
                run { runtime.withdrawRemoteAuthorization(); notice = "Remote authorization withdrawn." }
            }) { Text("Withdraw") } },
            dismissButton = { TextButton(onClick = { withdrawAuthorization = false }) { Text("Cancel") } },
        )
        migrationTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { migrationTarget = null },
                title = { Text("Change relay server?") },
                text = { Text("Pumping will check $target first, then delete this device's registration and live relay data at ${options.relayOrigin} if a registration exists. If deletion cannot be confirmed, the old server stays selected. Caregiver pairing, local network sync settings and tracking records stay on this device.") },
                confirmButton = { TextButton(onClick = {
                    migrationTarget = null
                    if (runtime.hasRemoteAuthorization(target)) changeServer(target)
                    else requestAuthorization(target, "migration")
                }) { Text("Change server") } },
                dismissButton = { TextButton(onClick = { migrationTarget = null }) { Text("Cancel") } },
            )
        }
        inactiveDeleteOrigin?.let { origin ->
            AlertDialog(
                onDismissRequest = { inactiveDeleteOrigin = null },
                title = { Text("Delete stored relay data?") },
                text = { Text("Delete this device's registration and associated live data at $origin. The selected relay, caregiver pairing and tracking records stay as they are.") },
                confirmButton = { TextButton(onClick = {
                    inactiveDeleteOrigin = null
                    run { runtime.cleanInactiveRelay(origin) }
                }) { Text("Delete relay data") } },
                dismissButton = { TextButton(onClick = { inactiveDeleteOrigin = null }) { Text("Cancel") } },
            )
        }
        if (reconnect) {
            val offer = repairOffer.takeIf { repairStatus == RelayRepairStatus.WAITING }
            AlertDialog(
                onDismissRequest = { reconnect = false },
                title = { Text("Reconnect remote synchronization") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Both devices need remote sync on and the same relay server, ${options.relayOrigin}. Open Reconnect remote synchronization on both devices. One device creates the code and the other scans it or enters it.")
                        if (offer != null) {
                            SelectionContainer { Text(offer.code, style = MaterialTheme.typography.headlineSmall) }
                            Image(remember(offer) { pairingQr(offer.qr()).asImageBitmap() },
                                contentDescription = "Relay reconnection QR code",
                                modifier = Modifier.size(175.dp).align(Alignment.CenterHorizontally))
                            Text("Keep this code private and share it only with your paired caregiver. Waiting for verification.")
                        } else if (repairStatus == RelayRepairStatus.WAITING) {
                            Text("A reconnection is already in progress.")
                        } else if (repairStatus != RelayRepairStatus.CLEANUP_PENDING) {
                            OutlinedTextField(repairCode, { repairCode = it.take(64) }, singleLine = true,
                                label = { Text("Link code") })
                            SecondaryAction("Scan relay QR", !busy) {
                                repairScanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setCaptureActivity(PairingScannerActivity::class.java)
                                    .setPrompt("Scan the paired caregiver's relay QR.").setBeepEnabled(false))
                            }
                            SecondaryAction("Create link code", !busy) {
                                run { repairOffer = runtime.offerRelayRepair() }
                            }
                        }
                    }
                },
                confirmButton = {
                    if (offer == null && repairStatus !in setOf(RelayRepairStatus.WAITING, RelayRepairStatus.CLEANUP_PENDING)) {
                        TextButton(enabled = !busy && runCatching { RelayRepairCode.manual(repairCode) }.isSuccess,
                            onClick = { redeemRepair(repairCode, false) }) { Text("Use code") }
                    } else TextButton(onClick = { reconnect = false }) { Text("Done") }
                },
                dismissButton = { TextButton(onClick = { reconnect = false }) { Text("Close") } },
            )
        }
        deleteRelayOrigin?.let { origin ->
            AlertDialog(
                onDismissRequest = { deleteRelayOrigin = null },
                title = { Text("Delete relay data?") },
                text = { Text("This permanently deletes this device's registration and associated live data at $origin and turns off remote sync. Your tracking records, caregiver pairing and local network preference stay on this device. Copies already on other devices or in backups, infrastructure logs and registrations on other servers are outside this deletion.") },
                confirmButton = { TextButton(onClick = {
                    deleteRelayOrigin = null
                    run { runtime.deleteRelayData(origin) }
                }) { Text("Delete relay data") } },
                dismissButton = { TextButton(onClick = { deleteRelayOrigin = null }) { Text("Cancel") } },
            )
        }
        if (disable) AlertDialog(onDismissRequest = { disable = false },
            title = { Text("Turn synchronization off?") },
            text = { Text("This device stops syncing. Your records, the pairing and the relay registration are kept, so turning sync back on continues with the same device. To stop sharing with that device permanently, unpair instead.") },
            confirmButton = { TextButton(onClick = { disable = false; run { runtime.disable() } }) { Text("Turn off") } },
            dismissButton = { TextButton(onClick = { disable = false }) { Text("Cancel") } })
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
                    val invitation = artifact is InspectedInvitation
                    run {
                        val response = runtime.approve(scan.text)
                        if (response != null) pairing.offer(response, OfferKind.RESPONSE) else pairing.clearOffer()
                        notice = if (invitation) null
                            else "Paired. Review the shared history on both devices before records are combined."
                    }
                })
        }
        if (resetIdentity) AlertDialog(
            onDismissRequest = { resetIdentity = false },
            title = { Text("Reset synchronization identity?") },
            text = { Text("This replaces this device's synchronization keys and ends any pairing on this device. Your tracking records stay here. Synchronization turns off, and you will need to pair again. It does not delete the relay registration from the server.") },
            confirmButton = { TextButton(onClick = {
                resetIdentity = false
                run {
                    runtime.resetIdentity()
                    pairing.clearOffer()
                    notice = "Synchronization identity reset. Enable synchronization to pair again."
                }
            }) { Text("Reset identity") } },
            dismissButton = { TextButton(onClick = { resetIdentity = false }) { Text("Cancel") } },
        )
        if (unpair) AlertDialog(onDismissRequest = { unpair = false },
            title = { Text(if (status.awaitingApproval) "Cancel linking with this device?" else "Unpair this device?") },
            text = { Text("This device stops trusting ${pairedName ?: "the paired device"} and synchronization turns off. Your records stay on this device. Records the other device already received stay there. To sync again, you will need to pair again.") },
            confirmButton = { TextButton(onClick = {
                unpair = false
                run { runtime.unpair(); pairing.clearOffer(); notice = "Unpaired. Synchronization is off." }
            }) { Text(if (status.awaitingApproval) "Cancel linking" else "Unpair") } },
            dismissButton = { TextButton(onClick = { unpair = false }) { Text("Cancel") } })
    }
}

@Composable
private fun ReviewCard(
    runtime: TrackingSyncRuntime, preview: TrackingMergePreview?, busy: Boolean,
    run: (suspend () -> Unit) -> Unit, replace: (String) -> Unit,
) = CardBlock(Modifier.testTag("sync-review")) {
    CardTitle("Review shared history")
    if (preview == null) Text("Waiting for an authenticated history preview from the paired device. Keep both devices' sync on.")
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
        Text("Both devices must approve. Similar entries may need review after the histories are combined.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (reviewState.approved) Text(when (reviewState.choice) {
            JoinChoice.MERGE -> "Merge approved. Waiting for the other device."
            JoinChoice.REPLACE -> "Replacement approved. Waiting for the other device's records."
            JoinChoice.SHARE -> "Sharing approved. Waiting for the other device to finish replacing its records."
        })
        if (!reviewState.approved && (!reviewState.choiceLocked || reviewState.choice == JoinChoice.MERGE)) {
            PrimaryAction("Merge records", !busy) { run { runtime.approveMerge(reviewState.stamp) } }
        }
        if (!reviewState.approved && (!reviewState.choiceLocked || reviewState.choice == JoinChoice.REPLACE)) {
            if (reviewState.choiceLocked) Text("Review your current records and save a new recovery backup to continue replacing them.")
            TextButton(enabled = !busy, onClick = { replace(reviewState.stamp) }) { Text("Replace this device's records") }
        }
        if (reviewState.requestedReplacement && !reviewState.approved && (!reviewState.choiceLocked || reviewState.choice == JoinChoice.SHARE)) {
            Text("The other device asked to replace its history with yours. Your own records will be kept.")
            TextButton(enabled = !busy, onClick = { run { runtime.approveMerge(reviewState.stamp, JoinChoice.SHARE) } }) {
                Text("Share this device's history")
            }
        }
    }
}

private const val NAME_SAVE_DELAY_MS = 700L

/** Same rules the runtime applies when saving: trimmed, at most 48 characters, no control characters. */
internal fun cleanDeviceName(raw: String): String = raw.trim().take(48).filterNot(Char::isISOControl)

@Composable
private fun CardTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

@Composable
private fun RemoteAuthorizationDialog(
    origin: String,
    title: String,
    dismiss: () -> Unit,
    alternative: String,
    onAlternative: () -> Unit,
    cancelLabel: String? = "Cancel",
    decline: (() -> Unit)? = null,
    explanation: String? = null,
    busy: Boolean = false,
    authorize: (Boolean, Boolean, Boolean) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val hosted = origin == DEFAULT_ARQS_RELAY
    var terms by rememberSaveable(origin) { mutableStateOf(false) }
    var collection by rememberSaveable(origin) { mutableStateOf(false) }
    var sharing by rememberSaveable(origin) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Development review only. Local tracking and IP synchronization are available without Remote.")
                explanation?.let { Text(it) }
                Text("Remote sends pumping, feeding and stash updates between the devices you approve over the internet, including in the background. Records come from your entries, imports and paired devices. Only devices with authorized keys can read the encrypted records.")
                if (hosted) {
                    Text("Voidpoint operates $origin and uses Cloudflare for HTTPS connectivity and protection. The relay and its infrastructure process connection details, device and routing identifiers, timing and delivery metadata to authenticate devices and hold and forward encrypted packets.")
                    Text("Relay delivery can remove queued packets on acknowledgement. Registration and service logs can outlast delivery. In Advanced, withdraw authorization to stop Remote or request deletion of this device's live relay data. This cannot recall copies on the paired device or remove every log or other copy. Contact support@voidpoint.us for privacy requests.")
                } else {
                    Text("Selected server: $origin. Its operator processes encrypted messages and transport details under its own practices. Review that operator's retention, privacy and deletion practices before continuing. Withdraw in Advanced. Delete relay data separately if the server supports it.")
                }
                LegalDocument.entries.forEach { document ->
                    TextButton(onClick = { context.startActivity(document.intent(context)) }) { Text(document.title) }
                }
                if (hosted) SettingToggle("Agree to the hosted Terms of Service", null, terms, BuildConfig.DEBUG) { terms = it }
                SettingToggle("Authorize collection for Remote", "The relay receives the information described above to provide Remote.", collection, BuildConfig.DEBUG) { collection = it }
                SettingToggle("Authorize sharing for Remote", "Allow the described transport providers and your approved paired device to receive the applicable data.", sharing, BuildConfig.DEBUG) { sharing = it }
                if (!BuildConfig.DEBUG) Text("Remote remains unavailable in this build pending approval of the service disclosures.")
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && BuildConfig.DEBUG && collection && sharing && (!hosted || terms),
                onClick = { authorize(terms, collection, sharing) }) { Text("Accept and continue") }
        },
        dismissButton = {
            Column {
                TextButton(enabled = !busy, onClick = onAlternative) { Text(alternative) }
                decline?.let { TextButton(enabled = !busy, onClick = it) { Text("Decline and delete relay data") } }
                cancelLabel?.let { TextButton(enabled = !busy, onClick = dismiss) { Text(it) } }
            }
        },
    )
}

@Composable
private fun PrimaryAction(label: String, enabled: Boolean, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) { Text(label) }

@Composable
private fun SecondaryAction(label: String, enabled: Boolean, onClick: () -> Unit) =
    OutlinedButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) { Text(label) }

@Composable
private fun DestructiveAction(label: String, enabled: Boolean, onClick: () -> Unit) =
    OutlinedButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(label) }

@Composable
private fun ReasonText(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun NoticeText(text: String) = Text(text, Modifier.fillMaxWidth().testTag("sync-notice"),
    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)

/** A manual check with its disabled reason and its own latest result. */
@Composable
private fun CheckAction(label: String, enabled: Boolean, reason: String?, result: String?, onClick: () -> Unit) {
    SecondaryAction(label, enabled, onClick)
    if (!enabled && reason != null) ReasonText(reason)
    result?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun SettingToggle(label: String, detail: String?, value: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = value, enabled = enabled, role = Role.Switch, onValueChange = change)
        .semantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(value, null, enabled = enabled)
    }
}
