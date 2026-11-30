package app.pumping.sync.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.InetAddress
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Discovery hints are ephemeral and must never be used as application identities. */
internal data class IpHint(val addresses: List<InetAddress>, val port: Int)

internal class AndroidIpDiscovery(context: Context) {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(NsdManager::class.java)
    private val resolver = Mutex()

    // An active network is a useful hint. Manual routes may still work over a secondary interface.
    fun hasActiveNetwork(): Boolean =
        app.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    fun discover(): Flow<List<NsdServiceInfo>> = callbackFlow {
        val manager = nsd ?: throw TransportException(TransportFailure.UNAVAILABLE)
        val lock = multicastLock()
        val services = linkedMapOf<String, NsdServiceInfo>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) {
                close(nsdFailure(code))
            }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
            override fun onServiceFound(service: NsdServiceInfo) = synchronized(services) {
                if (services.size < 32 || service.serviceName in services) {
                    services[service.serviceName] = service
                    trySend(services.values.toList())
                }
                Unit
            }
            override fun onServiceLost(service: NsdServiceInfo) = synchronized(services) {
                services.remove(service.serviceName)
                trySend(services.values.toList())
                Unit
            }
        }
        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            awaitClose { runCatching { manager.stopServiceDiscovery(listener) } }
        } catch (failure: SecurityException) {
            throw TransportException(TransportFailure.PERMISSION, failure)
        } finally {
            if (lock?.isHeld == true) lock.release()
        }
    }

    /** Collect while the caller owns its listening socket. Use a non-identifying instance label. */
    fun advertise(port: Int, name: String = "Pumping sync"): Flow<Unit> = callbackFlow {
        require(port in 1..65535)
        val manager = nsd ?: throw TransportException(TransportFailure.UNAVAILABLE)
        val listener = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {
                close(nsdFailure(code))
            }
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
            override fun onServiceRegistered(info: NsdServiceInfo) { trySend(Unit) }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        }
        val service = NsdServiceInfo().apply {
            serviceType = SERVICE_TYPE
            serviceName = name
            this.port = port
        }
        try {
            manager.registerService(service, NsdManager.PROTOCOL_DNS_SD, listener)
            awaitClose { runCatching { manager.unregisterService(listener) } }
        } catch (failure: SecurityException) {
            throw TransportException(TransportFailure.PERMISSION, failure)
        }
    }

    @Suppress("DEPRECATION")
    suspend fun resolve(service: NsdServiceInfo): IpHint = resolver.withLock {
        val manager = nsd ?: throw TransportException(TransportFailure.UNAVAILABLE)
        withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine { result ->
                val listener = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                        if (result.isActive) result.resumeWithException(nsdFailure(code))
                    }
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        if (!result.isActive) return
                        val addresses = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses
                            else listOfNotNull(info.host)
                        if (addresses.isEmpty() || info.port !in 1..65535) {
                            result.resumeWithException(TransportException(TransportFailure.UNAVAILABLE))
                        } else result.resume(IpHint(addresses.take(8), info.port))
                    }
                }
                try {
                    manager.resolveService(service, listener)
                    if (Build.VERSION.SDK_INT >= 34) {
                        result.invokeOnCancellation { runCatching { manager.stopServiceResolution(listener) } }
                    }
                } catch (failure: SecurityException) {
                    result.resumeWithException(TransportException(TransportFailure.PERMISSION, failure))
                }
            }
        } ?: throw TransportException(TransportFailure.TIMEOUT)
    }

    private fun multicastLock(): WifiManager.MulticastLock? =
        if (Build.VERSION.SDK_INT >= 34) null else try {
            app.getSystemService(WifiManager::class.java)?.createMulticastLock("pumping-nsd")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (failure: SecurityException) {
            throw TransportException(TransportFailure.PERMISSION, failure)
        }

    private fun nsdFailure(code: Int) = TransportException(
        if (code == NsdManager.FAILURE_ALREADY_ACTIVE || code == NsdManager.FAILURE_MAX_LIMIT)
            TransportFailure.BUSY else TransportFailure.UNAVAILABLE
    )

    private companion object { const val SERVICE_TYPE = "_pumping-sync._tcp." }
}
