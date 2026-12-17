package app.pumping.sync.preview

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.UserManager
import androidx.room.withTransaction
import app.pumping.BuildConfig
import app.pumping.PumpingApp
import app.pumping.data.Backup
import app.pumping.legal.RemoteAuthorizationStore
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatus
import app.pumping.sync.TrackingSyncStatusStore
import app.pumping.sync.transport.AndroidIpDiscovery
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.OpaqueSocketTransport
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import us.voidpoint.arqs.e2ee.InspectedArtifact
import us.voidpoint.arqs.e2ee.RelationshipId

internal data class TrackingSyncOptions(
    val enabled: Boolean,
    val paused: Boolean,
    val ip: Boolean,
    val remote: Boolean,
    val cellular: Boolean,
    val relayOrigin: String,
    val deviceName: String,
    val remoteAuthorized: Boolean = true,
) {
    val effectiveRemote get() = remote && remoteAuthorized
    val suspended get() = paused || !(ip || effectiveRemote)
    val running get() = enabled && !suspended
}

internal data class LocalPairing(
    val pairing: SyncPairing,
    val peerName: String? = null,
    val review: TrackingMergePreview? = null,
    val mutualAt: Long? = null,
    val peerCoverageAt: Long? = null,
    val pending: Int = 0,
    val custody: Int = 0,
)

/** Separate manual checks. Relay server reachability never implies that the paired device answered. */
internal enum class ConnectionCheck { IP_PEER, RELAY_SERVER, RELAY_PEER }

/** Pairing states that a local read may replace. Determined states only change through a pass or an action. */
private val UNDETERMINED = setOf(SyncPairing.UNKNOWN, SyncPairing.UNAVAILABLE, SyncPairing.RESET_REQUIRED)
private const val START_FAILURE = "Synchronization could not start. Retry, or reset the synchronization identity if this continues."
private const val RESET_FAILURE = "Reset the synchronization identity before pairing again."

