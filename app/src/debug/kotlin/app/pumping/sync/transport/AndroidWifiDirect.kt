package app.pumping.sync.transport

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.os.Build
import androidx.core.content.ContextCompat
import java.io.Closeable
import java.net.InetAddress
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class WifiPeerHint(val address: String, val name: String, val status: Int, val groupOwner: Boolean) {
    val statusName: String get() = when (status) {
        WifiP2pDevice.AVAILABLE -> "available"
        WifiP2pDevice.INVITED -> "invited"
        WifiP2pDevice.CONNECTED -> "connected"
        WifiP2pDevice.FAILED -> "failed"
        WifiP2pDevice.UNAVAILABLE -> "unavailable"
        else -> "unknown"
    }
}

private fun WifiP2pDevice.hint() = WifiPeerHint(deviceAddress, deviceName, status, isGroupOwner)
internal data class DirectGroup(val ownerAddress: InetAddress, val localOwner: Boolean)

/** Foreground-scoped radio negotiation. The selected MAC and owner address are untrusted hints. */
internal class AndroidWifiDirect(context: Context, private val report: (String) -> Unit = {}) : Closeable {
    private val app = context.applicationContext
    private val manager = app.getSystemService(WifiP2pManager::class.java)
    @Volatile private var closed = false
    private var radio: WifiP2pManager.Channel? = null
    private val negotiation = Mutex()
    private var discoveryRequested = false
    @Volatile private var ownsNegotiation = false

