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
import android.os.Build
import androidx.core.content.ContextCompat
import java.io.Closeable
import java.net.InetAddress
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

internal data class WifiPeerHint(val address: String, val name: String)
internal data class DirectGroup(val ownerAddress: InetAddress, val localOwner: Boolean)

/** Foreground-scoped radio negotiation. The selected MAC and owner address are untrusted hints. */
internal class AndroidWifiDirect(context: Context) : Closeable {
    private val app = context.applicationContext
    private val manager = app.getSystemService(WifiP2pManager::class.java)
    @Volatile private var closed = false
    private var radio: WifiP2pManager.Channel? = null
    private val negotiation = Mutex()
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
                try {
                    wifi.requestPeers(channel) { peers ->
                        trySend(peers.deviceList.take(32).map { WifiPeerHint(it.deviceAddress, it.deviceName) })
                    }
                } catch (failure: SecurityException) {
                    close(TransportException(TransportFailure.PERMISSION, failure))
                }
            }
        }
        ContextCompat.registerReceiver(app, receiver,
            IntentFilter(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION), ContextCompat.RECEIVER_EXPORTED)
        try {
            awaitAction {
                try {
                    wifi.discoverPeers(channel, it)
                } catch (failure: SecurityException) {
                    throw TransportException(TransportFailure.PERMISSION, failure)
                }
            }
            awaitClose()
        } finally {
            app.unregisterReceiver(receiver)
            runCatching { wifi.stopPeerDiscovery(channel, null) }
        }
    }

    suspend fun host(): DirectGroup = groupAfter(requireLocalOwner = true) { wifi, channel ->
        awaitAction {
            try {
                wifi.createGroup(channel, it)
            } catch (failure: SecurityException) {
                throw TransportException(TransportFailure.PERMISSION, failure)
            }
        }
    }

    suspend fun connect(peer: WifiPeerHint): DirectGroup {
        require(peer.address.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")))
        return groupAfter(requireLocalOwner = false) { wifi, channel ->
            @Suppress("DEPRECATION")
            val config = WifiP2pConfig().apply {
                deviceAddress = peer.address
                groupOwnerIntent = 0
            }
            awaitAction {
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
        val groupAlreadyExists = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine<Boolean> { result ->
                try {
                    wifi.requestConnectionInfo(channel) { if (result.isActive) result.resume(it.groupFormed) }
                } catch (failure: SecurityException) {
                    result.resumeWithException(TransportException(TransportFailure.PERMISSION, failure))
                }
            }
        } ?: throw TransportException(TransportFailure.TIMEOUT)
        if (groupAlreadyExists) throw TransportException(TransportFailure.BUSY)
        ownsNegotiation = true
        var success = false
        try {
            val result = withTimeoutOrNull(25_000) {
                callbackFlow {
                    fun request() {
                        try {
                            wifi.requestConnectionInfo(channel) { info ->
                                if (info.groupFormed && info.isGroupOwner == requireLocalOwner) {
                                    info.groupOwnerAddress?.let { trySend(DirectGroup(it, info.isGroupOwner)) }
                                }
                            }
                        } catch (failure: SecurityException) {
                            close(TransportException(TransportFailure.PERMISSION, failure))
                        }
                    }
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) = request()
                    }
                    ContextCompat.registerReceiver(app, receiver,
                        IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION), ContextCompat.RECEIVER_EXPORTED)
                    try {
                        initiate(wifi, channel)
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
            if (!success) {
                runCatching { wifi.cancelConnect(channel, null) }
                runCatching { wifi.removeGroup(channel, null) }
                ownsNegotiation = false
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

    @Synchronized
    override fun close() {
        closed = true
        radio?.let { channel ->
            runCatching { manager?.stopPeerDiscovery(channel, null) }
            if (ownsNegotiation) {
                runCatching { manager?.cancelConnect(channel, null) }
                runCatching { manager?.removeGroup(channel, null) }
            }
            if (Build.VERSION.SDK_INT >= 27) channel.close()
        }
        radio = null
    }

    private suspend fun awaitAction(start: (WifiP2pManager.ActionListener) -> Unit) {
        val completed = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine { result ->
                try {
                    start(object : WifiP2pManager.ActionListener {
                        override fun onSuccess() { if (result.isActive) result.resume(true) }
                        override fun onFailure(reason: Int) {
                            val failure = if (reason == WifiP2pManager.BUSY) TransportFailure.BUSY
                                else TransportFailure.UNAVAILABLE
                            if (result.isActive) result.resumeWithException(TransportException(failure))
                        }
                    })
                } catch (failure: TransportException) {
                    result.resumeWithException(failure)
                }
            }
        }
        if (completed == null) throw TransportException(TransportFailure.TIMEOUT)
    }

    companion object {
        fun requiredPermission(): String = if (Build.VERSION.SDK_INT >= 33)
            Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
    }
}
