package app.pumping.sync.transport.bt

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope

/**
 * Role reversal for the connect-back session (research only).
 *
 * Measured on the test pair: an LE connection from the S21 (central) to the tablet (peripheral) times
 * out in the controller (`on_create_connection_timeout`) in most attempts, while the opposite
 * direction connects reliably. A design that always makes the woken peer the LE central therefore
 * depends on one direction of one device pair working. With reversal, the woken peer also listens on
 * a fresh L2CAP PSM and advertises a version-3 offer that echoes the request token; the initiator,
 * which is already active for its bounded opportunity, connects to it and serves the same request /
 * reply session over that socket. Whichever link connects first carries the session. The session
 * roles, framing and authentication do not change.
 */
internal class ReverseOffer(context: Context, private val token: ByteArray) : Closeable {
    private val server: BluetoothServerSocket =
        BluetoothStream.listen(BluetoothStream.adapter(context), BluetoothChannel.L2CAP_LE)
    private val advertiser = BleAdvertiser(context)
    private val closed = AtomicBoolean()
    val psm: Int = server.psm

    /** Accepted sockets, consumed one per session attempt; the accept loop lives as long as the offer. */
    private val sockets = Channel<BluetoothSocket>(Channel.UNLIMITED)

    suspend fun start() {
        thread(name = "pumping-bt-offer", isDaemon = true) {
            try {
                while (!closed.get()) {
                    val socket = server.accept()
                    if (sockets.trySend(socket).isFailure) runCatching { socket.close() }
                }
            } catch (_: Exception) {
                // close() unblocks accept.
            }
        }
        advertiser.start(psm, token, lowLatency = true, serviceData = BleRendezvous.encodeOffer(psm, token))
    }

    /** Next socket the initiator connected. Cancelling the wait leaves the offer open for a later attempt. */
    suspend fun next(): BluetoothSocket = sockets.receive()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        advertiser.close()
        runCatching { server.close() }
        sockets.close()
        while (true) { val queued = sockets.tryReceive().getOrNull() ?: break; runCatching { queued.close() } }
    }
}

/** Result of racing the forward connect-back against the reverse offer. */
internal class RacedLink(val route: BluetoothRoute, val kind: String) : Closeable {
    override fun close() = route.close()
}

/**
 * Returns the first link that connects: [forward] (we dial the initiator's PSM) or [reverse] (the
 * initiator dials our offer). A failure of one waits for the other; if both fail, the last failure is
 * thrown. A link that connects after the winner is closed.
 */
internal suspend fun raceLinks(
    context: Context,
    device: BluetoothDevice,
    forward: (suspend () -> BluetoothRoute)?,
    reverse: ReverseOffer?,
): RacedLink = supervisorScope {
    val candidates = buildList {
        if (forward != null) add(async { runCatching { RacedLink(forward(), "forward") } })
        if (reverse != null) add(async {
            runCatching {
                val socket = reverse.next()
                RacedLink(BluetoothRoute(context, device, BluetoothChannel.L2CAP_LE, 0, adopted = socket), "reverse")
            }
        })
    }.toMutableList()
    require(candidates.isNotEmpty())
    var lastFailure: Throwable? = null
    while (candidates.isNotEmpty()) {
        val (done, outcome) = select {
            candidates.forEach { candidate -> candidate.onAwait { candidate to it } }
        }
        candidates.remove(done)
        val link = outcome.getOrNull()
        if (link != null) {
            // Losers are cancelled (a forward dial closes its socket; waiting for an offer socket does not
            // close the offer). A loser that had already connected is closed.
            candidates.forEach { loser ->
                if (loser.isCompleted) loser.getCompleted().getOrNull()?.close() else loser.cancel()
            }
            return@supervisorScope link
        }
        lastFailure = outcome.exceptionOrNull()
    }
    throw lastFailure ?: IllegalStateException("no link")
}
