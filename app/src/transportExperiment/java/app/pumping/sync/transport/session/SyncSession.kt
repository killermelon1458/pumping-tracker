package app.pumping.sync.transport.session

import android.os.SystemClock
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.RouteKind
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import us.voidpoint.arqs.e2ee.RelationshipId

/**
 * Experimental bidirectional sync session over one request/reply route, driven by the connecting side.
 *
 * The production engine has push only (SecurePreview.send/receive). Retrieving a sleeping peer's
 * changes needs that peer to send. A woken peer can connect back to the initiator, so the connecting
 * client drives both directions: it pushes its own pending groups and then pulls the host's pending
 * groups. The host's sends go through an unmodified SecurePreview.send over a reverse route, so its
 * exact-ciphertext outbox, receipts and duplicate handling stay as they are.
 *
 * Wire: the request body is [op][payload] and the reply body is [status][payload]. Every payload is an
 * E2EE envelope or empty. This framing carries no identity or authority. All authentication comes from
 * E2EE: the client probes first, and every group and receipt is verified by SecurePreview.
 */
internal object SessionWire {
    const val DELIVER: Byte = 1 // payload: E2EE envelope (probe or group) -> OK + E2EE reply
    const val PULL: Byte = 2 // empty -> OK + E2EE group envelope | EMPTY
    const val RECEIPT: Byte = 3 // payload: E2EE receipt for the last pulled group -> OK | REJECT
    const val OK: Byte = 0x10
    const val EMPTY: Byte = 0x11
    const val REJECT: Byte = 0x12

    fun frame(op: Byte, payload: ByteArray = ByteArray(0)) = byteArrayOf(op) + payload
    fun op(body: ByteArray): Byte = body.firstOrNull() ?: throw SessionException("empty frame")
    fun payload(body: ByteArray): ByteArray = body.copyOfRange(1, body.size)
}

internal class SessionException(message: String) : Exception(message)

internal data class HostSummary(
    val deliveredIn: Int, val pulledOut: Int, val rejected: Int, val firstRequestElapsed: Long?, val completedElapsed: Long?,
)

/**
 * Initiator side. Call [handle] for each request; it blocks and is bounded. A session is complete when the
 * client's PULL finds nothing left: by then every client push has been answered with a receipt, and
 * every host group has a verified, durably recorded receipt. Each SyncSessionHost serves one logical
 * session with one peer.
 */
