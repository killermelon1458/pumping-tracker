package app.pumping.sync.transport.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Releases an LE link that outlives its L2CAP channels (research finding, cycle 3).
 *
 * Measured on the test pair (S21 API 34, Tab S6 API 32): after a refused L2CAP connection, and after
 * S21-initiated connections, the LE ACL link stayed up indefinitely, after every app socket had closed and
 * the app process had exited, until Bluetooth restarted. Stuck links accumulated across sessions and the
 * peers then refused or timed out new connections. Attaching a GATT client to the same peer and
 * disconnecting it made the stack drop the link within about 30 s (0 stuck links in 10 cycles, versus one
 * per run without it). App file descriptors did not grow in any variant.
 *
 * Use when the link is known or likely to have been up moments ago: a socket connected, a connect attempt was
 * refused quickly, or a connect was cancelled mid-flight (a race loser; measured to leave a stuck link). After
 * a timed-out attempt there may be no link, and connectGatt would try to create one, so that case is skipped.
 * Scoped to the session peer's one-off address; other apps' links are untouched. Bounded to about 6 s;
 * typically under 100 ms.
 */
internal object LeLinkRelease {
    private const val STEP_MS = 3_000L

    @SuppressLint("MissingPermission")
    fun release(context: Context, device: BluetoothDevice): String = runCatching {
        val connected = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) connected.countDown()
                if (newState == BluetoothProfile.STATE_DISCONNECTED) { connected.countDown(); disconnected.countDown() }
            }
        }
        val start = SystemClock.elapsedRealtime()
        val gatt = device.connectGatt(context.applicationContext, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: return "NO_GATT"
        try {
            val attached = connected.await(STEP_MS, TimeUnit.MILLISECONDS)
            gatt.disconnect()
            val released = disconnected.await(STEP_MS, TimeUnit.MILLISECONDS)
            (if (attached) "attached" else "noattach") + "/" + (if (released) "released" else "noevent") +
                "@" + (SystemClock.elapsedRealtime() - start)
        } finally {
            gatt.close()
        }
    }.getOrElse { it.javaClass.simpleName }

    /** A connect failure this fast means the peer answered (an LE link existed) and refused the channel. */
    const val REFUSED_WITHIN_MS = 2_500L
}