/** Android scheduling and UI ownership for the existing secure coordinator. */
internal class TrackingSyncRuntime internal constructor(
    private val app: PumpingApp,
    private val authorization: RemoteAuthorizationStore = RemoteAuthorizationStore(app),
    private val relayProvider: (String) -> PreviewRelayPort,
) {
    private constructor(app: PumpingApp) : this(app, relayProvider = { origin ->
        requireNotNull(previewRelay(app, app.observability::connection, trackingRelaySlot(origin)))
    })
    private val optionsFile = app.getSharedPreferences("tracking-sync-v1", Context.MODE_PRIVATE)
    private val _options = MutableStateFlow(readOptions())
    val options = _options.asStateFlow()
    private val _pairedName = MutableStateFlow<String?>(null)
    val pairedName = _pairedName.asStateFlow()
    private val _preview = MutableStateFlow<TrackingMergePreview?>(null)
    val preview = _preview.asStateFlow()
    private val _fingerprint = MutableStateFlow<String?>(null)
    val fingerprint = _fingerprint.asStateFlow()
    private val _relayNotice = MutableStateFlow<String?>(null)
    val relayNotice = _relayNotice.asStateFlow()
    private val _checks = MutableStateFlow<Map<ConnectionCheck, String>>(emptyMap())
    val checks = _checks.asStateFlow()
    private fun report(kind: ConnectionCheck, result: String?) {
        _checks.value = if (result == null) _checks.value - kind else _checks.value + (kind to result)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val observe = app.observability::connection
    private fun relayFor(origin: String) = relayProvider(origin)
    private var relay = relayFor(_options.value.relayOrigin)
    private val _relayDeletion = MutableStateFlow(relay.deletion())
    val relayDeletion = _relayDeletion.asStateFlow()
    private val _canDeleteRelay = MutableStateFlow(relay.hasRegistration())
    val canDeleteRelay = _canDeleteRelay.asStateFlow()
    private val _relayRegistration = MutableStateFlow(relay.registration())
    val relayRegistration = _relayRegistration.asStateFlow()
    private val _relayRepair = MutableStateFlow(RelayRepairStatus.IDLE)
    val relayRepair = _relayRepair.asStateFlow()
    private val _relayProof = MutableStateFlow<Long?>(null)
    val relayProof = _relayProof.asStateFlow()
    private val _relayInventory = MutableStateFlow<List<RelayRegistrationSummary>>(emptyList())
    val relayInventory = _relayInventory.asStateFlow()
    private val passLock = Mutex()
    private val configurationLock = Mutex()
    private val backgroundPass = java.util.concurrent.atomic.AtomicReference<Job?>(null)
    /** Serializes opening and replacing [secure], independently of [passLock], so local reads never wait for transport. */
    private val openLock = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val retryIp = java.util.concurrent.atomic.AtomicBoolean()
    private val discovery = AndroidIpDiscovery(app)
    private val lan = PreviewLan(discovery, app, observe)
    private val connections = app.getSystemService(ConnectivityManager::class.java)
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    private val foregroundOwners = mutableSetOf<String>()
    private var foreground: Job? = null
    private var stop: Job? = null
    private data class MutedRelayRoute(val port: PreviewRelayPort, val peer: RelationshipId, val generation: String)
    private var secure: SecurePreview? = null
    private val socketService = optionsFile.getString("discovery", null)
        ?: ("pumping-preview-" + UUID.randomUUID().toString().replace("-", "").take(16)).also {
            check(optionsFile.edit().putString("discovery", it).commit())
        }

    init {
        if (relay.deletion() != RelayDeletion.NONE) _options.value = _options.value.withoutRelay()
        publishOptions(_options.value)
        if (relay.deletion() == RelayDeletion.CONFIRMED) scope.launch {
            try { passLock.withLock { finishRelayDeletion() } }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { /* Keep the durable confirmation and let the user retry local cleanup. */ }
        }
    }

    private fun readOptions() = TrackingSyncOptions(
        optionsFile.getBoolean("enabled", false), optionsFile.getBoolean("paused", false),
        optionsFile.getBoolean("ip", true), optionsFile.getBoolean("remote", false),
        optionsFile.getBoolean("cellular", true), optionsFile.getString("relay", null) ?: DEFAULT_ARQS_RELAY,
        optionsFile.getString("deviceName", "").orEmpty(),
    ).let { it.copy(remoteAuthorized = authorization.allows(it.relayOrigin)) }

    fun proposesRemote() = BuildConfig.DEBUG && !optionsFile.contains("remote")

    fun hasRemoteAuthorization(origin: String) = authorization.allows(origin)

    fun needsRemoteUpdate(): Boolean {
        val value = _options.value
        return BuildConfig.DEBUG && value.enabled && value.remote && !value.paused &&
            !authorization.allows(value.relayOrigin) && !authorization.deferred(value.relayOrigin) &&
            relay.deletion() == RelayDeletion.NONE
    }

    fun deferRemoteUpdate(origin: String) {
        if (_options.value.relayOrigin == origin && !authorization.allows(origin)) authorization.defer(origin)
    }

    suspend fun authorizeRemote(origin: String, terms: Boolean, collection: Boolean, sharing: Boolean) =
        configurationLock.withLock {
            require(origin == relayOrigin(origin))
            withContext(Dispatchers.IO) { authorization.grant(origin, terms, collection, sharing) }
        }

    suspend fun withdrawRemoteAuthorization() = configurationLock.withLock {
        withContext(NonCancellable) {
            val before = _options.value
            // Revoke at the carrier gate before canceling jobs or touching retained routes.
            withContext(Dispatchers.IO) { authorization.withdraw(before.relayOrigin) }
            _options.value = before.copy(remote = false)
            stopPasses()
            saveOptions(before.copy(remote = false))
        }
    }

    private fun publishOptions(value: TrackingSyncOptions) {
        val current = TrackingSyncStatusStore.status.value
        TrackingSyncStatusStore.publish(current.copy(enabled = value.enabled, paused = value.suspended,
            custody = if (value.running && value.effectiveRemote) current.custody else 0))
    }

    private suspend fun instance(): SecurePreview = openLock.withLock {
        secure ?: SecurePreview.openTracking(app, observe).also {
            it.localTransportIntent = {
                val options = _options.value
                if (!options.running) 0 else
                    (if (options.ip) SyncTransport.IP.bit else 0) or
                        (if (options.effectiveRemote && authorization.allows(options.relayOrigin) && relay.deletion() == RelayDeletion.NONE) SyncTransport.RELAY.bit else 0)
            }
            it.setLocalDeviceName(_options.value.deviceName)
            secure = it
            _fingerprint.value = withContext(Dispatchers.IO) { it.fingerprint() }
        }
    }

    private fun offline() = connections.activeNetwork == null

    /**
     * Publishes the durable pairing from local storage only: no transport work and no [passLock]. An installation
     * that never attached synchronization storage is read as unpaired without creating an identity.
     * Returns false when synchronization storage could not be opened.
     */
    suspend fun refreshPairing(): Boolean = try {
        val local = localPairingOverride?.invoke() ?: when {
            secure == null && !_options.value.enabled && !SecurePreview.trackingStorePresent(app) ->
                LocalPairing(SyncPairing.ABSENT)
            secure == null && SecurePreview.trackingIdentityFenced(app) -> null
            else -> readLocal(instance())
        }
        if (local == null) publishFailure(fenced = true) else publishLocal(local)
        local != null
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        publishFailure(fenced = runCatching { SecurePreview.trackingIdentityFenced(app) }.getOrDefault(false))
        false
    }

    /** Durable relationship, authorization and freshness: local database reads only. */
    private suspend fun readLocal(replica: SecurePreview): LocalPairing {
        val peer = withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() } ?: return LocalPairing(SyncPairing.ABSENT)
        val approved = replica.isAuthorized(peer)
        if (approved) replica.loadTrackingStatus(peer)
        return LocalPairing(
            if (approved) SyncPairing.PAIRED else SyncPairing.LINKING, replica.peerDeviceName(peer),
            if (approved) null else replica.mergePreview(peer),
            replica.lastReconciliation.value.takeIf { approved }, replica.lastPeerCoverage.value.takeIf { approved },
            if (approved) replica.pendingCount(peer) else 0,
            if (approved && _options.value.running && networkEligible()) relay.custodyCount(replica, peer) else 0,
        )
    }

    /** Applies only while the pairing is undetermined; a completed pass or an explicit action is never overwritten. */
    private fun publishLocal(local: LocalPairing) {
        val options = _options.value
        var applied = false
        TrackingSyncStatusStore.update { current ->
            applied = current.pairing in UNDETERMINED
            if (!applied) current else current.copy(
                enabled = options.enabled, paused = options.suspended, pairing = local.pairing,
                mutualAt = local.mutualAt, peerCoverageAt = local.peerCoverageAt, offline = offline(),
                pending = local.pending, custody = local.custody,
                actionable = _relayNotice.value.takeIf { !options.ip },
            )
        }
        if (applied) {
            _pairedName.value = local.peerName
            _preview.value = local.review
        }
    }

    private fun publishFailure(fenced: Boolean) {
        val options = _options.value
        TrackingSyncStatusStore.update { current ->
            current.copy(enabled = options.enabled, paused = options.suspended, transferring = false,
                pairing = if (fenced) SyncPairing.RESET_REQUIRED else SyncPairing.UNAVAILABLE,
                actionable = if (fenced) RESET_FAILURE else START_FAILURE)
        }
    }

    private fun TrackingSyncOptions.withoutRelay() = copy(remote = false, paused = paused || !ip)

    suspend fun configure(value: TrackingSyncOptions) = configurationLock.withLock {
        val deletion = relay.deletion()
        if (value.relayOrigin != _options.value.relayOrigin) {
            // Explicit migration handles credential validation and old-server deletion.
            require(!(_options.value.running && _options.value.remote) &&
                relay.registration() in setOf(RelayRegistration.NEVER, RelayRegistration.DELETED))
        }
        val targetDeletion = if (value.relayOrigin == _options.value.relayOrigin) deletion
            else relayFor(value.relayOrigin).deletion()
        val eligible = value.copy(remoteAuthorized = authorization.allows(value.relayOrigin))
        val desired = if (targetDeletion == RelayDeletion.NONE) eligible else eligible.withoutRelay()
        // Complete the committed change even if the settings Activity closes.
        withContext(NonCancellable) { saveOptions(desired) }
    }

    private suspend fun saveOptions(value: TrackingSyncOptions) {
        withContext(Dispatchers.IO) {
            check(optionsFile.edit().putBoolean("enabled", value.enabled).putBoolean("paused", value.paused)
                .putBoolean("ip", value.ip).putBoolean("remote", value.remote)
                .putBoolean("cellular", value.cellular).putString("relay", value.relayOrigin)
                .putString("deviceName", value.deviceName).commit())
        }
        applyOptions(value.copy(remoteAuthorized = authorization.allows(value.relayOrigin)))
    }

    private suspend fun stopPasses() {
        scheduler.cancel(RECOVERY_JOB)
        scheduler.cancel(IMMEDIATE_JOB)
        backgroundPass.get()?.cancelAndJoin()
        foreground?.cancelAndJoin()
        foreground = null
        secure?.clearRecordActivity()
        secure?.clearRelayProof()
        _relayProof.value = null
        TrackingSyncStatusStore.update { it.copy(transferring = false) }
    }

    suspend fun deleteRelayData(origin: String) = configurationLock.withLock {
        deleteSelectedRelay(origin)
    }

    private suspend fun deleteSelectedRelay(origin: String) {
        require(origin == _options.value.relayOrigin)
        withContext(NonCancellable) {
            if (relay.deletion() == RelayDeletion.NONE) {
                val previous = _options.value
                _options.value = previous.withoutRelay()
                try {
                    stopPasses()
                    passLock.withLock { relay.beginDeletion(origin) }
                } catch (failure: Exception) {
                    _options.value = if (relay.deletion() == RelayDeletion.NONE) previous else previous.withoutRelay()
                    publishOptions(_options.value)
                    scheduleRecovery()
                    if (foregroundOwners.isNotEmpty()) start()
                    throw failure
                } finally {
                    publishRelayDeletion()
                }
            }
            saveOptions(_options.value.withoutRelay())
            if (relay.deletion() == RelayDeletion.CONFIRMED) passLock.withLock { finishRelayDeletion() }
        }
        val target = relay
        if (target.deletion() != RelayDeletion.PENDING) return
        try { attemptRelayDeletion(target, origin) }
        finally {
            withContext(NonCancellable) {
                publishRelayDeletion()
                passLock.withLock { finishRelayDeletion() }
            }
        }
    }

    private suspend fun attemptRelayDeletion(target: PreviewRelayPort, origin: String) {
        try {
            // LAN passes have resumed. This one explicit request uses the fenced registration only.
            withTimeoutOrNull(12_000L) { target.confirmDeletion(origin) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Ambiguous or rejected requests leave the credential and fence in place.
        }
    }

    private suspend fun finishRelayDeletion() {
        if (relay.deletion() == RelayDeletion.CONFIRMED) {
            relay.finishDeletion { SecurePreview.discardRelayAttempts(app, it) }
        }
        publishRelayDeletion()
    }

    private fun publishRelayDeletion() {
        _relayDeletion.value = relay.deletion()
        _canDeleteRelay.value = relay.hasRegistration()
        _relayRegistration.value = relay.registration()
    }

    suspend fun refreshRelayInventory() {
        _relayInventory.value = scanRelayInventory(app, observe)
    }

    suspend fun changeRelayServer(expectedOrigin: String, raw: String): RelayServerChange = configurationLock.withLock {
        val before = _options.value
        require(before.relayOrigin == expectedOrigin)
        val origin = relayOrigin(raw)
        if (origin == expectedOrigin) return@withLock RelayServerChange.CHANGED
        val destination = relayFor(origin)
        if (destination.deletion() in setOf(RelayDeletion.PENDING, RelayDeletion.CONFIRMED)) {
            return@withLock RelayServerChange.DESTINATION_CLEANUP_REQUIRED
        }
        if (relay.registration() !in setOf(RelayRegistration.NEVER, RelayRegistration.DELETED) ||
            before.running && before.remote) {
            require(authorization.allows(origin)) { "Review the new relay's authorization first." }
            // Explicit unauthenticated preflight before destroying any old registration.
            val reachable = try { withTimeoutOrNull(6_000L) { destination.checkServer(origin) } == true }
                catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { false }
            if (!reachable) return@withLock RelayServerChange.DESTINATION_UNREACHABLE
        }

        // A registration may have completed during preflight. Drain ordinary work before classifying the old slot.
        try {
            val oldRegistration = withContext(NonCancellable) {
                _options.value = before.withoutRelay()
                stopPasses()
                passLock.withLock { relay.registration() }
            }
            if (oldRegistration !in setOf(RelayRegistration.NEVER, RelayRegistration.DELETED)) {
                if (!relay.hasRegistration() && relay.deletion() != RelayDeletion.CONFIRMED) {
                    return@withLock RelayServerChange.OLD_REGISTRATION_UNAVAILABLE
                }
                deleteSelectedRelay(expectedOrigin)
                if (relay.deletion() != RelayDeletion.DELETED) return@withLock RelayServerChange.CLEANUP_REQUIRED
            }
            val remote = before.remote && authorization.allows(origin) && destination.deletion() == RelayDeletion.NONE
            val selected = before.copy(relayOrigin = origin, remote = remote,
                paused = before.paused || !remote && !before.ip)
            withContext(NonCancellable) {
                // Legacy inactive slots can still have their carrier enabled bit set. A deliberate
                // migration must revalidate the destination registration before its first use.
                destination.disable()
                saveOptions(selected)
            }
            refreshRelayInventory()
            RelayServerChange.CHANGED
        } finally {
            if (_options.value.relayOrigin == expectedOrigin && relay.deletion() == RelayDeletion.NONE) {
                // No deletion fence was committed. Preserve the old preferences, including on cancellation.
                withContext(NonCancellable) { saveOptions(before) }
            }
        }
    }

    suspend fun cleanInactiveRelay(origin: String) = configurationLock.withLock {
        require(origin == relayOrigin(origin) && origin != _options.value.relayOrigin)
        val target = relayFor(origin)
        require(target.configuredOrigin() == origin)
        withContext(NonCancellable) {
            if (target.deletion() == RelayDeletion.NONE) target.beginDeletion(origin)
        }
        try {
            if (target.deletion() == RelayDeletion.PENDING) attemptRelayDeletion(target, origin)
        } finally {
            withContext(NonCancellable) {
                if (target.deletion() == RelayDeletion.CONFIRMED) {
                    target.finishDeletion { SecurePreview.discardRelayAttempts(app, it) }
                }
                refreshRelayInventory()
            }
        }
    }

    suspend fun offerRelayRepair(): RelayRepairCode = passLock.withLock {
        val replica = instance()
        val peer = requireNotNull(withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() })
        val carrier = requireNotNull(prepareRelay())
        val offer = withTimeoutOrNull(8_000L) { carrier.issueRepair(replica, peer) }
        _relayRepair.value = carrier.repairStatus(peer)
        requestNow()
        requireNotNull(offer)
    }

    suspend fun submitRelayRepair(raw: String, qr: Boolean) = passLock.withLock {
        val code = if (qr) RelayRepairCode.decode(raw, _options.value.relayOrigin).code else RelayRepairCode.manual(raw)
        val replica = instance()
        val peer = requireNotNull(withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() })
        val carrier = requireNotNull(prepareRelay())
        check(withTimeoutOrNull(12_000L) { carrier.redeemRepair(replica, peer, code); true } == true)
        _relayRepair.value = carrier.repairStatus(peer)
        requestNow()
    }

    suspend fun cancelRelayRepair() = passLock.withLock {
        relay.cancelRepair()
        _relayRepair.value = relay.repairStatus(null)
        request()
    }

    suspend fun retryRelayRepairCleanup() = passLock.withLock {
        val carrier = requireNotNull(prepareRelay())
        withTimeoutOrNull(8_000L) { carrier.retryRouteCleanup(force = true) }
        _relayRepair.value = carrier.repairStatus(null)
        request()
    }

    suspend fun reactivateRelay(origin: String) = configurationLock.withLock {
        require(origin == _options.value.relayOrigin)
        require(authorization.allows(origin))
        withContext(NonCancellable) {
            passLock.withLock { relay.allowRegistrationAfterDeletion() }
            // Explicit consent to a new registration. Leave the global pause/enable preference alone.
            saveOptions(_options.value.copy(remote = true))
        }
    }

    private suspend fun applyOptions(value: TrackingSyncOptions) {
        val sameOrigin = _options.value.relayOrigin == value.relayOrigin
        _options.value = if (sameOrigin) value else value.copy(remote = false)
        _checks.value = emptyMap()
        publishOptions(_options.value)
        stopPasses()
        passLock.withLock {
            if (!value.effectiveRemote || !value.enabled || relay.configuredOrigin()?.let { it != value.relayOrigin } == true)
                relay.disable()
            if (!sameOrigin) {
                relay = relayFor(value.relayOrigin)
                _relayRepair.value = RelayRepairStatus.IDLE
            }
            _options.value = value
            publishOptions(value)
            publishRelayDeletion()
        }
        scheduleRecovery()
        if (foregroundOwners.isNotEmpty()) start()
    }

    suspend fun nameDevice(name: String) {
        val value = name.trim().take(48).filterNot(Char::isISOControl)
        withContext(Dispatchers.IO) { check(optionsFile.edit().putString("deviceName", value).commit()) }
        _options.value = _options.value.copy(deviceName = value)
        passLock.withLock { secure?.setLocalDeviceName(value) }
        request()
    }

    /** Saves a pending name even if the settings screen is closing. Never touches the synchronization identity. */
    fun nameDeviceDetached(name: String) {
        scope.launch { runCatching { nameDevice(name) } }
    }

    /** The relay this installation is registered with, if any. Local storage only; never contacts the relay. */

    fun setForeground(owner: String, value: Boolean) {
        if (value) {
            foregroundOwners += owner
            stop?.cancel()
            start()
        } else {
            foregroundOwners -= owner
            stop?.cancel()
            stop = scope.launch {
                delay(900)
                if (foregroundOwners.isEmpty()) {
                    foreground?.cancelAndJoin()
                    foreground = null
                    secure?.clearRecordActivity()
                    TrackingSyncStatusStore.update { it.copy(transferring = false) }
                    scheduleRecovery()
                }
            }
        }
    }

    fun request() { wake.trySend(Unit) }

    fun requestNow() {
        retryIp.set(true)
        request()
    }

    /** Also used by settings to retry after a start failure. */
    fun start() {
        if (!_options.value.running) {
            // Paused or disabled: still read the durable pairing so settings never guess it.
            if (TrackingSyncStatusStore.status.value.pairing in UNDETERMINED) scope.launch { refreshPairing() }
            return
        }
        scheduleRecovery()
        request()
        if (foreground?.isActive == true) return
        foreground = scope.launch {
            try {
                observe(ObservationEvent(Observation.PREVIEW_LIFECYCLE, ResultCode.STARTED))
                // Authoritative local pairing first; the pass loop below may wait for passLock and the network.
                if (!refreshPairing()) return@launch
                val replica = passLock.withLock { instance() }
                foregroundPasses(replica)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                publishFailure(fenced = runCatching { SecurePreview.trackingIdentityFenced(app) }.getOrDefault(false))
            }
        }
    }

    private fun networkEligible(): Boolean {
        val settings = _options.value
        if (!settings.effectiveRemote || relay.deletion() != RelayDeletion.NONE ||
            !authorization.allows(settings.relayOrigin)) return false
        if (settings.cellular) return true
        val network = connections.activeNetwork ?: return false
        return connections.getNetworkCapabilities(network)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    private suspend fun prepareRelay(): PreviewRelayPort? {
        if (!_options.value.running || !networkEligible()) return null
        if (relay.registration() in setOf(RelayRegistration.DENIED, RelayRegistration.UNREADABLE)) {
            _relayNotice.value = "The current relay registration is unavailable. Review it in Advanced."
            publishRelayDeletion()
            return null
        }
        if (relay.enabled() && relay.configuredOrigin() == _options.value.relayOrigin) {
            val replica = secure
            val peer = withContext(Dispatchers.IO) { replica?.activeRelationshipOrNull() }
            try { if (replica == null || peer == null || replica.peerAllows(peer, SyncTransport.RELAY)) {
                withTimeoutOrNull(2_000L) { relay.retryRouteCleanup() }
            } }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { observe(ObservationEvent(Observation.RELAY_PEER_ROUTE, ResultCode.PENDING, PathKind.ARQS)) }
            return relay
        }
        return try {
            relay.enable(_options.value.relayOrigin)
            _relayNotice.value = null
            publishRelayDeletion()
            relay
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: UnconfirmedRelayRegistration) {
            _relayNotice.value = "The relay did not confirm setup. Check the connection before retrying registration."
            null
        } catch (_: Exception) {
            publishRelayDeletion()
            _relayNotice.value = "Remote sync is unavailable. Check the relay address or connection."
            null
        }
    }

    suspend fun syncNow() {
        passLock.withLock { secure?.retryCheckpoint() }
        requestNow()
    }

    suspend fun retryRelay() {
        require(_options.value.running && networkEligible())
        passLock.withLock {
            if (!_options.value.running || !networkEligible()) return
            relay.enable(_options.value.relayOrigin, retryUnconfirmed = true)
            publishRelayDeletion()
        }
        _relayNotice.value = null
        request()
    }

    private suspend fun directRoute(replica: SecurePreview, peer: RelationshipId, socket: OpaqueSocketTransport, discover: Boolean): OpaqueRoute? =
        if (_options.value.running && _options.value.ip) lan.connect(replica, peer, replica.peerRoute(peer), null, socket, allowDiscovery = discover) {}
        else null

    private suspend fun foregroundPasses(replica: SecurePreview) = coroutineScope {
        val listenerWork = SupervisorJob(currentCoroutineContext()[Job])
        val socket = OpaqueSocketTransport(observe = observe)
        val coordinator = PreviewCoordinator(observe)
        // Eligibility is keyed by the retained route. Wakes and network changes do not restart the idle timer.
        val mutedRoute = MutableStateFlow<MutedRelayRoute?>(null)
        val mutedWorker = launch {
            mutedRoute.collectLatest { route ->
                if (route != null) {
                    drainMutedRelay {
                        if (!_options.value.running || !_options.value.effectiveRemote) RelayInboxSlice.STOPPED
                        else if (!networkEligible()) RelayInboxSlice.RETRY
                        else route.port.mutedInboxSlice(replica, route.peer, route.generation)
                    }
                    request() // A verified resume can now use ordinary coordination.
                }
            }
        }
        val connectionCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = requestNow()
            override fun onLost(network: Network) = requestNow()
        }
        connections.registerDefaultNetworkCallback(connectionCallback)
        if (_options.value.ip) launch {
            val listener = withContext(Dispatchers.IO) {
                socket.listen(null, TRACKING_PORT) { packet ->
                    runBlocking(listenerWork) {
                        check(_options.value.running && _options.value.ip)
                        replica.receive(packet, relay.takeIf { networkEligible() })
                    }
                }
            }
            try {
                discovery.advertise(listener.port, socketService).collect {}
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // The bound listener can still be reached through QR route hints.
            }
        }
        launch {
            replica.committedChanges.collect {
                request()
                scheduleImmediate()
                val peer = withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() }
                if (peer != null && replica.isAuthorized(peer)) {
                    val pending = replica.pendingCount(peer)
                    TrackingSyncStatusStore.update { current ->
                        if (current.paired) current.copy(pending = pending) else current
                    }
                }
            }
        }
        launch { replica.directInboundProgress.collect { request() } }
        launch {
            combine(replica.lastReconciliation, replica.lastPeerCoverage) { mutual, coverage -> mutual to coverage }
                .collect { (mutual, coverage) ->
                    val current = TrackingSyncStatusStore.status.value
                    if (current.paired && !current.awaitingApproval) {
                        TrackingSyncStatusStore.publish(current.copy(mutualAt = mutual, peerCoverageAt = coverage))
                    }
                }
        }
        launch {
            observeRecordActivity(replica.transferAt, ::syncClock) { active ->
                TrackingSyncStatusStore.update { it.copy(transferring = active && _options.value.running) }
            }
        }
        launch { relay.routeChanges.collect { request() } }
        var cooldown = ACTIVE_INTERVAL
        var nextRelaySetup = 0L
        try {
            while (_options.value.running) {
                val productive = passLock.withLock {
                    val peer = withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() }
                    if (peer == null) {
                        mutedRoute.value = null
                        if (syncClock() >= nextRelaySetup) {
                            nextRelaySetup = syncClock() + IDLE_INTERVAL
                            prepareRelay()
                        }
                        update(replica, null, null)
                        return@withLock false
                    }
                    replica.recoverInbox()
                    val carrier = if (syncClock() >= nextRelaySetup) {
                        nextRelaySetup = syncClock() + IDLE_INTERVAL
                        prepareRelay()
                    } else relay.takeIf { networkEligible() && it.enabled() }
                    val direct: (suspend (RelationshipId) -> OpaqueRoute?)? =
                        if (_options.value.ip) { target -> directRoute(replica, target, socket, true) } else null
                    val previousCustody = TrackingSyncStatusStore.status.value.custody
                    if (retryIp.getAndSet(false)) coordinator.retryDirect()
                    val outcome = coordinator.advance(replica, direct, carrier, pollDue = true, checkDirect = true)
                    update(replica, peer, outcome)
                    mutedRoute.value = if (_options.value.effectiveRemote && !replica.peerAllows(peer, SyncTransport.RELAY)) {
                        relay.mutedRouteGeneration(peer)?.let { MutedRelayRoute(relay, peer, it) }
                    } else null
                    outcome.directProgress || outcome.receivedViaRelay > 0 || outcome.relayReceipts > 0 ||
                        outcome.custody > previousCustody && outcome.pending > outcome.custody
                }
                val wait = if (productive) ACTIVE_INTERVAL else cooldown
                cooldown = if (productive) ACTIVE_INTERVAL else (cooldown * 2).coerceAtMost(IDLE_INTERVAL)
                if (withTimeoutOrNull(wait) { wake.receive() } != null) cooldown = ACTIVE_INTERVAL
            }
        } finally {
            mutedWorker.cancel()
            listenerWork.cancel()
            socket.close()
            connections.unregisterNetworkCallback(connectionCallback)
        }
    }

    private suspend fun update(replica: SecurePreview, peer: RelationshipId?, result: PreviewCoordinator.Outcome?) {
        val current = _options.value
        _relayRepair.value = relay.repairStatus(peer)
        if (_relayRepair.value == RelayRepairStatus.RECONNECTED && current.effectiveRemote && relay.enabled()) {
            _relayProof.value = replica.lastRelayProofAt
        } else {
            replica.clearRelayProof()
            _relayProof.value = null
        }
        publishRelayDeletion()
        val approved = peer?.let { replica.isAuthorized(it) } == true
        if (peer != null && approved) replica.loadTrackingStatus(peer)
        _pairedName.value = peer?.let { replica.peerDeviceName(it) }
        _preview.value = peer?.takeUnless { approved }?.let { replica.mergePreview(it) }
        TrackingSyncStatusStore.publish(TrackingSyncStatus(
            enabled = current.enabled, paused = current.suspended, offline = offline(),
            pairing = when { peer == null -> SyncPairing.ABSENT; approved -> SyncPairing.PAIRED; else -> SyncPairing.LINKING },
            transferring = current.running && recordActivityRemaining(replica.transferAt.value, syncClock()) > 0,
            pending = result?.pending ?: 0, custody = result?.custody ?: 0,
            mutualAt = replica.lastReconciliation.value.takeIf { approved },
            peerCoverageAt = replica.lastPeerCoverage.value.takeIf { approved },
            actionable = _relayNotice.value.takeIf { !current.ip },
        ))
    }

    suspend fun invitation(): String = passLock.withLock {
        check(_options.value.running)
        val replica = instance()
        check(withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() } == null)
        val carrier = prepareRelay()
        card(withContext(Dispatchers.IO) { replica.invitation(10 * 60_000L) }, carrier?.invite())
    }

    suspend fun inspect(raw: String): InspectedArtifact = withContext(Dispatchers.IO) {
        passLock.withLock { instance().inspectForReview(PairingCard.decode(raw).artifact) }
    }

    suspend fun approve(raw: String): String? = passLock.withLock {
        check(_options.value.running)
        val replica = instance()
        val card = PairingCard.decode(raw)
        val result = withContext(Dispatchers.IO) {
            val artifact = replica.inspectForReview(card.artifact)
            check(replica.activeRelationshipOrNull() == null || replica.previousPairing(artifact) != null)
            replica.approvePhysicallyScanned(artifact)
        }
        replica.rememberPeerRoute(result.relationship, card)
        val hint = try {
            prepareRelay()?.approve(result.relationship, card.relay, result.response != null)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            _relayNotice.value = "Relay enrollment will retry when both devices can connect by IP."
            null
        }
        update(replica, result.relationship, null)
        request()
        result.response?.let { card(it, hint) }
    }

    fun currentIpCandidates(): List<String> =
        if (_options.value.ip) PairingCard.forListener(app, "route", socketService, TRACKING_PORT).addresses else emptyList()

    private fun card(artifact: String, hint: RelayHint?): String =
        (if (_options.value.ip) PairingCard.forListener(app, artifact, socketService, TRACKING_PORT)
        else PairingCard(artifact, "", emptyList(), 0)).copy(relay = hint).encode()

    suspend fun approveMerge(stamp: String, action: JoinChoice = JoinChoice.MERGE,
        writeRecovery: (suspend (ByteArray) -> Unit)? = null,
    ) = passLock.withLock {
        val replica = instance()
        val peer = withContext(Dispatchers.IO) { replica.activeRelationship() }
        val saved = if (action == JoinChoice.REPLACE) {
            val writer = requireNotNull(writeRecovery)
            val backup = app.repository.db.withTransaction {
                require(replica.mergePreview(peer)?.stamp == stamp) { "The history changed. Review the new preview." }
                Backup(app.repository, app.settings).export().encodeToByteArray()
            }
            writer(backup)
            true
        } else false
        replica.approveMerge(peer, stamp, action, if (saved) { _ -> Unit } else null)
        update(replica, peer, null)
        requestNow()
    }

    fun cancelDisplayedInvitation(text: String) {
        scope.launch {
            try {
                passLock.withLock {
                    val replica = secure ?: return@withLock
                    withContext(Dispatchers.IO) { replica.cancelPendingInvitation(PairingCard.decode(text).artifact) }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { observe(ObservationEvent(Observation.PREVIEW_PAIRING, ResultCode.FAILURE)) }
        }
    }

    suspend fun resetIdentity() {
        val settings = _options.value
        configure(settings.copy(paused = true))
        try {
            passLock.withLock {
                relay.queueRouteRevocation()
                openLock.withLock {
                    secure = null
                    _fingerprint.value = null
                    val replica = SecurePreview.resetTrackingIdentity(app, observe)
                    secure = replica
                    _fingerprint.value = withContext(Dispatchers.IO) { replica.fingerprint() }
                }
                _preview.value = null
                _pairedName.value = null
                TrackingSyncStatusStore.publish(TrackingSyncStatus(pairing = SyncPairing.ABSENT))
            }
        } finally {
            configure(settings.copy(enabled = false, paused = false))
        }
    }

    suspend fun unpair() {
        val settings = _options.value
        configure(settings.copy(paused = true))
        passLock.withLock {
            val replica = try { instance() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                relay.queueRouteRevocation()
                SecurePreview.fenceTrackingIdentity(app)
                openLock.withLock { secure = null }
                _fingerprint.value = null
                _preview.value = null
                _pairedName.value = null
                TrackingSyncStatusStore.publish(TrackingSyncStatus(pairing = SyncPairing.RESET_REQUIRED, actionable = RESET_FAILURE))
                return@withLock
            }
            val peer = withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() }
            if (peer != null) {
                relay.queueRouteRevocation(peer)
                replica.revokeTrackingPeer(peer)
                if (settings.effectiveRemote && relay.enabled()) withTimeoutOrNull(4_000L) {
                    try { relay.retryRouteCleanup(force = true) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { _relayNotice.value = "The device was unpaired locally. The relay did not confirm cleanup." }
                }
            }
            update(replica, null, null)
        }
        configure(settings.copy(enabled = false, paused = false))
    }

    /**
     * Turns synchronization off on this device without unpairing: trust, dataset authorization, relay registration
     * and records are kept, and turning it back on resumes the same pairing.
     */
    suspend fun disable() = configure(_options.value.copy(enabled = false, paused = false))

    suspend fun hasRelayRoute(): Boolean = passLock.withLock {
        withContext(Dispatchers.IO) { instance().activeRelationshipOrNull()?.let(relay::hasRoute) == true }
    }

    suspend fun removeDedicatedTestRelay() = passLock.withLock {
        check(BuildConfig.TRACKING_SYNC && !_options.value.enabled)
        relay.removeTestIdentity()
    }

    /** Checks the relay server alone. Works without pairing; it never reports on the paired device. */
    suspend fun testRelayServer(origin: String = _options.value.relayOrigin) {
        val settings = _options.value
        if (origin != settings.relayOrigin || relay.deletion() != RelayDeletion.NONE || !authorization.allows(origin)) {
            report(ConnectionCheck.RELAY_SERVER, "Authorize the selected relay before testing it.")
            return
        }
        if (!settings.cellular && connections.getNetworkCapabilities(connections.activeNetwork)
                ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true) {
            report(ConnectionCheck.RELAY_SERVER, "Remote sync is limited to unmetered networks. Connect to Wi‑Fi to test the server.")
            return
        }
        report(ConnectionCheck.RELAY_SERVER, "Contacting the relay server…")
        val reachable = try { passLock.withLock {
            _options.value.relayOrigin == origin && relay.deletion() == RelayDeletion.NONE && authorization.allows(origin) &&
                withTimeoutOrNull(12_000L) { relay.checkServer(origin) } == true
        } }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { false }
        if (!reachable) {
            report(ConnectionCheck.RELAY_SERVER, "The relay server did not respond. Check the address and this device's connection.")
            return
        }
        val registered = try {
            passLock.withLock {
                _options.value.relayOrigin == origin && authorization.allows(origin) && relay.deletion() == RelayDeletion.NONE &&
                    relay.configuredOrigin() == origin &&
                    withTimeoutOrNull(8_000L) { relay.confirmRelay() } == true
            }
        } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { false }
        report(ConnectionCheck.RELAY_SERVER,
            if (registered) "Relay server is reachable and accepted this device's registration. This does not test the paired device."
            else "Relay server is reachable. This does not test the paired device.")
    }

    suspend fun testConnection(remote: Boolean) {
        val settings = _options.value
        require(settings.running && (if (remote) settings.effectiveRemote else settings.ip))
        val kind = if (remote) ConnectionCheck.RELAY_PEER else ConnectionCheck.IP_PEER
        report(kind, if (remote) "Asking the paired device through the relay…" else "Looking for the paired device on this network…")
        if (!remote) {
            val confirmed = passLock.withLock {
                if (!_options.value.running || !_options.value.ip) return@withLock false
                val replica = instance()
                val peer = withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() } ?: return@withLock false
                OpaqueSocketTransport(observe = observe).use {
                    withTimeoutOrNull(5_000L) { directRoute(replica, peer, it, true) } != null
                }
            }
            report(kind, if (confirmed) "The paired device answered over IP."
                else "The paired device did not answer over IP. Both devices need sync turned on and a shared network or VPN.")
            return
        }
        val challenge = UUID.randomUUID()
        val replica = passLock.withLock {
            val carrier = prepareRelay()
            if (withTimeoutOrNull(6_000L) { carrier?.confirmRelay() } != true) {
                report(kind, "The relay could not be used. Test the relay server below, or check this device's connection.")
                return
            }
            val secure = instance()
            val peer = withContext(Dispatchers.IO) { secure.activeRelationshipOrNull() }
            if (peer == null || carrier?.sendConnectionTest(secure, peer, challenge) != true) {
                report(kind, "Relay reachable, but this pairing has no relay route yet. It is set up when both devices have remote sync on and connect once.")
                return
            }
            report(kind, "Relay reachable · waiting for the paired device to answer…")
            secure
        }
        val confirmed = withTimeoutOrNull(35_000L) {
            while (replica.relayTestResult.value != challenge && _options.value.running && _options.value.effectiveRemote) {
                passLock.withLock {
                    if (_options.value.running && networkEligible() && relay.enabled()) relay.cycle(replica, submitPending = false)
                }
                delay(1_000)
            }
            replica.relayTestResult.value == challenge
        } == true
        if (_options.value.running && _options.value.effectiveRemote) {
            if (confirmed) _relayProof.value = replica.lastRelayProofAt
            report(kind, if (confirmed) "The paired device answered through the relay."
                else "Relay reachable, but the paired device did not answer within 35 seconds. It may be offline or have sync paused.")
        }
    }

    private fun job(id: Int) = JobInfo.Builder(id, ComponentName(app, TrackingSyncJob::class.java))
        .setRequiredNetworkType(
            if (_options.value.cellular || _options.value.ip) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED,
        )

    private fun scheduleRecovery() {
        if (!_options.value.running) {
            scheduler.cancel(RECOVERY_JOB)
            scheduler.cancel(IMMEDIATE_JOB)
        } else if (scheduler.getPendingJob(RECOVERY_JOB) == null) {
            scheduler.schedule(job(RECOVERY_JOB).setPersisted(true).setPeriodic(30 * 60_000L).build())
        }
    }

    private fun scheduleImmediate() {
        if (_options.value.running && scheduler.getPendingJob(IMMEDIATE_JOB) == null) {
            scheduler.schedule(job(IMMEDIATE_JOB).setMinimumLatency(2_000L)
                .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
        }
    }

    suspend fun background(): Boolean = coroutineScope {
        passLock.withLock {
            val job = currentCoroutineContext()[Job]!!
            backgroundPass.set(job)
            try {
                runBackgroundPass()
            } finally {
                backgroundPass.compareAndSet(job, null)
            }
        }
    }

    private suspend fun runBackgroundPass(): Boolean {
        if (!_options.value.running || foreground?.isActive == true) return false
        val started = syncClock()
        // A job-started process must not leave the pairing unknown for the next app open.
        check(refreshPairing()) { "Synchronization storage is unavailable" }
        val replica = instance()
        replica.recoverInbox()
        val coordinator = PreviewCoordinator(observe)
        val carrier = prepareRelay()
        val retry = OpaqueSocketTransport(observe = observe).use { socket ->
            val direct: (suspend (RelationshipId) -> OpaqueRoute?)? =
                if (_options.value.ip) { peer -> directRoute(replica, peer, socket, false) } else null
            var result = coordinator.advance(replica, direct, carrier, pollDue = true, checkDirect = true)
            repeat(2) {
                if (result.needsDirectFollowup || result.receivedViaRelay > 0 || result.pending > result.custody) {
                    result = coordinator.advance(replica, direct, carrier, pollDue = true, checkDirect = true)
                }
            }
            val peer = withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() }
            val canRetryRelay = carrier != null && peer != null && carrier.hasRoute(peer) &&
                replica.peerAllows(peer, SyncTransport.RELAY)
            (direct != null || canRetryRelay) && (result.pending > result.custody || result.needsDirectFollowup)
        }
        observe.timing(Observation.SECURE_BACKGROUND_SYNC, started, if (retry) ResultCode.PENDING else ResultCode.SUCCESS)
        return retry
    }

    companion object {
        private const val TRACKING_PORT = 38494
        private const val RECOVERY_JOB = 14027
        internal const val IMMEDIATE_JOB = 14028
        private const val ACTIVE_INTERVAL = 1_000L
        private const val IDLE_INTERVAL = 20_000L
        private var runtime: TrackingSyncRuntime? = null
        /** Test seam replacing the durable local read (the audit's "local pairing loader"). Never set in production. */
        @androidx.annotation.VisibleForTesting
        internal var localPairingOverride: (suspend () -> LocalPairing)? = null

        fun get(context: Context): TrackingSyncRuntime {
            check(BuildConfig.TRACKING_SYNC)
            return runtime ?: TrackingSyncRuntime(context.applicationContext as PumpingApp).also { runtime = it }
        }
    }
}

class TrackingSyncLifecycle : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (BuildConfig.TRACKING_SYNC) {
            val runtime = TrackingSyncRuntime.get(context)
            val visible = intent.getBooleanExtra("visible", false)
            runtime.setForeground("tracking", visible)
            if (visible && runtime.needsRemoteUpdate()) {
                context.startActivity(Intent(context, TrackingSynchronizationActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("requiredRemoteUpdate", true))
            }
        }
    }
}

class TrackingSyncJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        if (!BuildConfig.TRACKING_SYNC || !getSystemService(UserManager::class.java).isUserUnlocked) return false
        jobs[params.jobId] = scope.launch {
            val retry = try { withTimeoutOrNull(20_000L) { TrackingSyncRuntime.get(this@TrackingSyncJob).background() } ?: true }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { true }
            jobs.remove(params.jobId)
            jobFinished(params, retry && params.jobId == TrackingSyncRuntime.IMMEDIATE_JOB)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.cancel()
        return params.jobId == TrackingSyncRuntime.IMMEDIATE_JOB
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