    fun availability(): TransportFailure? = when {
        closed || manager == null || !app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT) ->
            TransportFailure.UNAVAILABLE
        ContextCompat.checkSelfPermission(app, requiredPermission()) != PackageManager.PERMISSION_GRANTED ->
            TransportFailure.PERMISSION
        app.getSystemService(WifiManager::class.java)?.isWifiEnabled != true -> TransportFailure.UNAVAILABLE
        else -> null
    }

    fun discover(): Flow<List<WifiPeerHint>> = callbackFlow {
        val (wifi, channel) = open()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == WifiP2pManager.WIFI_P2P_DISCOVERY_CHANGED_ACTION) {
                    val value = intent.getIntExtra(WifiP2pManager.EXTRA_DISCOVERY_STATE, -1)
                    report("discovery state: " + when (value) {
                        WifiP2pManager.WIFI_P2P_DISCOVERY_STARTED -> "started"
                        WifiP2pManager.WIFI_P2P_DISCOVERY_STOPPED -> "stopped"
                        else -> "unknown"
                    })
                    return
                }
                try {
                    wifi.requestPeers(channel) { peers ->
                        trySend(peers.deviceList.take(32).map { it.hint() })
                    }
                } catch (failure: SecurityException) {
                    close(TransportException(TransportFailure.PERMISSION, failure))
                }
            }
        }
        ContextCompat.registerReceiver(app, receiver,
            IntentFilter(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION).apply {
                addAction(WifiP2pManager.WIFI_P2P_DISCOVERY_CHANGED_ACTION)
            }, ContextCompat.RECEIVER_EXPORTED)
        try {
            discoveryRequested = true
            retryAfterOnDemandEnable("discoverPeers") {
                awaitAction("discoverPeers") {
                    try {
                        wifi.discoverPeers(channel, it)
                    } catch (failure: SecurityException) {
                        throw TransportException(TransportFailure.PERMISSION, failure)
                    }
                }
            }
            awaitClose()
        } finally {
            app.unregisterReceiver(receiver)
            withContext(NonCancellable) {
                runCatching { stopDiscovery(wifi, channel) }
            }
        }
    }

    suspend fun host(): DirectGroup {
        val group = groupAfter(requireLocalOwner = true) { wifi, channel ->
            awaitAction("createGroup") {
                try {
                    wifi.createGroup(channel, it)
                } catch (failure: SecurityException) {
                    throw TransportException(TransportFailure.PERMISSION, failure)
                }
            }
        }
        val (wifi, channel) = open()
        val interfaceName = withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine<String?> { result ->
                try {
                    wifi.requestGroupInfo(channel) { info ->
                        report("group info: owner=${info?.isGroupOwner}, clients=${info?.clientList?.size ?: 0}")
                        if (result.isActive) result.resume(info?.`interface`)
                    }
                } catch (failure: SecurityException) {
                    result.resumeWithException(TransportException(TransportFailure.PERMISSION, failure))
                }
            }
        }
        val listenerAddress = withContext(Dispatchers.IO) {
            val addresses = interfaceName?.let { NetworkInterface.getByName(it) }?.inetAddresses
                ?.toList().orEmpty().filterNot { it.isLoopbackAddress }
            when {
                group.ownerAddress in addresses -> group.ownerAddress
                else -> addresses.firstOrNull { it is Inet4Address }
                    ?: addresses.firstOrNull()
                    ?: group.ownerAddress.takeIf {
                        !it.isLoopbackAddress && NetworkInterface.getByInetAddress(it) != null
                    }
            }
        }
        if (listenerAddress == null) {
            report("group formed, but no local P2P bind address is visible")
            throw TransportException(TransportFailure.UNAVAILABLE)
        }
        report("local P2P bind address selected: " + if (listenerAddress is Inet4Address) "IPv4" else "IPv6")
        return group.copy(ownerAddress = listenerAddress)
    }

    suspend fun connect(peer: WifiPeerHint): DirectGroup {
        require(peer.address.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")))
        return groupAfter(requireLocalOwner = false) { wifi, channel ->
            val current = withTimeoutOrNull(3_000) {
                suspendCancellableCoroutine<List<WifiPeerHint>> { result ->
                    try {
                        wifi.requestPeers(channel) { peers ->
                            if (result.isActive) result.resume(peers.deviceList.map { it.hint() })
                        }
                    } catch (failure: SecurityException) {
                        result.resumeWithException(TransportException(TransportFailure.PERMISSION, failure))
                    }
                }
            } ?: throw TransportException(TransportFailure.TIMEOUT)
            val selected = current.singleOrNull { it.address.equals(peer.address, ignoreCase = true) }
            report("selected peer in framework cache: ${selected != null}; peers=${current.size}; " +
                "status=${selected?.statusName ?: "missing"}; advertised owner=${selected?.groupOwner ?: false}")
            if (selected == null) throw TransportException(TransportFailure.UNAVAILABLE)
            @Suppress("DEPRECATION")
            val config = WifiP2pConfig().apply {
                deviceAddress = peer.address
                groupOwnerIntent = 0
            }
            awaitAction("connect") {
                try {
                    wifi.connect(channel, config, it)
                } catch (failure: SecurityException) {
                    throw TransportException(TransportFailure.PERMISSION, failure)
                }
            }
        }
    }

    private suspend fun groupAfter(
        requireLocalOwner: Boolean,
        initiate: suspend (WifiP2pManager, WifiP2pManager.Channel) -> Unit,
    ): DirectGroup = negotiation.withLock {
        val (wifi, channel) = open()
        val initial = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine<WifiP2pInfo> { result ->
                try {
                    wifi.requestConnectionInfo(channel) { if (result.isActive) result.resume(it) }
                } catch (failure: SecurityException) {
                    result.resumeWithException(TransportException(TransportFailure.PERMISSION, failure))
                }
            }
        } ?: throw TransportException(TransportFailure.TIMEOUT)
        report("preflight: formed=${initial.groupFormed}, owner=${initial.isGroupOwner}")
        if (initial.groupFormed) {
            report("existing group retained; stop the current host or disconnect it in Android")
            throw TransportException(TransportFailure.BUSY)
        }
        if (discoveryRequested) stopDiscovery(wifi, channel)
        var success = false
        try {
            val result = withTimeoutOrNull(25_000) {
                callbackFlow {
                    fun request() {
                        try {
                            wifi.requestConnectionInfo(channel) { info ->
                                report("connection info: formed=${info.groupFormed}, owner=${info.isGroupOwner}")
                                if (info.groupFormed && info.isGroupOwner == requireLocalOwner) {
                                    info.groupOwnerAddress?.let { trySend(DirectGroup(it, info.isGroupOwner)) }
                                }
                            }
                        } catch (failure: SecurityException) {
                            close(TransportException(TransportFailure.PERMISSION, failure))
                        }
                    }
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            report("connection changed callback")
                            request()
                        }
                    }
                    ContextCompat.registerReceiver(app, receiver,
                        IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION), ContextCompat.RECEIVER_EXPORTED)
                    try {
                        try {
                            initiate(wifi, channel)
                        } catch (failure: TransportException) {
                            when {
                                failure.reason == TransportFailure.BUSY -> {
                                    report("framework BUSY; retrying once after stopping discovery")
                                    stopDiscovery(wifi, channel)
                                    delay(400)
                                }
                                failure.isUnspecifiedP2pError() -> {
                                    // Preflight found no group, so a group that forms late from the first
                                    // request is ours to remove if the retry fails.
                                    ownsNegotiation = true
                                    awaitOnDemandEnable("group request")
                                }
                                else -> throw failure
                            }
                            initiate(wifi, channel)
                        }
                        ownsNegotiation = true
                        request()
                        awaitClose()
                    } finally {
                        app.unregisterReceiver(receiver)
                    }
                }.first()
            } ?: throw TransportException(TransportFailure.TIMEOUT)
            success = true
            result
        } finally {
            if (!success && ownsNegotiation) {
                withContext(NonCancellable) {
                    runCatching { awaitAction("cancelConnect") { wifi.cancelConnect(channel, it) } }
                    runCatching { awaitAction("removeGroup") { wifi.removeGroup(channel, it) } }
                    ownsNegotiation = false
                }
            }
        }
    }

    @Synchronized
    private fun open(): Pair<WifiP2pManager, WifiP2pManager.Channel> {
        availability()?.let { throw TransportException(it) }
        val wifi = requireNotNull(manager)
        val channel = radio ?: wifi.initialize(app, app.mainLooper) {
            synchronized(this) { radio = null }
        }?.also { radio = it } ?: throw TransportException(TransportFailure.UNAVAILABLE)
        return wifi to channel
    }

    suspend fun disconnect() = negotiation.withLock {
        val wifi = manager ?: return@withLock
        val channel = synchronized(this) { radio } ?: return@withLock
        if (discoveryRequested) runCatching { stopDiscovery(wifi, channel) }
        if (ownsNegotiation) {
            runCatching { awaitAction("cancelConnect") { wifi.cancelConnect(channel, it) } }
            runCatching { awaitAction("removeGroup") { wifi.removeGroup(channel, it) } }
            ownsNegotiation = false
        }
        close()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        radio?.let { channel ->
            if (discoveryRequested) runCatching {
                report("stopPeerDiscovery: requested during close")
                manager?.stopPeerDiscovery(channel, cleanupCallback("stopPeerDiscovery"))
            }
            if (ownsNegotiation) {
                runCatching { manager?.cancelConnect(channel, cleanupCallback("cancelConnect")) }
                runCatching { manager?.removeGroup(channel, cleanupCallback("removeGroup")) }
                report("group cleanup queued during close")
            }
            if (Build.VERSION.SDK_INT >= 27) runCatching { channel.close() }
                .onFailure { report("channel close failed: ${it.javaClass.simpleName}") }
        }
        radio = null
    }

    private fun cleanupCallback(action: String) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() { report("$action: success") }
        override fun onFailure(reason: Int) { report("$action: failed ($reason)") }
    }

    private suspend fun stopDiscovery(wifi: WifiP2pManager, channel: WifiP2pManager.Channel) {
        awaitAction("stopPeerDiscovery") { wifi.stopPeerDiscovery(channel, it) }
        discoveryRequested = false
    }

    private suspend fun awaitAction(action: String, start: (WifiP2pManager.ActionListener) -> Unit) {
        report("$action: requested")
        val completed = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine { result ->
                try {
                    start(object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            report("$action: success")
                            if (result.isActive) result.resume(true)
                        }
                        override fun onFailure(reason: Int) {
                            val explanation = when (reason) {
                                WifiP2pManager.ERROR -> "platform reported an unspecified failure"
                                WifiP2pManager.P2P_UNSUPPORTED -> "P2P unsupported"
                                WifiP2pManager.BUSY -> "platform busy"
                                else -> "unclassified platform failure"
                            }
                            report("$action: failed ($reason; $explanation)")
                            val failure = if (reason == WifiP2pManager.BUSY) TransportFailure.BUSY
                                else TransportFailure.UNAVAILABLE
                            if (result.isActive) result.resumeWithException(TransportException(failure, P2pActionFailure(reason)))
                        }
                    })
                } catch (failure: SecurityException) {
                    result.resumeWithException(TransportException(TransportFailure.PERMISSION, failure))
                } catch (failure: TransportException) {
                    result.resumeWithException(failure)
                }
            }
        }
        if (completed == null) {
            report("$action: callback timed out")
            throw TransportException(TransportFailure.TIMEOUT)
        }
    }

    /**
     * Samsung (observed on API 32 and 34) keeps P2P disabled until an app request arrives, enables it on
     * demand and idle-shuts it down later. The first request can then fail with the unspecified ERROR (0)
     * while the framework is still enabling. Wait for the enabled state and retry exactly once.
     */
    private suspend fun retryAfterOnDemandEnable(action: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (failure: TransportException) {
            if (!failure.isUnspecifiedP2pError()) throw failure
            awaitOnDemandEnable(action)
            block()
        }
    }

    private suspend fun awaitOnDemandEnable(action: String) {
        report("$action: unspecified ERROR; waiting for P2P enabled before one retry")
        val start = System.nanoTime()
        val enabled = withTimeoutOrNull(5_000) {
            callbackFlow {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        trySend(intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1))
                    }
                }
                ContextCompat.registerReceiver(app, receiver,
                    IntentFilter(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION), ContextCompat.RECEIVER_EXPORTED)
                awaitClose { app.unregisterReceiver(receiver) }
            }.first { state ->
                report("p2p state: " + when (state) {
                    WifiP2pManager.WIFI_P2P_STATE_ENABLED -> "enabled"
                    WifiP2pManager.WIFI_P2P_STATE_DISABLED -> "disabled"
                    else -> "unknown"
                })
                state == WifiP2pManager.WIFI_P2P_STATE_ENABLED
            }
        } != null
        // The sticky state can already read enabled while the supplicant interface is still settling.
        delay(750)
        report("$action: retrying after ${(System.nanoTime() - start) / 1_000_000} ms; enabled=$enabled")
    }

    companion object {
        fun requiredPermission(): String = if (Build.VERSION.SDK_INT >= 33)
            Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
    }
}

/** Platform ActionListener failure code, kept as a cause for classification. Not shown to users. */
internal class P2pActionFailure(val code: Int) : Exception("p2p action failed: $code")

internal fun TransportException.isUnspecifiedP2pError(): Boolean =
    (cause as? P2pActionFailure)?.code == WifiP2pManager.ERROR
