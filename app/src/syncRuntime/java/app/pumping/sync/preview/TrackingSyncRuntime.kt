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
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.TrackingSyncStatus
import app.pumping.sync.TrackingSyncStatusStore
import app.pumping.sync.syncHash
import app.pumping.sync.transport.AndroidIpDiscovery
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.OpaqueSocketTransport
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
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
) {
    val running get() = enabled && !paused && (ip || remote)
}

/** Android scheduling and UI ownership for the existing secure coordinator. */
internal class TrackingSyncRuntime private constructor(private val app: PumpingApp) {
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
    private val _connectionTest = MutableStateFlow<String?>(null)
    val connectionTest = _connectionTest.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val observe = app.observability::connection
    private fun relayFor(origin: String) =
        requireNotNull(previewRelay(app, observe, "track" + syncHash(origin).take(11)))
    private var relay = relayFor(_options.value.relayOrigin)
    private val passLock = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val retryIp = java.util.concurrent.atomic.AtomicBoolean()
    private val discovery = AndroidIpDiscovery(app)
    private val lan = PreviewLan(discovery, app, observe)
    private val connections = app.getSystemService(ConnectivityManager::class.java)
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    private val foregroundOwners = mutableSetOf<String>()
    private var foreground: Job? = null
    private var stop: Job? = null
    private var secure: SecurePreview? = null
    private val socketService = optionsFile.getString("discovery", null)
        ?: ("pumping-preview-" + UUID.randomUUID().toString().replace("-", "").take(16)).also {
            check(optionsFile.edit().putString("discovery", it).commit())
        }

    init { publishOptions(_options.value) }

    private fun readOptions() = TrackingSyncOptions(
        optionsFile.getBoolean("enabled", false), optionsFile.getBoolean("paused", false),
        optionsFile.getBoolean("ip", true), optionsFile.getBoolean("remote", true),
        optionsFile.getBoolean("cellular", true), optionsFile.getString("relay", null) ?: DEFAULT_ARQS_RELAY,
        optionsFile.getString("deviceName", "").orEmpty(),
    )

    private fun publishOptions(value: TrackingSyncOptions) {
        val current = TrackingSyncStatusStore.status.value
        TrackingSyncStatusStore.publish(current.copy(enabled = value.enabled, paused = value.paused))
    }

    private suspend fun instance(): SecurePreview {
        return secure ?: SecurePreview.openTracking(app, observe).also {
            it.setLocalDeviceName(_options.value.deviceName)
            secure = it
            _fingerprint.value = withContext(Dispatchers.IO) { it.fingerprint() }
        }
    }

