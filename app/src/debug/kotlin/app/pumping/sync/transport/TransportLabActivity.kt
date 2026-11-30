package app.pumping.sync.transport

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.io.EOFException
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Debug launcher for fixed synthetic request/reply tests. It has no tracking-data access. */
class TransportLabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface { TransportLab(this) } } }
    }

}

@Composable
private fun TransportLab(activity: TransportLabActivity) {
    val scope = rememberCoroutineScope()
    val ip = remember { AndroidIpDiscovery(activity) }
    var transport by remember { mutableStateOf(OpaqueSocketTransport()) }
    var direct by remember { mutableStateOf(AndroidWifiDirect(activity)) }
    var target by remember { mutableStateOf("") }
    var owner by remember { mutableStateOf<InetAddress?>(null) }
    var found by remember { mutableStateOf(listOf<WifiPeerHint>()) }
    var active by remember { mutableStateOf<Job?>(null) }
    var hosts by remember { mutableStateOf<Map<Int, Job>>(emptyMap()) }
    var localAddresses by remember { mutableStateOf("") }
    var foreground by remember { mutableStateOf(true) }
    val dropReply = remember { AtomicBoolean() }
    val events = remember { mutableStateListOf<String>() }

    fun log(value: String) {
        if (events.size == 40) events.removeAt(0)
        events.add(value)
    }
    fun shutdown(reason: String) {
        active?.cancel()
        hosts.values.forEach { it.cancel() }
        hosts = emptyMap()
        transport.close()
        direct.close()
        owner = null
        found = emptyList()
        localAddresses = ""
        dropReply.set(false)
        log(reason)
    }
    DisposableEffect(Unit) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    foreground = false
                    shutdown("Background · listeners and transfers stopped")
                }
                Lifecycle.Event.ON_START -> if (!foreground) {
                    transport = OpaqueSocketTransport()
                    direct = AndroidWifiDirect(activity)
                    foreground = true
                    log("Foreground · ready to retry manually")
                }
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            transport.close()
            direct.close()
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        log(if (direct.availability() == TransportFailure.PERMISSION) "Wi-Fi Direct permission denied"
            else "Permission updated · ${direct.availability()?.name ?: "Wi-Fi Direct available"}")
    }

    fun reportFailure(label: String, failure: Exception) {
        val reason = when (failure) {
            is TimeoutCancellationException -> "TIMEOUT"
            is TransportException -> failure.reason.name
            is SecurityException -> "PERMISSION"
            is IllegalArgumentException -> "INVALID ADDRESS"
            else -> failure.javaClass.simpleName
        }
        log("$label · $reason")
    }
    fun testing(label: String, block: suspend () -> Unit) {
        if (!foreground || active?.isActive == true) return
        active = scope.launch {
            log("$label · started")
            try {
                block()
            } catch (failure: TimeoutCancellationException) {
                reportFailure(label, failure)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                reportFailure(label, failure)
            }
        }
    }
    fun host(label: String, address: InetAddress?, port: Int, advertise: Boolean) {
        val sockets = transport
        val job = scope.launch {
            try {
                sockets.listen(address, port) { request ->
                    if (!request.contentEquals(PROBE)) throw EOFException()
                    val drop = dropReply.getAndSet(false)
                    scope.launch {
                        log(if (drop) "$label · simulated reply loss" else "$label · synthetic probe received")
                    }
                    if (drop) throw EOFException()
                    REPLY
                }.use {
                    log("$label · listening on $port")
                    if (advertise) ip.advertise(port).collect { log("NSD · service registered") }
                    else awaitCancellation()
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                reportFailure(label, failure)
            }
        }
        hosts = hosts + (port to job)
    }
    fun route(kind: RouteKind, address: String, port: Int): RouteCandidate {
        val socket = transport.route(kind, address, port)
        return RouteCandidate(object : OpaqueRoute {
            override val kind = socket.kind
            override suspend fun exchange(message: ByteArray): ByteArray {
                log("${kind.name} · attempting")
                val response = try {
                    socket.exchange(message)
                } catch (failure: TransportException) {
                    log("${kind.name} · ${failure.reason.name}")
                    throw failure
                }
                if (!response.contentEquals(REPLY)) throw TransportException(TransportFailure.INVALID_FRAME)
                log("${kind.name} · synthetic reply verified")
                return response
            }
        }) { true }
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState())
        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Transport Lab", style = MaterialTheme.typography.headlineMedium)
        Text("Synthetic probes only")
        events.lastOrNull()?.let { Text("Latest · $it") }
        Text("IP network · ${if (ip.hasActiveNetwork()) "available" else "no active network"}")
        Text("Wi-Fi Direct · ${direct.availability()?.name ?: "available"}")
        Button({
            shutdown("All tests stopped")
            transport = OpaqueSocketTransport()
            direct = AndroidWifiDirect(activity)
        }) { Text("Stop all") }

        Text("LAN and routed IP", style = MaterialTheme.typography.titleLarge)
        Button({
            testing("IP host") {
                localAddresses = withContext(Dispatchers.IO) {
                    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                        .filter { it.isUp && !it.isLoopback }
                        .flatMap { it.inetAddresses.toList() }
                        .filterNot { it.isLoopbackAddress }
                        .mapNotNull { it.hostAddress }.distinct().take(12).joinToString("\n")
                }
                host("IP", null, IP_PORT, true)
            }
        }, enabled = hosts[IP_PORT]?.isActive != true) { Text("Host IP and advertise with NSD") }
        if (localAddresses.isNotEmpty()) Text(localAddresses)
        OutlinedTextField(target, { target = it.take(255) }, Modifier.fillMaxWidth().testTag("transport-host"),
            label = { Text("IPv4, IPv6, or hostname") }, singleLine = true)
        Button({
            testing("Manual IP") {
                val name = target.trim().removeSurrounding("[", "]")
                route(RouteKind.IP, name, IP_PORT).route.exchange(PROBE)
            }
        }, enabled = target.isNotBlank()) { Text("Test manual address") }
        Button({
            testing("NSD discovery") {
                val choices = withTimeout(15_000) {
                    ip.discover().first { services -> services.any { it.serviceName.startsWith("Pumping sync") } }
                }
                val service = choices.first { it.serviceName.startsWith("Pumping sync") }
                log("NSD · service discovered")
                val hint = ip.resolve(service)
                log("NSD · resolved ${hint.addresses.size} address(es)")
                RouteSelection().exchange(PROBE, hint.addresses.map {
                    route(RouteKind.IP, requireNotNull(it.hostAddress), hint.port)
                }, { setOf(RouteKind.IP) }, rounds = 1)
            }
        }) { Text("Discover, resolve and test NSD") }

        Text("Wi-Fi Direct", style = MaterialTheme.typography.titleLarge)
        TextButton({
            val permissions = if (Build.VERSION.SDK_INT >= 33) arrayOf(AndroidWifiDirect.requiredPermission())
            else arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
            permission.launch(permissions)
        }) { Text("Grant or retry Wi-Fi Direct permission") }
        if (direct.availability() == TransportFailure.PERMISSION) {
            TextButton({
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.packageName, null)))
            }) { Text("Open Android app settings") }
        }
        Button({
            testing("Direct host") {
                val group = direct.host()
                host("Wi-Fi Direct", group.ownerAddress, DIRECT_PORT, false)
            }
        }, enabled = hosts[DIRECT_PORT]?.isActive != true) { Text("Host Wi-Fi Direct") }
        Button({
            testing("Direct discovery") {
                found = withTimeout(20_000) { direct.discover().first { it.isNotEmpty() } }
                log("Wi-Fi Direct · found ${found.size} nearby device(s)")
            }
        }) { Text("Find nearby devices") }
        found.forEach { peer ->
            TextButton({
                testing("Direct connection") {
                    val group = direct.connect(peer)
                    owner = group.ownerAddress
                    route(RouteKind.WIFI_DIRECT, requireNotNull(group.ownerAddress.hostAddress), DIRECT_PORT)
                        .route.exchange(PROBE)
                }
            }) { Text("Connect to ${peer.name.ifBlank { "nearby device" }}") }
        }
        Button({
            testing("Direct reconnect") {
                route(RouteKind.WIFI_DIRECT, requireNotNull(owner?.hostAddress), DIRECT_PORT).route.exchange(PROBE)
            }
        }, enabled = owner != null) { Text("Retry Direct TCP") }

        Text("Recovery", style = MaterialTheme.typography.titleLarge)
        TextButton({ dropReply.set(true); log("Host · next synthetic reply will be dropped") },
            enabled = hosts.values.any { it.isActive }) { Text("Drop next host reply") }
        Button({
            testing("Failover IP → Direct") {
                RouteSelection().exchange(PROBE, listOf(
                    route(RouteKind.IP, target.trim().removeSurrounding("[", "]"), IP_PORT),
                    route(RouteKind.WIFI_DIRECT, requireNotNull(owner?.hostAddress), DIRECT_PORT),
                ), { setOf(RouteKind.IP, RouteKind.WIFI_DIRECT) }, rounds = 1)
            }
        }, enabled = target.isNotBlank() && owner != null) { Text("Test IP → Direct failover") }
        Text("Results", style = MaterialTheme.typography.titleLarge)
        TextButton({
            val report = "Pumping Transport Lab · ${app.pumping.BuildConfig.VERSION_NAME} · API ${Build.VERSION.SDK_INT}\n" +
                events.joinToString("\n")
            activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Transport test", report))
            log("Diagnostic report copied")
        }) { Text("Copy diagnostic report") }
        events.asReversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

private const val IP_PORT = 38491
private const val DIRECT_PORT = 38492
private val PROBE = byteArrayOf(19, -24, 0, 36)
private val REPLY = PROBE.reversedArray()
