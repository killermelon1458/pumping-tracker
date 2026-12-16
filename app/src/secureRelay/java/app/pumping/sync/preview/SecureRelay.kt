package app.pumping.sync.preview

import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.transport.RelayMailbox
import app.pumping.sync.transport.arqsRouteMissing
import app.pumping.sync.transport.arqsRegistrationDenied
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import us.voidpoint.arqs.AckStatus
import us.voidpoint.arqs.Delivery
import us.voidpoint.arqs.e2ee.RelationshipId

/** One bounded cycle for a dedicated synthetic relay route provisioned after offline pairing. */
internal class SecureRelay(
    private val preview: SecurePreview,
    private val carrier: RelayMailbox,
    private val local: UUID,
    private val remote: UUID?,
    private val peer: RelationshipId,
    private val observe: (ObservationEvent) -> Unit = {},
    private val afterCustody: () -> Unit = {},
    private val generation: String = "",
    private val routeCurrent: () -> Boolean = { true },
    private val handleRepair: suspend (Delivery) -> Boolean = { false },
) {
    private val serial = Mutex()

    suspend fun cycle(submitPending: Boolean, pollInbox: Boolean, checkProgress: Boolean) = serial.withLock {
        val start = System.nanoTime()
        var result = ResultCode.SUCCESS
        try {
            for (delivery in if (pollInbox) carrier.poll() else emptyList()) {
                try {
                    if (handleRepair(delivery)) continue
                    if (remote == null) {
                        carrier.acknowledge(delivery.deliveryId, AckStatus.REJECTED)
                        continue
                    }
                    if (!routeCurrent()) continue
                    val wire = carrier.envelopeFromPinnedPeer(delivery, local, remote) ?: continue
                    val disposition = preview.relayReceive(peer, wire) {
                        submit("receipt:$local:$remote:$generation${delivery.deliveryId}", it)
                    }
                    // Queue acknowledgment only; an application receipt was submitted above when one is due.
                    when (disposition) {
                        RelayDisposition.CONSUMED -> carrier.acknowledge(delivery.deliveryId, AckStatus.RECEIVED)
                        RelayDisposition.REJECTED -> carrier.acknowledge(delivery.deliveryId, AckStatus.REJECTED)
                        RelayDisposition.RETRY -> result = ResultCode.PENDING
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    if (failure.arqsRouteMissing() || failure.arqsRegistrationDenied()) throw failure
                    result = ResultCode.PENDING
                }
            }
            if (remote == null || !routeCurrent()) return@withLock
            var sent = 0
            for (operation in if (submitPending) preview.pending(peer) else emptyList()) {
                if (!routeCurrent()) break
                val key = "operation:${peer.toHex()}:$local:$remote:$generation${operation.id}"
                if (!preview.relayRetryDue(key, System.currentTimeMillis())) continue
                submit(key, preview.prepare(peer, operation), operation.id)
                if (++sent == 2) break
            }
            if (checkProgress && routeCurrent() && preview.pendingCount(peer) == 0) {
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
        // Only uploading a record operation counts as synchronization activity; control and receipt packets do not.
        check(routeCurrent()) { "Relay route changed" }
        val queued = carrier.send(local, requireNotNull(remote), packet, wire)
        require(queued.packetId == packet && queued.result in setOf("accepted", "duplicate"))
        afterCustody()
        preview.submitted(key, packet, if (operation != null) System.currentTimeMillis() else null)
    }
}
