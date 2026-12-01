package app.pumping.sync.transport.bt

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothProfile
import android.content.Context
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * L2CAP CoC sockets cannot set LE connection parameters. A GATT client on the same LE link can:
 * requestConnectionPriority(HIGH) asks for a short (about 7.5-15 ms) interval, and setPreferredPhy
 * asks for 2M PHY when both controllers support it. No GATT services are read or written.
 * The tuner lives only as long as the active session, and close() releases the GATT client.
 */
internal class LeLinkTuner private constructor(private val gatt: BluetoothGatt, val phy: AtomicInteger) : Closeable {
    override fun close() {
        runCatching { gatt.disconnect() }
        runCatching { gatt.close() }
    }

    companion object {
        /** Best effort. Returns null when the link cannot be tuned within [waitMillis]. */
        fun attach(context: Context, device: BluetoothDevice, high: Boolean, twoM: Boolean, waitMillis: Long = 3_000): LeLinkTuner? {
            val connected = CountDownLatch(1)
            val phy = AtomicInteger(0)
            val callback = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                    if (newState == BluetoothProfile.STATE_CONNECTED) connected.countDown()
                }
                override fun onPhyUpdate(gatt: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) {
                    if (status == BluetoothGatt.GATT_SUCCESS) phy.set(txPhy)
                }
            }
            val gatt = try {
                device.connectGatt(context.applicationContext, false, callback, BluetoothDevice.TRANSPORT_LE)
            } catch (_: SecurityException) {
                return null
            } ?: return null
            return try {
                if (!connected.await(waitMillis, TimeUnit.MILLISECONDS)) {
                    runCatching { gatt.close() }
                    return null
                }
                if (high) gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                if (twoM) gatt.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK,
                    BluetoothDevice.PHY_OPTION_NO_PREFERRED)
                LeLinkTuner(gatt, phy)
            } catch (_: SecurityException) {
                runCatching { gatt.close() }
                null
            }
        }
    }
}