    suspend fun configure(value: TrackingSyncOptions) {
        withContext(Dispatchers.IO) {
            check(optionsFile.edit().putBoolean("enabled", value.enabled).putBoolean("paused", value.paused)
                .putBoolean("ip", value.ip).putBoolean("remote", value.remote)
                .putBoolean("cellular", value.cellular).putString("relay", value.relayOrigin)
                .putString("deviceName", value.deviceName).commit())
        }
        _options.value = value
        _connectionTest.value = null
        publishOptions(value)
        scheduler.cancel(RECOVERY_JOB)
        scheduler.cancel(IMMEDIATE_JOB)
        foreground?.cancelAndJoin()
        foreground = null
        passLock.withLock {
            if (!value.remote || !value.enabled || relay.configuredOrigin()?.let { it != value.relayOrigin } == true)
                relay.disable()
            relay = relayFor(value.relayOrigin)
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

    fun setForeground(owner: String, value: Boolean) {
        if (value) {
            foregroundOwners += owner
            stop?.cancel()
            start()
        } else {
            foregroundOwners -= owner
            stop?.cancel()
            stop = scope.launch {
                delay(300)
                if (foregroundOwners.isEmpty()) {
                    foreground?.cancelAndJoin()
                    foreground = null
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

    private fun start() {
        if (!_options.value.running) return
        scheduleRecovery()
        request()
        if (foreground?.isActive == true) return
        foreground = scope.launch {
            try {
                observe(ObservationEvent(Observation.PREVIEW_LIFECYCLE, ResultCode.STARTED))
                val replica = passLock.withLock { instance() }
                foregroundPasses(replica)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                val current = TrackingSyncStatusStore.status.value
                TrackingSyncStatusStore.publish(current.copy(actionable = "Synchronization could not start. Open settings and retry."))
            }
        }
    }

    private fun networkEligible(): Boolean {
        val settings = _options.value
        if (!settings.remote) return false
        if (settings.cellular) return true
        val network = connections.activeNetwork ?: return false
        return connections.getNetworkCapabilities(network)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    private suspend fun prepareRelay(): PreviewRelayPort? {
        if (!_options.value.running || !networkEligible()) return null
        if (relay.enabled() && relay.configuredOrigin() == _options.value.relayOrigin) {
            try { withTimeoutOrNull(2_000L) { relay.retryRouteCleanup() } }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { observe(ObservationEvent(Observation.RELAY_PEER_ROUTE, ResultCode.PENDING, PathKind.ARQS)) }
            return relay
        }
        return try {
            relay.enable(_options.value.relayOrigin)
            _relayNotice.value = null
            relay
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: UnconfirmedRelayRegistration) {
            _relayNotice.value = "The relay did not confirm setup. Check the connection before retrying registration."
            null
        } catch (_: Exception) {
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
        passLock.withLock { relay.enable(_options.value.relayOrigin, retryUnconfirmed = true) }
        _relayNotice.value = null
        request()
    }

    private suspend fun directRoute(replica: SecurePreview, peer: RelationshipId, socket: OpaqueSocketTransport, discover: Boolean): OpaqueRoute? =
        if (_options.value.ip) lan.connect(replica, peer, replica.peerRoute(peer), null, socket, allowDiscovery = discover) {}
        else null

    private suspend fun foregroundPasses(replica: SecurePreview) = coroutineScope {
        val socket = OpaqueSocketTransport(observe = observe)
        val coordinator = PreviewCoordinator(observe)
        val connectionCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = requestNow()
            override fun onLost(network: Network) = requestNow()
        }
        connections.registerDefaultNetworkCallback(connectionCallback)
        if (_options.value.ip) launch {
            val listener = withContext(Dispatchers.IO) {
                socket.listen(null, TRACKING_PORT) { packet ->
                    runBlocking {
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
        launch { replica.committedChanges.collect { request(); scheduleImmediate() } }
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
            combine(replica.activeTransfers, replica.transferAt) { active, at -> active to at }
                .collectLatest { (active, at) ->
                    val remaining = (1_400L - (syncClock() - at)).coerceIn(0L, 1_400L)
                    val current = TrackingSyncStatusStore.status.value
                    TrackingSyncStatusStore.publish(current.copy(transferring = active > 0 || at > 0L && remaining > 0L))
                    if (active == 0 && remaining > 0L) {
                        delay(remaining)
                        TrackingSyncStatusStore.publish(TrackingSyncStatusStore.status.value.copy(transferring = false))
                    }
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
                    outcome.directProgress || outcome.receivedViaRelay > 0 || outcome.relayReceipts > 0 ||
                        outcome.custody > previousCustody && outcome.pending > outcome.custody
                }
                val wait = if (productive) ACTIVE_INTERVAL else cooldown
                cooldown = if (productive) ACTIVE_INTERVAL else (cooldown * 2).coerceAtMost(IDLE_INTERVAL)
                if (withTimeoutOrNull(wait) { wake.receive() } != null) cooldown = ACTIVE_INTERVAL
            }
        } finally {
            socket.close()
            connections.unregisterNetworkCallback(connectionCallback)
        }
    }

    private suspend fun update(replica: SecurePreview, peer: RelationshipId?, result: PreviewCoordinator.Outcome?) {
        val current = _options.value
        val approved = peer?.let { replica.isAuthorized(it) } == true
        if (peer != null && approved) replica.loadTrackingStatus(peer)
        _pairedName.value = peer?.let { replica.peerDeviceName(it) }
        _preview.value = peer?.takeUnless { approved }?.let { replica.mergePreview(it) }
        TrackingSyncStatusStore.publish(TrackingSyncStatus(
            enabled = current.enabled, paused = current.paused, paired = peer != null, awaitingApproval = peer != null && !approved,
            transferring = replica.activeTransfers.value > 0 || replica.transferAt.value > 0L && syncClock() - replica.transferAt.value < 1_400L,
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
                secure = null
                _fingerprint.value = null
                val replica = SecurePreview.resetTrackingIdentity(app, observe)
                secure = replica
                _fingerprint.value = withContext(Dispatchers.IO) { replica.fingerprint() }
                _preview.value = null
                _pairedName.value = null
                TrackingSyncStatusStore.publish(TrackingSyncStatus())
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
                secure = null
                _fingerprint.value = null
                _preview.value = null
                _pairedName.value = null
                TrackingSyncStatusStore.publish(TrackingSyncStatus())
                return@withLock
            }
            val peer = withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() }
            if (peer != null) {
                relay.queueRouteRevocation(peer)
                replica.revokeTrackingPeer(peer)
                if (settings.remote && relay.enabled()) withTimeoutOrNull(4_000L) {
                    try { relay.retryRouteCleanup(force = true) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { _relayNotice.value = "The device was unpaired locally. The relay did not confirm cleanup." }
                }
            }
            update(replica, null, null)
        }
        configure(settings.copy(enabled = false, paused = false))
    }

    suspend fun hasRelayRoute(): Boolean = passLock.withLock {
        withContext(Dispatchers.IO) { instance().activeRelationshipOrNull()?.let(relay::hasRoute) == true }
    }

    suspend fun removeDedicatedTestRelay() = passLock.withLock {
        check(BuildConfig.TRACKING_SYNC && !_options.value.enabled)
        relay.removeTestIdentity()
    }

    suspend fun testConnection(remote: Boolean) {
        val settings = _options.value
        require(settings.running && (if (remote) settings.remote else settings.ip))
        _connectionTest.value = if (remote) "Checking remote sync…" else "Checking local connection…"
        if (!remote) {
            val confirmed = passLock.withLock {
                val replica = instance()
                val peer = withContext(Dispatchers.IO) { replica.activeRelationshipOrNull() } ?: return@withLock false
                OpaqueSocketTransport(observe = observe).use {
                    withTimeoutOrNull(5_000L) { directRoute(replica, peer, it, true) } != null
                }
            }
            _connectionTest.value = if (confirmed) "Device confirmed over IP" else "No authenticated IP response from the paired device"
            return
        }
        val challenge = UUID.randomUUID()
        val replica = passLock.withLock {
            val carrier = prepareRelay()
            if (withTimeoutOrNull(6_000L) { carrier?.confirmRelay() } != true) {
                _connectionTest.value = "Relay unavailable"
                return
            }
            _connectionTest.value = "Relay confirmed · waiting for the paired device"
            val secure = instance()
            val peer = withContext(Dispatchers.IO) { secure.activeRelationshipOrNull() }
            if (peer == null || carrier?.sendConnectionTest(secure, peer, challenge) != true) {
                _connectionTest.value = "Relay confirmed · device route unavailable"
                return
            }
            secure
        }
        val confirmed = withTimeoutOrNull(35_000L) {
            while (replica.relayTestResult.value != challenge && _options.value.running && _options.value.remote) {
                passLock.withLock { if (networkEligible() && relay.enabled()) relay.cycle(replica, submitPending = false) }
                delay(1_000)
            }
            replica.relayTestResult.value == challenge
        } == true
        if (_options.value.running && _options.value.remote) {
            _connectionTest.value = if (confirmed) "Relay confirmed · Device confirmed over ARQS"
                else "Relay confirmed · no response from the paired device"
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

    suspend fun background(): Boolean = passLock.withLock {
        if (!_options.value.running || foreground?.isActive == true) return@withLock false
        val started = syncClock()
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
            result.pending > result.custody || result.needsDirectFollowup
        }
        observe.timing(Observation.SECURE_BACKGROUND_SYNC, started, if (retry) ResultCode.PENDING else ResultCode.SUCCESS)
        retry
    }

    companion object {
        private const val TRACKING_PORT = 38494
        private const val RECOVERY_JOB = 14027
        internal const val IMMEDIATE_JOB = 14028
        private const val ACTIVE_INTERVAL = 1_000L
        private const val IDLE_INTERVAL = 20_000L
        private var runtime: TrackingSyncRuntime? = null

        fun get(context: Context): TrackingSyncRuntime {
            check(BuildConfig.TRACKING_SYNC)
            return runtime ?: TrackingSyncRuntime(context.applicationContext as PumpingApp).also { runtime = it }
        }
    }
}

class TrackingSyncLifecycle : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (BuildConfig.TRACKING_SYNC) {
            TrackingSyncRuntime.get(context).setForeground("tracking", intent.getBooleanExtra("visible", false))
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
