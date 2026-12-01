package app.pumping.sync.transport.aware

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareNetworkInfo
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import app.pumping.sync.transport.TransportException
import app.pumping.sync.transport.TransportFailure
import java.io.Closeable
import java.net.Inet6Address
import java.net.NetworkInterface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout

/** A formed Aware data path. The peer address is a link-local locator hint, never an identity. */
internal data class AwareLink(val network: Network, val peerHost: String?, val peerPort: Int, val iface: String?)

/**
 * Experimental native Wi-Fi Aware (NAN) discovery and data path (API 29+). Foreground-scoped, and one
 * peer per object. The PSK is a fixed protocol constant required for port signalling; it is not
 * a secret, and E2EE remains the only authentication.
 */
@RequiresApi(29)
internal class AndroidWifiAware(context: Context, private val report: (String) -> Unit = {}) : Closeable {
    private val app = context.applicationContext
    private val aware = app.getSystemService(WifiAwareManager::class.java)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val thread = HandlerThread("pumping-aware").apply { start() }
    private val handler = Handler(thread.looper)
    private var session: WifiAwareSession? = null
    private var discovery: android.net.wifi.aware.DiscoverySession? = null
    private var network: ConnectivityManager.NetworkCallback? = null

    fun availability(): TransportFailure? = when {
        aware == null || !app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE) -> TransportFailure.UNAVAILABLE
        ContextCompat.checkSelfPermission(app, permission()) != PackageManager.PERMISSION_GRANTED -> TransportFailure.PERMISSION
        !aware.isAvailable -> TransportFailure.UNAVAILABLE
        else -> null
    }

    fun characteristics(): String {
        val c = aware?.characteristics ?: return "none"
        return "maxServiceName=${c.maxServiceNameLength} maxSpecificInfo=${c.maxServiceSpecificInfoLength} " +
            "maxMatchFilter=${c.maxMatchFilterLength}" +
            (if (Build.VERSION.SDK_INT >= 31) " cipherSuites=${c.supportedCipherSuites}" else "")
    }

    private suspend fun attach(): WifiAwareSession {
        availability()?.let { throw TransportException(it) }
        val attached = CompletableDeferred<WifiAwareSession>()
        try {
            aware!!.attach(object : AttachCallback() {
                override fun onAttached(s: WifiAwareSession) { attached.complete(s) }
                override fun onAttachFailed() { attached.completeExceptionally(TransportException(TransportFailure.UNAVAILABLE)) }
            }, handler)
        } catch (failure: SecurityException) {
            throw TransportException(TransportFailure.PERMISSION, failure)
        }
        return withTimeout(5_000) { attached.await() }.also { session = it; report("attached") }
    }

    /** Publisher: wait for a subscriber hello, then offer a responder data path carrying [port]. */
    suspend fun publishAndAccept(port: Int, timeoutMillis: Long = 60_000): AwareLink {
        val s = attach()
        val hello = CompletableDeferred<Pair<PublishDiscoverySession, PeerHandle>>()
        val started = CompletableDeferred<PublishDiscoverySession>()
        s.publish(PublishConfig.Builder().setServiceName(SERVICE).build(), object : DiscoverySessionCallback() {
            override fun onPublishStarted(p: PublishDiscoverySession) { discovery = p; started.complete(p) }
            override fun onSessionConfigFailed() { started.completeExceptionally(TransportException(TransportFailure.UNAVAILABLE)) }
            override fun onMessageReceived(peer: PeerHandle, message: ByteArray) {
                if (message.contentEquals(HELLO)) started.getCompleted().let { hello.complete(it to peer) }
            }
        }, handler)
        withTimeout(5_000) { started.await() }
        report("publish started")
        return withTimeout(timeoutMillis) {
            val (publish, peer) = hello.await()
            report("subscriber hello received")
            val specifier = WifiAwareNetworkSpecifier.Builder(publish, peer)
                .setPskPassphrase(PSK).setPort(port).setTransportProtocol(6).build()
            val link = requestNetwork(specifier)
            publish.sendMessage(peer, 2, READY)
            link.await()
        }
    }

    /** Subscriber: discover the publisher, say hello, then request the initiator data path. */
    suspend fun subscribeAndConnect(timeoutMillis: Long = 60_000): AwareLink {
        val s = attach()
        val found = CompletableDeferred<Pair<SubscribeDiscoverySession, PeerHandle>>()
        val ready = CompletableDeferred<Unit>()
        val started = CompletableDeferred<SubscribeDiscoverySession>()
        s.subscribe(SubscribeConfig.Builder().setServiceName(SERVICE).build(), object : DiscoverySessionCallback() {
            override fun onSubscribeStarted(sub: SubscribeDiscoverySession) { discovery = sub; started.complete(sub) }
            override fun onSessionConfigFailed() { started.completeExceptionally(TransportException(TransportFailure.UNAVAILABLE)) }
            override fun onServiceDiscovered(peer: PeerHandle, info: ByteArray?, filter: MutableList<ByteArray>?) {
                if (!found.isCompleted) found.complete(started.getCompleted() to peer)
            }
            override fun onMessageReceived(peer: PeerHandle, message: ByteArray) {
                if (message.contentEquals(READY)) ready.complete(Unit)
            }
        }, handler)
        withTimeout(5_000) { started.await() }
        report("subscribe started")
        return withTimeout(timeoutMillis) {
            val (subscribe, peer) = found.await()
            report("publisher discovered")
            subscribe.sendMessage(peer, 1, HELLO)
            ready.await()
            report("publisher ready")
            requestNetwork(WifiAwareNetworkSpecifier.Builder(subscribe, peer).setPskPassphrase(PSK).build()).await()
        }
    }

    private fun requestNetwork(specifier: WifiAwareNetworkSpecifier): CompletableDeferred<AwareLink> {
        val result = CompletableDeferred<AwareLink>()
        var info: WifiAwareNetworkInfo? = null
        var iface: String? = null
        fun complete(net: Network) {
            val peer = info ?: return
            val name = iface ?: return
            val host = peer.peerIpv6Addr?.let { addr ->
                runCatching { Inet6Address.getByAddress(null, addr.address, NetworkInterface.getByName(name)) }
                    .getOrNull()?.hostAddress
            }
            result.complete(AwareLink(net, host, peer.port, name))
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(net: Network) { report("data path available") }
            override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) {
                (caps.transportInfo as? WifiAwareNetworkInfo)?.let { info = it; complete(net) }
            }
            override fun onLinkPropertiesChanged(net: Network, lp: LinkProperties) { iface = lp.interfaceName; complete(net) }
            override fun onUnavailable() { result.completeExceptionally(TransportException(TransportFailure.UNAVAILABLE)) }
            override fun onLost(net: Network) { report("data path lost") }
        }
        network = callback
        connectivity.requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
            .setNetworkSpecifier(specifier).build(), callback, handler)
        return result
    }

    override fun close() {
        network?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        network = null
        runCatching { discovery?.close() }
        discovery = null
        runCatching { session?.close() }
        session = null
        thread.quitSafely()
    }

    companion object {
        const val SERVICE = "pumping-sync-x1"
        private const val PSK = "pumping-aware-experiment-v1"
        private val HELLO = "PTA1?".encodeToByteArray()
        private val READY = "PTA1!".encodeToByteArray()

        fun permission(): String = if (Build.VERSION.SDK_INT >= 33)
            Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
    }
}
