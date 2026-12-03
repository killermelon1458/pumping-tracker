package app.pumping.sync.transport

import app.pumping.PumpingApp
import app.pumping.ui.PumpingTheme
import androidx.compose.foundation.isSystemInDarkTheme
import app.pumping.observability.*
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
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Debug launcher for fixed synthetic request/reply tests. It has no tracking-data access. */
class TransportLabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { PumpingTheme(isSystemInDarkTheme()) { Surface(Modifier.fillMaxSize()) { TransportLab(this) } } }
    }

}

@Composable
private fun TransportLab(activity: TransportLabActivity) {
    val scope = rememberCoroutineScope()
    val observe = (activity.application as PumpingApp).observability.testObserver(LocalObservability.TestScope.TRANSPORT_LAB)
    val ip = remember { AndroidIpDiscovery(activity) }
    var transport by remember { mutableStateOf(OpaqueSocketTransport(observe = observe)) }
    val deviceId = remember {
        val preferences = activity.getSharedPreferences("transport-lab", 0)
        preferences.getString("synthetic-id", null) ?: UUID.randomUUID().toString().replace("-", "").take(12)
            .also { preferences.edit().putString("synthetic-id", it).apply() }
    }
    val probe = remember(deviceId) { LabProbe.request(deviceId) }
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
        if (events.size == 80) events.removeAt(0)
        events.add(value)
    }
    fun newDirect() = AndroidWifiDirect(activity) { detail -> log("Wi-Fi Direct · $detail") }
    var direct by remember { mutableStateOf(newDirect()) }
    var directHost by remember { mutableStateOf(false) }

    fun shutdown(reason: String, closeRadio: Boolean = true) {
        active?.cancel()
        hosts.values.forEach { it.cancel() }
        hosts = emptyMap()
        transport.close()
        if (closeRadio) direct.close()
        directHost = false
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
                    observe(ObservationEvent(Observation.LAB_FOREGROUND, ResultCode.BACKGROUND))
                    foreground = false
                    shutdown("Background · listeners and transfers stopped")
                }
                Lifecycle.Event.ON_START -> if (!foreground) {
                    transport = OpaqueSocketTransport(observe = observe)
                    direct = newDirect()
                    foreground = true
                    observe(ObservationEvent(Observation.LAB_FOREGROUND, ResultCode.FOREGROUND))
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
            val operation = when (label) {
                "NSD discovery" -> Observation.NSD_DISCOVERY
                "Direct discovery" -> Observation.DIRECT_DISCOVERY
                "Direct host", "Direct connection" -> Observation.DIRECT_GROUP
                else -> null
            }
            val start = System.nanoTime()
            fun record(result: ResultCode) {
                operation?.let { observe(ObservationEvent(it, result, durationMs = (System.nanoTime() - start) / 1_000_000)) }
            }
            record(ResultCode.STARTED)
            try {
                block()
                record(ResultCode.SUCCESS)
            } catch (failure: TimeoutCancellationException) {
                record(failure.metricResult())
                reportFailure(label, failure)
            } catch (failure: CancellationException) {
                record(ResultCode.CANCELLED)
                throw failure
            } catch (failure: Exception) {
                record(failure.metricResult())
                reportFailure(label, failure)
            }
        }
    }
    fun host(label: String, address: InetAddress?, port: Int, advertise: Boolean) {
        val sockets = transport
        val job = scope.launch {
            try {
                sockets.listen(address, port) { request ->
                    val sender = LabProbe.requester(request) ?: throw EOFException()
                    val drop = dropReply.getAndSet(false)
                    scope.launch {
                        log(if (drop) "$label · simulated reply loss" else "$label · synthetic probe received from $sender")
                    }
                    if (drop) throw EOFException()
                    LabProbe.reply(sender, deviceId)
                }.use {
                    log("$label · listening on $port")
                    if (advertise) ip.advertise(port, LabProbe.serviceName(deviceId)).collect { log("NSD · service registered as $deviceId") }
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
    fun route(kind: RouteKind, address: String, port: Int, expected: String? = null): RouteCandidate {
        val connected = AtomicReference<InetAddress>()
        val socket = transport.route(kind, address, port, connected::set)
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
                val sender = LabProbe.responder(response, deviceId, expected)
                    ?: throw TransportException(TransportFailure.INVALID_FRAME)
                val family = if (connected.get() is Inet6Address) "IPv6" else "IPv4"
                val relation = if (sender == deviceId) "self" else "cross-device"
                log("${kind.name} · synthetic reply verified · $family · $relation $sender")
                return response
            }
        }) { true }
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState())
        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Transport Lab", style = MaterialTheme.typography.headlineMedium)
        Text("Synthetic probes only · Lab ID $deviceId")
        events.lastOrNull()?.let { Text("Latest · $it") }
        Text("IP network · ${if (ip.hasActiveNetwork()) "available" else "no active network"}")
        Text("Wi-Fi Direct · ${direct.availability()?.name ?: "available"}")
        Button({
            val previous = active
            val radio = direct
            shutdown("All tests stopped · cleaning up Direct", closeRadio = false)
            transport = OpaqueSocketTransport(observe = observe)
            active = scope.launch {
                try {
                    previous?.join()
                    radio.disconnect()
                } finally {
                    radio.close()
                    direct = newDirect()
                    log("All tests stopped")
                }
            }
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
                route(RouteKind.IP, name, IP_PORT).route.exchange(probe)
            }
        }, enabled = target.isNotBlank()) { Text("Test manual address") }
        fun testNsd(ipv6: Boolean) = testing("NSD discovery") {
            fun other(name: String) = LabProbe.serviceId(name)?.takeIf { it != deviceId }
            val choices = withTimeout(15_000) {
                ip.discover().first { services -> services.any { other(it.serviceName) != null } }
            }
            val service = choices.first { other(it.serviceName) != null }
            val peer = requireNotNull(other(service.serviceName))
            log("NSD · discovered peer $peer")
            val hint = ip.resolve(service)
            val addresses = hint.addresses.filter { if (ipv6) it is Inet6Address else it is Inet4Address }
            log("NSD · resolved peer $peer · IPv4=${hint.addresses.count { it is Inet4Address }} · IPv6=${hint.addresses.count { it is Inet6Address }}")
            if (addresses.isEmpty()) throw TransportException(TransportFailure.UNAVAILABLE)
            RouteSelection(observe = observe).exchange(probe, addresses.map {
                route(RouteKind.IP, requireNotNull(it.hostAddress), hint.port, expected = peer)
            }, { setOf(RouteKind.IP) }, rounds = 1)
        }
        Button({ testNsd(false) }) { Text("Discover and test NSD IPv4") }
        Button({ testNsd(true) }) { Text("Discover and test NSD IPv6") }

        Text("Wi-Fi Direct", style = MaterialTheme.typography.titleLarge)
        Text(when {
            directHost -> "Group owner · stop before switching to client"
            owner != null -> "Client · group joined"
            else -> "Host on one phone; find and join from the other"
        })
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
                directHost = group.localOwner
                found = emptyList()
                host("Wi-Fi Direct", group.ownerAddress, DIRECT_PORT, false)
            }
        }, enabled = !directHost && owner == null) { Text("Host Wi-Fi Direct") }
        Button({
            testing("Direct discovery") {
                found = withTimeout(20_000) { direct.discover().first { it.isNotEmpty() } }
                log("Wi-Fi Direct · found ${found.size} nearby device(s)")
            }
        }, enabled = !directHost && owner == null) { Text("Find nearby devices") }
        found.forEach { peer ->
            TextButton({
                testing("Direct connection") {
                    log("Wi-Fi Direct · selected peer #${found.indexOf(peer) + 1} · ${peer.statusName} · advertised owner=${peer.groupOwner}")
                    val group = direct.connect(peer)
                    owner = group.ownerAddress
                    route(RouteKind.WIFI_DIRECT, requireNotNull(group.ownerAddress.hostAddress), DIRECT_PORT)
                        .route.exchange(probe)
                }
            }, enabled = !directHost && owner == null) { Text("Connect to #${found.indexOf(peer) + 1} ${peer.name.ifBlank { "nearby device" }}") }
        }
        Button({
            testing("Direct reconnect") {
                route(RouteKind.WIFI_DIRECT, requireNotNull(owner?.hostAddress), DIRECT_PORT).route.exchange(probe)
            }
        }, enabled = owner != null) { Text("Retry Direct TCP") }

        Text("Recovery", style = MaterialTheme.typography.titleLarge)
        TextButton({ dropReply.set(true); log("Host · next synthetic reply will be dropped") },
            enabled = hosts.values.any { it.isActive }) { Text("Drop next host reply") }
        Button({
            testing("Failover IP → Direct") {
                RouteSelection(observe = observe).exchange(probe, listOf(
                    route(RouteKind.IP, target.trim().removeSurrounding("[", "]"), IP_PORT),
                    route(RouteKind.WIFI_DIRECT, requireNotNull(owner?.hostAddress), DIRECT_PORT),
                ), { setOf(RouteKind.IP, RouteKind.WIFI_DIRECT) }, rounds = 1)
            }
        }, enabled = target.isNotBlank() && owner != null) { Text("Test IP → Direct failover") }
        Text("Results", style = MaterialTheme.typography.titleLarge)
        TestReportControls(LocalObservability.TestScope.TRANSPORT_LAB) {
            org.json.JSONObject().put("foreground", foreground).put("listeners", hosts.size)
                .put("directHost", directHost).put("directConnected", owner != null)
        }
        TextButton({
            val report = "Pumping Transport Lab · ${app.pumping.BuildConfig.VERSION_NAME} · API ${Build.VERSION.SDK_INT} · Lab ID $deviceId\n" +
                events.joinToString("\n")
            activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Transport test", report))
            log("Diagnostic report copied")
        }) { Text("Copy diagnostic report") }
        events.asReversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

private const val IP_PORT = 38491
private const val DIRECT_PORT = 38492
