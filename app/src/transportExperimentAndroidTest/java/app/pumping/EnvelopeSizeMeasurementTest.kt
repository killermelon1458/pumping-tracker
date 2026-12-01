package app.pumping

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.SyncGroup
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.RouteKind
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Measures actual sealed preview envelope sizes for representative synthetic workloads.
 * Two isolated preview slots are paired in-process. Nothing touches a radio or real records.
 */
class EnvelopeSizeMeasurementTest {
    @Test fun measureSealedEnvelopeSizes() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        fun emit(value: JSONObject) = instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\nENVELOPE $value\n") })
        fun slot() = "m" + UUID.randomUUID().toString().replace("-", "").take(11)
        val a = SecurePreview.open(context, slot())
        val b = SecurePreview.open(context, slot())
        try {
            val response = b.approvePhysicallyScanned(b.inspect(a.invitation())).response!!
            val peer = a.approvePhysicallyScanned(a.inspect(response)).relationship
            val toB = b.activeRelationship()
            // Mirrors SecurePreview.encodeGroup so plaintext size is measured, not estimated.
            fun plaintext(g: SyncGroup) = JSONObject().put("type", "group").put("id", g.id).put("dataset", g.dataset)
                .put("origin", g.origin).put("sequence", g.sequence).put("context", g.context).put("payload", g.payload)
                .put("digest", g.digest).put("kind", g.kind).put("importEvent", g.importEvent ?: JSONObject.NULL)
                .toString().encodeToByteArray().size
            val probeSize = intArrayOf(0, 0)
            val measuring = object : OpaqueRoute {
                override val kind = RouteKind.IP
                override suspend fun exchange(message: ByteArray): ByteArray {
                    probeSize[0] = message.size
                    return b.receive(message).also { probeSize[1] = it.size }
                }
            }
            a.probe(peer, measuring)
            emit(JSONObject().put("workload", "probe").put("request", probeSize[0]).put("reply", probeSize[1]))

            suspend fun measure(label: String, before: Set<String>) {
                val groups = a.outgoing().filter { it.id !in before }
                var total = 0
                groups.forEach { group ->
                    val wire = a.prepare(peer, group)
                    val receipt = b.receive(wire)
                    total += wire.size
                    emit(JSONObject().put("workload", label).put("kind", group.kind).put("plaintext", plaintext(group))
                        .put("envelope", wire.size).put("overhead", wire.size - plaintext(group)).put("receipt", receipt.size))
                }
                emit(JSONObject().put("workload", "$label-total").put("groups", groups.size).put("envelopeBytes", total))
            }
            var seen = emptySet<String>()
            a.seed(); measure("single-pump", seen); seen = a.outgoing().map { it.id }.toSet()
            a.seedFeedingAndStash(); measure("feeding+stash", seen); seen = a.outgoing().map { it.id }.toSet()
            repeat(20) { a.seed() }; measure("batch-20-pump", seen)
            assertTrue(a.outgoing().isNotEmpty() && toB.toHex().isNotEmpty())
        } finally {
            a.close(); b.close()
        }
    }
}