internal class SyncSessionHost(
    private val preview: SecurePreview,
    private val peer: RelationshipId,
    private val receiptMillis: Long = 15_000,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var outbound: Channel<ByteArray>? = null
    private var receipts: Channel<ByteArray>? = null
    private var sending: Deferred<Unit>? = null
    private val failed = mutableSetOf<String>()
    private val delivered = AtomicInteger()
    private val pulled = AtomicInteger()
    @Volatile private var firstRequest: Long? = null
    val completed = CompletableDeferred<HostSummary>()

    fun summary() = HostSummary(delivered.get(), pulled.get(), failed.size, firstRequest, completed.takeIf { it.isCompleted }
        ?.getCompleted()?.completedElapsed)

    fun handle(request: ByteArray): ByteArray = synchronized(lock) {
        if (firstRequest == null) firstRequest = SystemClock.elapsedRealtime()
        runBlocking {
            when (SessionWire.op(request)) {
                SessionWire.DELIVER -> SessionWire.frame(SessionWire.OK, preview.receive(SessionWire.payload(request)))
                    .also { delivered.incrementAndGet() }
                SessionWire.PULL -> pull()
                SessionWire.RECEIPT -> receipt(SessionWire.payload(request))
                else -> throw SessionException("unknown op")
            }
        }
    }

    private suspend fun pull(): ByteArray {
        // A repeated PULL while a receipt is outstanding means the client abandoned it. The group stays
        // pending and the next session retransmits the same stored ciphertext.
        sending?.cancel()
        sending = null
        val group = preview.pending(peer).firstOrNull { it.id !in failed }
        if (group == null) {
            completed.complete(HostSummary(delivered.get(), pulled.get(), failed.size, firstRequest, SystemClock.elapsedRealtime()))
            return SessionWire.frame(SessionWire.EMPTY)
        }
        val out = Channel<ByteArray>(1)
        val back = Channel<ByteArray>(1)
        outbound = out
        receipts = back
        val reverse = object : OpaqueRoute {
            override val kind = RouteKind.IP // fixture-only placeholder; SecurePreview records no path from it
            override suspend fun exchange(message: ByteArray): ByteArray {
                out.send(message)
                return withTimeout(receiptMillis) { back.receive() }
            }
        }
        val job = scope.async { preview.send(peer, group, reverse) }
        sending = job
        return try {
            select {
                out.onReceive { SessionWire.frame(SessionWire.OK, it) }
                job.onAwait { failed += group.id; SessionWire.frame(SessionWire.REJECT) }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed += group.id
            sending = null
            SessionWire.frame(SessionWire.REJECT)
        }
    }

    private suspend fun receipt(bytes: ByteArray): ByteArray {
        val job = sending ?: return SessionWire.frame(SessionWire.REJECT)
        val back = requireNotNull(receipts)
        back.send(bytes)
        return try {
            job.await()
            pulled.incrementAndGet()
            SessionWire.frame(SessionWire.OK)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            SessionWire.frame(SessionWire.REJECT)
        } finally {
            sending = null
        }
    }

    override fun close() {
        scope.cancel()
        completed.cancel()
    }
}

internal data class ClientSummary(val pushed: Int, val pulled: Int, val probeMs: Long, val totalMs: Long)

/** Where a test asks the client to break off, leaving durable state for a later retry. */
internal enum class Interrupt { NONE, AFTER_PULL, DURING_PUSH }

/** Connecting side: authenticate the host, push our pending groups, then pull until the host is empty. */
internal object SyncSessionClient {
    suspend fun run(
        preview: SecurePreview,
        peer: RelationshipId,
        kind: RouteKind,
        interrupt: Interrupt = Interrupt.NONE,
        exchange: suspend (ByteArray) -> ByteArray,
    ): ClientSummary {
        val start = SystemClock.elapsedRealtime()
        suspend fun call(op: Byte, payload: ByteArray = ByteArray(0)): Pair<Byte, ByteArray> {
            val reply = exchange(SessionWire.frame(op, payload))
            return SessionWire.op(reply) to SessionWire.payload(reply)
        }
        val deliver = object : OpaqueRoute {
            override val kind = kind
            override suspend fun exchange(message: ByteArray): ByteArray {
                val (status, body) = call(SessionWire.DELIVER, message)
                if (status != SessionWire.OK) throw SessionException("deliver rejected")
                return body
            }
        }
        preview.probe(peer, deliver)
        val probeMs = SystemClock.elapsedRealtime() - start
        var pushed = 0
        for (group in preview.pending(peer)) {
            if (interrupt == Interrupt.DURING_PUSH) {
                kotlinx.coroutines.withTimeoutOrNull(40) { preview.send(peer, group, deliver) }
                throw SessionException("interrupted during push")
            }
            preview.send(peer, group, deliver)
            pushed++
        }
        var pulled = 0
        while (pulled < MAX_PULLS) {
            val (status, envelope) = call(SessionWire.PULL)
            if (status == SessionWire.EMPTY) break
            if (status != SessionWire.OK) throw SessionException("pull rejected")
            // receive() verifies, durably applies and returns our receipt; a repeat is a harmless DUPLICATE.
            val receipt = preview.receive(envelope)
            if (interrupt == Interrupt.AFTER_PULL) throw SessionException("interrupted after pull")
            val (ack, _) = call(SessionWire.RECEIPT, receipt)
            if (ack != SessionWire.OK) throw SessionException("receipt rejected")
            pulled++
        }
        return ClientSummary(pushed, pulled, probeMs, SystemClock.elapsedRealtime() - start)
    }

    private const val MAX_PULLS = 64
}
