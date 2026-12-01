package app.pumping.sync.transport.bt

import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.launch

/**
 * Research only: an OS-owned filtered BLE scan that delivers matches to [BleWakeReceiver] through a
 * PendingIntent, so a match can start the app process after ordinary process death. A match is an
 * untrusted hint. Without a configured synthetic slot the receiver only records timing. With one, a
 * wake beacon starts a bounded listener; the sender must still authenticate through E2EE.
 * Bounds: one registration, a low-power scan mode by default, and automatic unregistration after
 * [MAX_WAKES] deliveries.
 */
internal object BleWake {
    const val MAX_WAKES = 20
    private const val REQUEST = 4711

    fun log(context: Context) = File(context.noBackupFilesDir, "ble-wake.log")
    /** When present, a wake beacon makes the receiver serve this isolated synthetic preview slot. */
    fun slotFile(context: Context) = File(context.noBackupFilesDir, "ble-wake-slot")
    const val SERVE_WINDOW_MS = 25_000L
    const val QUIET_MS = 4_000L

    @Synchronized fun append(context: Context, line: String) {
        val log = log(context)
        val count = if (log.exists()) log.readLines().size else 0
        if (count < 4 * MAX_WAKES) log.appendText("${System.currentTimeMillis()} ${SystemClock.elapsedRealtime()} $line\n")
    }

    private fun intent(context: Context): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            // The platform must fill in the scan results, so the PendingIntent is mutable. Explicit target.
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, REQUEST,
            Intent(context, BleWakeReceiver::class.java).setAction(ACTION), flags)
    }

    /** Returns the platform status code: 0 on success. */
    fun register(context: Context, lowPower: Boolean = true): Int {
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return -1
        val filter = ScanFilter.Builder().setServiceUuid(BleRendezvous.SERVICE).build()
        val settings = ScanSettings.Builder()
            .setScanMode(if (lowPower) ScanSettings.SCAN_MODE_LOW_POWER else ScanSettings.SCAN_MODE_BALANCED)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_FIRST_MATCH)
            .build()
        log(context).delete()
        return scanner.startScan(listOf(filter), settings, intent(context))
    }

    fun unregister(context: Context) {
        slotFile(context).delete()
        runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(intent(context))
        }
    }

    const val ACTION = "app.pumping.sync.transport.bt.BLE_WAKE"
}

class BleWakeReceiver : BroadcastReceiver() {
    companion object { private val serving = java.util.concurrent.atomic.AtomicBoolean() }

    override fun onReceive(context: Context, intent: Intent) {
        val results: List<ScanResult> = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableArrayListExtra(android.bluetooth.le.BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java).orEmpty()
        else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra<ScanResult>(
            android.bluetooth.le.BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT).orEmpty()
        val hints = results.count { BleRendezvous.decode(it.scanRecord?.getServiceData(BleRendezvous.SERVICE)) != null }
        val beacons = results.count { BleRendezvous.isBeacon(it.scanRecord?.getServiceData(BleRendezvous.SERVICE)) }
        val log = BleWake.log(context)
        val count = if (log.exists()) log.readLines().count { it.contains(" wake ") } else 0
        // Wall clock is recorded only to compare with the host's advertising start time.
        BleWake.append(context, "wake results=${results.size} hints=$hints beacons=$beacons " +
            "error=${intent.getIntExtra(android.bluetooth.le.BluetoothLeScanner.EXTRA_ERROR_CODE, 0)}")
        if (count + 1 >= BleWake.MAX_WAKES) BleWake.unregister(context)
        val slot = BleWake.slotFile(context).takeIf { it.exists() }?.readText()?.trim()
        if (beacons > 0 && slot != null && serving.compareAndSet(false, true)) serve(context.applicationContext, slot, goAsync())
    }

    /**
     * Bounded wake-then-serve: open the isolated synthetic slot, listen on L2CAP and advertise the PSM
     * until the peer has been quiet for QUIET_MS after its last exchange, or SERVE_WINDOW_MS elapses.
     * The broadcast's goAsync() keeps the process and a wakelock for this window only.
     */
    private fun serve(context: Context, slot: String, pending: PendingResult) {
        val started = SystemClock.elapsedRealtime()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            var exchanges = 0
            var result = "SUCCESS"
            try {
                kotlinx.coroutines.withTimeout(BleWake.SERVE_WINDOW_MS) {
                    app.pumping.sync.preview.SecurePreview.open(context, slot).use { preview ->
                        BluetoothStreamServer(context, BluetoothChannel.L2CAP_LE, idleMillis = 6_000) { envelope ->
                            kotlinx.coroutines.runBlocking { preview.receive(envelope) }
                        }.use { server ->
                            BleAdvertiser(context).use { advertiser ->
                                advertiser.start(server.psm, BleRendezvous.newToken())
                                BleWake.append(context, "serving afterMs=${SystemClock.elapsedRealtime() - started}")
                                var seen = 0
                                var quietSince = SystemClock.elapsedRealtime()
                                while (true) {
                                    kotlinx.coroutines.delay(250)
                                    val now = server.exchanges.get()
                                    if (now != seen) { seen = now; quietSince = SystemClock.elapsedRealtime() }
                                    else if (now > 0 && SystemClock.elapsedRealtime() - quietSince > BleWake.QUIET_MS) break
                                }
                                exchanges = seen
                                kotlinx.coroutines.delay(500) // let the final reply flush
                            }
                        }
                    }
                }
            } catch (failure: Exception) {
                result = failure.reasonName()
            } finally {
                BleWake.append(context, "served result=$result exchanges=$exchanges ms=${SystemClock.elapsedRealtime() - started}")
                serving.set(false)
                pending.finish()
            }
        }
    }
}
