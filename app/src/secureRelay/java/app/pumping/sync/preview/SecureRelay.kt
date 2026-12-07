package app.pumping.sync.preview

import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.transport.ArqsCarrier
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import us.voidpoint.arqs.AckStatus
import us.voidpoint.arqs.e2ee.RelationshipId

/** One bounded cycle for a dedicated synthetic relay route provisioned after offline pairing. */
internal class SecureRelay(
    private val preview: SecurePreview,
    private val carrier: ArqsCarrier,
    private val local: UUID,
    private val remote: UUID,
    private val peer: RelationshipId,
    private val observe: (ObservationEvent) -> Unit = {},
    private val afterCustody: () -> Unit = {},
) {
    private val serial = Mutex()

    suspend fun cycle(submitPending: Boolean, pollInbox: Boolean, checkProgress: Boolean) = serial.withLock {
        val start = System.nanoTime()
        var result = ResultCode.SUCCESS
        try {
            for (delivery in if (pollInbox) carrier.poll() else emptyList()) {
                val packet = delivery.packet
                if (packet.fromEndpointId != remote || packet.toEndpointId != local ||
                    delivery.destinationEndpointId != local ||
                    ArqsCarrier.headers.any { (key, value) -> packet.headers[key] != value }) continue
                try {
                    val wire = try {
                        carrier.envelope(delivery)
                    } catch (_: app.pumping.sync.transport.TransportException) {
                        carrier.acknowledge(delivery.deliveryId, AckStatus.RECEIVED)
                        continue
                    }
                    val finished = preview.relayReceive(peer, wire) {
                        submit("receipt:$local:$remote:${delivery.deliveryId}", it)
                    }
                    if (finished) carrier.acknowledge(delivery.deliveryId, AckStatus.RECEIVED)
                    else result = ResultCode.PENDING
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    result = ResultCode.PENDING
                }
            }
            var sent = 0
            for (operation in if (submitPending) preview.pending(peer) else emptyList()) {
                val key = "operation:${peer.toHex()}:$local:$remote:${operation.id}"
                if (!preview.relayRetryDue(key, System.currentTimeMillis())) continue
                preview.transferringRecords { submit(key, preview.prepare(peer, operation), operation.id) }
                if (++sent == 2) break
            }
            if (checkProgress && preview.pendingCount(peer) == 0) {
                preview.relayProgressRequest(peer)?.let { (challenge, wire) ->
                    val queued = carrier.send(local, remote, challenge, wire)
                    require(queued.packetId == challenge && queued.result in setOf("accepted", "duplicate"))
                }
            }
        } catch (cancel: CancellationException) {
            result = ResultCode.CANCELLED
            throw cancel
        } catch (failure: Exception) {
            result = ResultCode.FAILURE
            throw failure
        } finally {
            observe(ObservationEvent(Observation.SECURE_RELAY_CYCLE, result, PathKind.ARQS,
                durationMs = (System.nanoTime() - start) / 1_000_000))
        }
    }

    private suspend fun submit(key: String, bytes: ByteArray, operation: String? = null) {
        val (packet, wire) = preview.relaySubmission(key, bytes, peer, operation) ?: return
        // A failed or ambiguous HTTP request leaves the exact packet ID and ciphertext for retry.
        val queued = carrier.send(local, remote, packet, wire)
        require(queued.packetId == packet && queued.result in setOf("accepted", "duplicate"))
        afterCustody()
        preview.submitted(key, packet, if (operation != null) System.currentTimeMillis() else null)
    }
}
