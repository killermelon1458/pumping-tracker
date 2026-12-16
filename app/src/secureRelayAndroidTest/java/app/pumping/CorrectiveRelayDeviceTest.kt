package app.pumping

import android.os.SystemClock
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.data.Session
import app.pumping.data.Settings
import app.pumping.observability.LocalObservability
import app.pumping.sync.TrackingSyncStatusStore
import app.pumping.sync.preview.DEFAULT_ARQS_RELAY
import app.pumping.sync.preview.OperationalPreviewRelay
import app.pumping.sync.preview.RelayDisposition
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.preview.TrackingSyncRuntime
import app.pumping.sync.transport.ArqsCarrier
import app.pumping.ui.compactSyncLabel
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import us.voidpoint.arqs.NodeIdentity
import us.voidpoint.arqs.AckStatus
import us.voidpoint.arqs.e2ee.E2ee
import us.voidpoint.arqs.e2ee.RelationshipId

/** The runner uses the exact debug APK and only the dedicated synthetic pair created by the lab script. */
class CorrectiveRelayDeviceTest {
    @Test fun exchange() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val action = InstrumentationRegistry.getArguments().getString("correctiveAction")
        assumeTrue(instrumentation is TrackingQualificationRunner && action != null)
        val app = instrumentation.targetContext.applicationContext as PumpingApp
        val runtime = withContext(Dispatchers.Main) { TrackingSyncRuntime.get(app) }
        require(runtime.options.value.relayOrigin == DEFAULT_ARQS_RELAY)
        val folder = File(app.filesDir, "corrective-relay").apply { mkdirs() }
        assertTrue(runtime.refreshPairing())
        assertTrue(runtime.hasRelayRoute())
        when (action) {
            "stage" -> {
                // The sibling installation is stopped. Direct fixture submission arranges an authenticated
                // disabled message ahead of valid in-flight records without enabling the app's own network.
                withContext(Dispatchers.Main) {
                    runtime.configure(runtime.options.value.copy(ip = false, remote = false))
                }
                val preview = field(runtime, "secure") as SecurePreview
                val relay = field(runtime, "relay") as OperationalPreviewRelay
                val peer = preview.activeRelationship()
                val (identity, remote) = binding(relay, peer)
                val now = System.currentTimeMillis()
                val attempt = requireNotNull(preview.relayIntent(peer, "corrective-muted-fixture"))
                ArqsCarrier(DEFAULT_ARQS_RELAY, identity.apiKey).use { carrier ->
                    val sent = carrier.send(identity.defaultEndpointId, remote, attempt.first, attempt.second)
                    assertEquals("accepted", sent.result)
                    val duplicate = carrier.send(identity.defaultEndpointId, remote, attempt.first, attempt.second)
                    assertEquals("duplicate", duplicate.result)
                    assertEquals(sent.deliveryId, duplicate.deliveryId)
                    repeat(14) { index ->
                        val at = now - (40L + index) * 86_400_000L
                        app.repository.saveSession(Session(start = at, end = at + 60_000, activeSeconds = 60, volume = 30_000))
                    }
                    val pending = preview.pending(peer)
                    assertEquals(14, pending.size)
                    for (group in pending) {
                        val id = UUID.randomUUID()
                        assertEquals("accepted", carrier.send(identity.defaultEndpointId, remote, id, preview.prepare(peer, group)).result)
                    }
                }
                File(folder, "staged").writeText(attempt.first.toString())
            }
            "replay" -> {
                val preview = field(runtime, "secure") as SecurePreview
                val e2ee = field(preview, "e2ee") as E2ee
                val peer = preview.activeRelationship()
                val (identity, remote) = binding(field(runtime, "relay") as OperationalPreviewRelay, peer)
                ArqsCarrier(DEFAULT_ARQS_RELAY, identity.apiKey).use { carrier ->
                    suspend fun takeReply(): ByteArray = withTimeout(140_000L) {
                        var reply: ByteArray? = null
                        while (reply == null) {
                            for (delivery in carrier.poll()) {
                                val wire = carrier.envelopeFromPinnedPeer(delivery, identity.defaultEndpointId, remote) ?: continue
                                val message = e2ee.open(wire).verifiedMessage
                                if (message?.relationshipId == peer) {
                                    val json = JSONObject(message.payload().decodeToString())
                                    if (json.optString("type") == "transport-intent-v1" && json.optBoolean("reply")) reply = wire
                                }
                                // This endpoint and all queued data are synthetic. For the first control reply
                                // deliberately remove mailbox custody without delivering it to the app.
                                carrier.acknowledge(delivery.deliveryId, AckStatus.RECEIVED)
                            }
                            if (reply == null) delay(5_000L)
                        }
                        requireNotNull(reply)
                    }
                    takeReply()
                    assertTrue(preview.directIntentPending(peer))
                    val retry = withTimeout(75_000L) {
                        var attempt = preview.relayIntent(peer, "corrective-muted-fixture")
                        while (attempt == null) {
                            delay(2_000L)
                            attempt = preview.relayIntent(peer, "corrective-muted-fixture")
                        }
                        attempt
                    }
                    assertEquals(File(folder, "staged").readText(), retry.first.toString())
                    assertEquals("accepted", carrier.send(identity.defaultEndpointId, remote, retry.first, retry.second).result)
                    val reply = takeReply()
                    assertEquals(RelayDisposition.CONSUMED, preview.relayReceive(peer, reply) { error("Unexpected reply") })
                    assertTrue(!preview.directIntentPending(peer))
                }
                File(folder, "replayed").writeText("Same packet accepted after removal; renewed authenticated acknowledgement confirmed")
            }
            "observe" -> {
                val baseline = app.repository.dao.allSessions().size
                val start = SystemClock.elapsedRealtime()
                val trace = StringBuilder()
                val pollTrace = StringBuilder()
                var polled = relayPollCount(app)
                fun observePolls() {
                    val count = relayPollCount(app)
                    if (count > polled) pollTrace.appendLine("${SystemClock.elapsedRealtime() - start} +${count - polled}")
                    polled = count
                }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                    withTimeout(75_000L) {
                        while (app.repository.dao.allSessions().size < baseline + 14) {
                            sample(trace)
                            observePolls()
                            delay(200L)
                        }
                    }
                    val drainedAt = SystemClock.elapsedRealtime() - start
                    assertEquals(baseline + 14, app.repository.dao.allSessions().size)
                    delay(2_000L) // Let the productive drain make its final empty check.
                    observePolls()
                    val idlePolls = relayPollCount(app)
                    withContext(Dispatchers.Main) {
                        runtime.setForeground("corrective-navigation", true)
                        repeat(4) { runtime.requestNow() }
                        runtime.setForeground("corrective-navigation", false)
                    }
                    repeat(20) { sample(trace); delay(500L) }
                    assertEquals(idlePolls, relayPollCount(app))
                    val ready = File(folder, "drained")
                    ready.writeText("records=14 drainedMs=$drainedAt totalPolls=$idlePolls")
                    withTimeout(300_000L) {
                        while (File(folder, "finish").exists().not()) {
                            sample(trace)
                            observePolls()
                            delay(500L)
                        }
                    }
                    File(folder, "polls").writeText(pollTrace.toString())
                    assertTrue(pollTrace.isNotEmpty())
                    scenario.moveToState(Lifecycle.State.CREATED)
                }
                File(folder, "status").writeText(trace.toString())
            }
            "resume" -> {
                withContext(Dispatchers.Main) {
                    val options = runtime.options.value
                    runtime.configure(options.copy(enabled = true, paused = false, ip = false, remote = true))
                }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                    withTimeout(150_000L) {
                        val preview = field(runtime, "secure") as SecurePreview
                        val peer = preview.activeRelationship()
                        while (preview.pendingCount(peer) != 0) delay(500L)
                    }
                }
                assertNotNull(TrackingSyncStatusStore.status.value.lastSynced)
                File(folder, "resumed").writeText("sender application receipts caught up")
            }
            else -> error("Unknown corrective action")
        }
    }

    private fun field(instance: Any, name: String): Any? =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)

    private fun binding(relay: OperationalPreviewRelay, peer: RelationshipId): Pair<NodeIdentity, UUID> {
        val loaded = relay.javaClass.getDeclaredMethod("load").apply { isAccessible = true }.invoke(relay) as Pair<*, *>
        val remote = relay.javaClass.declaredMethods.single { it.name == "pinned" }.apply { isAccessible = true }
            .invoke(relay, peer) as UUID
        return loaded.second as NodeIdentity to remote
    }

    private fun relayPollCount(app: PumpingApp): Int {
        val output = ByteArrayOutputStream()
        app.observability.export(LocalObservability.Stream.CONNECTIONS, output)
        val events = JSONObject(output.toString(Charsets.UTF_8.name())).getJSONArray("events")
        return (0 until events.length()).count { events.getJSONObject(it).optString("operation") == "RELAY_POLL" }
    }

    private fun sample(trace: StringBuilder) {
        val now = System.currentTimeMillis()
        val status = TrackingSyncStatusStore.status.value
        trace.appendLine("$now ${status.pairing} ${status.lastSynced} ${status.transferring} ${compactSyncLabel(status, now - 400L, Settings())}")
    }
}
