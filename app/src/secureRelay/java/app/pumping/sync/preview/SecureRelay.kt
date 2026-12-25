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

    private companion object {
        /** What the relay hands out for one poll (ArqsCarrier). */
        const val INBOX_SLICE = 2
        const val MAX_POLLS = 6
    }

    suspend fun cycle(
        submitPending: Boolean, pollInbox: Boolean, checkProgress: Boolean,
        mutedDrain: Boolean = false, explicitRepair: Boolean = false,
    ): RelayInboxSlice = serial.withLock {
        val start = System.nanoTime()
        var result = ResultCode.SUCCESS
        try {
            if (remote != null && routeCurrent()) {
                preview.relayIntent(peer, "$local:$remote:$generation")?.let { (id, wire) ->
                    deposit(id, wire)
                }
            }
            val muted = !preview.peerAllows(peer, SyncTransport.RELAY)
            if (mutedDrain && (!muted || !routeCurrent())) return@withLock RelayInboxSlice.STOPPED
            var inbox = if (pollInbox && (!muted || mutedDrain || explicitRepair)) carrier.poll() else emptyList()
            var removed = 0
            var polls = 1
            while (true) {
                val before = removed
                for (delivery in inbox) {
                    try {
                        if (mutedDrain && !routeCurrent()) return@withLock RelayInboxSlice.STOPPED
                        if (handleRepair(delivery)) {
                            removed++
                            continue
                        }
                        if (remote == null) {
                            carrier.acknowledge(delivery.deliveryId, AckStatus.REJECTED)
                            removed++
                            continue
                        }
                        if (!routeCurrent()) continue
                        val wire = carrier.envelopeFromPinnedPeer(delivery, local, remote)
                        if (wire == null) {
                            // The carrier acknowledges a permanently unusable frame before returning null.
                            removed++
                            continue
                        }
                        val defer = mutedDrain || !ordinaryAllowed()
                        val disposition = preview.relayReceive(peer, wire, deferred = defer,
                            controlReply = { submit("intent-ack:$local:$remote:$generation${delivery.deliveryId}", it) }) {
                            if (defer || !ordinaryAllowed()) preview.deferApplicationReceipt(peer, delivery.deliveryId, it)
                            else submit("receipt:$local:$remote:$generation${delivery.deliveryId}", it)
                        }
                        // Queue acknowledgment only; an application receipt was submitted above when one is due.
                        if (mutedDrain && !routeCurrent()) return@withLock RelayInboxSlice.STOPPED
                        when (disposition) {
                            RelayDisposition.CONSUMED, RelayDisposition.REJECTED -> {
                                carrier.acknowledge(delivery.deliveryId,
                                    if (disposition == RelayDisposition.CONSUMED) AckStatus.RECEIVED else AckStatus.REJECTED)
                                removed++
                            }
                            RelayDisposition.RETRY -> result = ResultCode.PENDING
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: Exception) {
                        if (failure.arqsRouteMissing() || failure.arqsRegistrationDenied()) throw failure
                        result = ResultCode.PENDING
                    }
                }
                // A full slice means more is waiting. At the idle pace of one poll in 20 seconds a backlog of checks would never
                // drain, and every confirmation in it would arrive late (followup 22a). The muted drain has its own loop.
                if (mutedDrain || explicitRepair || inbox.size < INBOX_SLICE ||
                    removed - before < inbox.size || polls++ == MAX_POLLS || !routeCurrent()) break
                inbox = carrier.poll()
            }
            val slice = when {
                mutedDrain && (!routeCurrent() || preview.peerAllows(peer, SyncTransport.RELAY)) -> RelayInboxSlice.STOPPED
                inbox.isEmpty() -> RelayInboxSlice.EMPTY
                removed > 0 -> RelayInboxSlice.PROGRESSED
                else -> RelayInboxSlice.RETRY
            }
            if (mutedDrain || !ordinaryAllowed()) return@withLock slice
            for ((id, wire) in preview.deferredApplicationReceipts(peer)) {
                if (!ordinaryAllowed()) break
                deposit(id, wire)
                preview.clearDeferredApplicationReceipt(peer, id)
            }
            var sent = 0
            for (operation in if (submitPending) preview.pending(peer) else emptyList()) {
                if (!ordinaryAllowed()) break
                val key = "operation:${peer.toHex()}:$local:$remote:$generation${operation.id}"
                if (!preview.relayRetryDue(key, wallClock())) continue
                submit(key, preview.prepare(peer, operation), operation.id)
                if (++sent == 2) break
            }
            // Also while changes wait: the answer still shows whether this device has what the peer has (followup 22a).
            // An inbox that is still full holds newer evidence than a question could bring.
            if (checkProgress && inbox.size < INBOX_SLICE && ordinaryAllowed()) {
                preview.relayProgressRequest(peer)?.let { (challenge, wire) ->
                    val queued = carrier.send(local, requireNotNull(remote), challenge, wire)
                    require(queued.packetId == challenge && queued.result in setOf("accepted", "duplicate"))
                }
            }
            slice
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

    private suspend fun ordinaryAllowed(): Boolean =
        remote != null && routeCurrent() && preview.peerAllows(peer, SyncTransport.RELAY)

    private suspend fun deposit(id: UUID, wire: ByteArray) {
        check(routeCurrent()) { "Relay route changed" }
        val queued = carrier.send(local, requireNotNull(remote), id, wire)
        require(queued.packetId == id && queued.result in setOf("accepted", "duplicate"))
    }

    private suspend fun submit(key: String, bytes: ByteArray, operation: String? = null) {
        val (packet, wire) = preview.relaySubmission(key, bytes, peer, operation) ?: return
        // A failed or ambiguous HTTP request leaves the exact packet ID and ciphertext for retry.
        // Only uploading a record operation counts as synchronization activity; control and receipt packets do not.
        check(routeCurrent()) { "Relay route changed" }
        val queued = carrier.send(local, requireNotNull(remote), packet, wire)
        require(queued.packetId == packet && queued.result in setOf("accepted", "duplicate"))
        // A record went out. Control packets, receipts and a repeated upload are not record movement.
        if (operation != null && queued.result == "accepted") preview.recordsMoved()
        afterCustody()
        preview.submitted(key, packet, if (operation != null) wallClock() else null)
    }
}
