package app.pumping.sync.transport.session

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.widget.TextView
import app.pumping.observability.Observation
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.transport.OpaqueSocketTransport
import app.pumping.sync.transport.bt.BleAdvertiser
import app.pumping.sync.transport.bt.BleRendezvous
import app.pumping.sync.transport.bt.BluetoothChannel
import app.pumping.sync.transport.bt.BluetoothStreamServer
import app.pumping.sync.transport.bt.reasonName
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Initiator of a "sync on open" or "sync after save" opportunity. It opens bounded listeners (L2CAP
 * and/or LAN), advertises one version-2 sync request with a fresh token, and waits until a woken peer
 * has completed one bidirectional session: the peer's pushes applied here, and our pending groups
 * receipted by the peer. Everything stops when it completes or [timeoutMillis] elapses.
 * Completion means durable application on both sides, not advertisement detection or socket setup.
 */
internal class OpenSyncInitiator(
    private val context: Context,
    private val slot: String,
    private val l2cap: Boolean,
    private val lan: Boolean,
    private val timeoutMillis: Long = 30_000,
    private val lowLatency: Boolean = true,
    private val lanPort: Int = LAN_PORT,
) {
    init { require(l2cap || lan) }

    suspend fun run(triggerElapsed: Long = SystemClock.elapsedRealtime()): JSONObject {
        val outcomes = ConcurrentHashMap<String, Int>()
        val result = JSONObject().put("l2cap", l2cap).put("lan", lan)
        fun mark(name: String) = result.put(name, SystemClock.elapsedRealtime() - triggerElapsed)
        // Listeners and the advertisement start first; opening the database and keys overlaps with the
        // peer's wake-up. Requests that arrive early wait (bounded) for the session host.
        val ready = CompletableDeferred<SyncSessionHost>()
        fun handle(request: ByteArray): ByteArray = runBlocking { withTimeout(10_000) { ready.await() } }.handle(request)
        var server: BluetoothStreamServer? = null
        var socket: OpaqueSocketTransport? = null
        var listener: java.io.Closeable? = null
        var host: SyncSessionHost? = null
        try {
            server = if (l2cap) BluetoothStreamServer(context, BluetoothChannel.L2CAP_LE, idleMillis = 10_000, reply = ::handle) else null
            socket = if (lan) OpaqueSocketTransport(deadlineMillis = 5_000) else null
            listener = socket?.listen(null, lanPort, ::handle)
            BleAdvertiser(context).use { advertiser ->
                val flags = (if (l2cap) BleRendezvous.FLAG_L2CAP else 0) or (if (lan) BleRendezvous.FLAG_LAN else 0)
                advertiser.start(server?.psm ?: 0, BleRendezvous.newToken(), lowLatency, flags)
                mark("advertisingMs")
                SecurePreview.open(context, slot, { event ->
                    if (event.operation == Observation.SECURE_ACCEPTANCE) outcomes.merge(event.result.name, 1, Int::plus)
                }).use { preview ->
                    mark("openMs")
                    val peer = preview.activeRelationship()
                    result.put("pendingOutBefore", preview.pending(peer).size).put("countsBefore", preview.counts())
                    val session = SyncSessionHost(preview, peer)
                    host = session
                    ready.complete(session)
                    val done = withTimeoutOrNull(timeoutMillis - (SystemClock.elapsedRealtime() - triggerElapsed)) {
                        session.completed.await()
                    }
                    result.put("completed", done != null)
                    if (done != null) result.put("completeMs", done.completedElapsed!! - triggerElapsed)
                    session.summary().firstRequestElapsed?.let { result.put("firstRequestMs", it - triggerElapsed) }
                    result.put("pulledByPeer", session.summary().pulledOut).put("rejected", session.summary().rejected)
                    advertiser.close()
                    delay(300) // let the final EMPTY reply flush before closing
                    listener?.close()
                    server?.close()
                    session.close()
                    result.put("pendingOutAfter", preview.pending(peer).size).put("countsAfter", preview.counts())
                }
            }
        } catch (failure: Exception) {
            result.put("completed", false).put("failure", failure.reasonName() + ":" + failure.javaClass.simpleName)
        } finally {
            ready.cancel()
            listener?.close()
            socket?.close()
            server?.close()
            host?.close()
        }
        return result.put("acceptance", JSONObject(outcomes.toMap())).put("cpuMs", Process.getElapsedCpuTime())
            .put("sinceProcessStartMs", SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
            .put("doneWallMs", System.currentTimeMillis())
    }

    companion object {
        /** Experiment-only port, distinct from the preview LAN port so the official app is never contacted. */
        const val LAN_PORT = 38494
        fun resultFile(context: Context, run: String) = File(File(context.noBackupFilesDir, "open-sync").apply { mkdirs() },
            "$run.json")
    }
}

/**
 * Stands in for "the caregiver opens Pumping Tracker": a launch runs one bounded sync opportunity and
 * records the result for later retrieval. Not a launcher entry; started explicitly with extras.
 */
class OpenSyncActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        val created = SystemClock.elapsedRealtime()
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "Checking nearby device…"; setPadding(48, 96, 48, 48) })
        if (savedInstanceState != null) return
        val slot = intent.getStringExtra("slot") ?: return finish()
        val run = intent.getStringExtra("run")?.takeIf { it.matches(Regex("[A-Za-z0-9-]{1,40}")) } ?: return finish()
        val transports = intent.getStringExtra("transports") ?: "l2cap"
        val processStart = Process.getStartElapsedRealtime()
        scope.launch(Dispatchers.IO) {
            val result = OpenSyncInitiator(applicationContext, slot, "l2cap" in transports, "lan" in transports,
                intent.getLongExtra("timeout", 30_000)).run(created)
            result.put("activityCreatedAfterProcessStartMs", created - processStart).put("startWallMs",
                System.currentTimeMillis() - (SystemClock.elapsedRealtime() - created))
            OpenSyncInitiator.resultFile(applicationContext, run).writeText(result.toString())
            launch(Dispatchers.Main) { finish() }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
