package app.pumping.sync.preview

import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.pumping.PumpingApp
import app.pumping.sync.transport.OpaqueSocketTransport
import app.pumping.sync.transport.RouteKind
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import us.voidpoint.arqs.e2ee.InspectedArtifact

internal fun pairingQr(text: String): Bitmap =
    BarcodeEncoder().encodeBitmap(text, BarcodeFormat.QR_CODE, 640, 640)

class SecurePreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val observer = (application as PumpingApp).observability::connection
        setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                var preview by remember { mutableStateOf<SecurePreview?>(null) }
                var transport by remember { mutableStateOf<OpaqueSocketTransport?>(null) }
                var listener by remember { mutableStateOf<OpaqueSocketTransport.Listener?>(null) }
                var offered by remember { mutableStateOf<String?>(null) }
                var scanned by remember { mutableStateOf<InspectedArtifact?>(null) }
                var comparison by remember { mutableStateOf("") }
                var automatic by remember { mutableStateOf(PreviewSyncJob.destination(this@SecurePreviewActivity) != null) }
                var host by remember { mutableStateOf(PreviewSyncJob.destination(this@SecurePreviewActivity).orEmpty()) }
                var status by remember { mutableStateOf("Opening synthetic database…") }
                var busy by remember { mutableStateOf(false) }
                var count by remember { mutableStateOf("") }

                fun task(action: suspend (SecurePreview) -> Unit) {
                    val connection = preview ?: return
                    if (busy) return
                    busy = true
                    scope.launch {
                        try {
                            action(connection)
                            count = connection.counts()
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            status = "Action failed. Check pairing or the network and retry."
                        } finally {
                            busy = false
                        }
                    }
                }

                LaunchedEffect(Unit) {
                    try {
                        val opened = SecurePreview.open(this@SecurePreviewActivity, observe = observer)
                        preview = opened
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            transport = OpaqueSocketTransport(observe = observer)
                        }
                        opened.recoverInbox()
                        count = opened.counts()
                        status = "Ready"
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        status = "Synthetic security storage unavailable."
                    }
                }
                DisposableEffect(Unit) {
                    val watcher = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_START -> {
                                PreviewSyncJob.trigger(this@SecurePreviewActivity)
                                if (preview != null && transport == null) {
                                    transport = OpaqueSocketTransport(observe = observer)
                                }
                            }
                            Lifecycle.Event.ON_STOP -> {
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
                        preview?.close()
                    }
                }

                val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
                    result.contents?.let { text ->
                        task {
                            scanned = withContext(Dispatchers.IO) { it.inspect(text) }
                            comparison = ""
                        }
                    }
                }
                val enabled = preview != null && !busy
                Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Text("Synthetic synchronization", style = MaterialTheme.typography.headlineSmall)
                    Text("Use only these generated records. Pair while both test devices are physically present.")
                    preview?.let { Text("This device fingerprint\n${it.fingerprint()}") }
                    Button(onClick = {
                        task {
                            offered = withContext(Dispatchers.IO) { it.invitation() }
                            status = "Ask the other device to scan this invitation."
                        }
                    }, enabled = enabled) { Text("Show invitation QR") }
                    Button(onClick = {
                        scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setBeepEnabled(false).setOrientationLocked(false))
                    }, enabled = enabled) { Text("Scan pairing QR") }
                    offered?.let { code ->
                        val image = remember(code) { pairingQr(code).asImageBitmap() }
                        Image(image, "Pairing QR", Modifier.size(300.dp))
                        TextButton(onClick = { offered = null }) { Text("Hide QR") }
                    }
                    Text(count)
                    Button(onClick = { task { it.seed(); PreviewSyncJob.trigger(this@SecurePreviewActivity); status = "Synthetic session added." } }, enabled = enabled) {
                        Text("Add synthetic session")
                    }
                    Button(onClick = {
                        task { it.seedFeedingAndStash(); PreviewSyncJob.trigger(this@SecurePreviewActivity); status = "Synthetic feed and stash withdrawal added." }
                    }, enabled = enabled) { Text("Add synthetic feed and stash") }
                    OutlinedTextField(host, { host = it }, label = { Text("Peer Wi-Fi IP address") }, singleLine = true)
                    Button(onClick = {
                        task { replica ->
                            listener = withContext(Dispatchers.IO) {
                                requireNotNull(transport).listen(null, PORT) { packet ->
                                    runBlocking { replica.receive(packet) }.also {
                                        scope.launch { count = replica.counts() }
                                    }
                                }
                            }
                            status = "Listening on port $PORT"
                        }
                    }, enabled = enabled && listener == null) { Text("Listen for a paired device") }
                    Button(onClick = {
                        listener?.close()
                        listener = null
                        status = "Listener stopped."
                    }, enabled = listener != null) { Text("Stop listening") }
                    TextButton(onClick = {
                        val destination = host.trim()
                        task { replica ->
                            if (!automatic) withContext(Dispatchers.IO) { replica.activeRelationship() }
                            PreviewSyncJob.configure(this@SecurePreviewActivity, if (automatic) null else destination)
                            automatic = !automatic
                        }
                    }, enabled = enabled && (automatic || host.isNotBlank())) {
                        Text(if (automatic) "Disable automatic LAN send" else "Enable automatic LAN send")
                    }
                    Button(onClick = {
                        task { replica ->
                            val address = host.trim()
                            require(address.isNotEmpty())
                            val route = requireNotNull(transport).route(RouteKind.IP, address, PORT)
                            val relationship = withContext(Dispatchers.IO) { replica.activeRelationship() }
                            replica.pending(relationship).forEach { replica.send(relationship, it, route) }
                            count = replica.counts()
                            status = "Authenticated application receipts received."
                        }
                    }, enabled = enabled && host.isNotBlank()) { Text("Send synthetic history") }
                    Text(status)
                }
                scanned?.let { artifact ->
                    AlertDialog(
                        onDismissRequest = { scanned = null; comparison = "" },
                        title = { Text("Verify the device in front of you") },
                        text = {
                            Column {
                                Text(artifact.peerIdentityId.toHex())
                                OutlinedTextField(comparison, { comparison = it.take(80) }, singleLine = true,
                                    label = { Text("Fingerprint shown on the other device") })
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                val compared = comparison.trim().lowercase()
                                scanned = null
                                comparison = ""
                                task { replica ->
                                    val paired = withContext(Dispatchers.IO) { replica.approve(artifact, compared) }
                                    offered = paired.response
                                    status = if (paired.response != null) "Show this response QR to the inviter."
                                        else "Pairing completed on this device."
                                }
                            }, enabled = !busy && comparison.trim().equals(artifact.peerIdentityId.toHex(), true)) {
                                Text("Approve device")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { scanned = null; comparison = "" }) { Text("Cancel") }
                        },
                    )
                }
            }
        }
    }

    private companion object { const val PORT = 38493 }
}
