package app.pumping.sync.transport.bt

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.os.SystemClock
import app.pumping.sync.transport.TransportException
import app.pumping.sync.transport.TransportFailure
import java.io.Closeable
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * BLE rendezvous for the Pumping Bluetooth stream transport.
 *
 * Advertisement: a fixed protocol service UUID only (no device name, TX power or manufacturer data).
 * Scan response: service data = [version 1][PSM big-endian 2 bytes][4-byte random session token].
 * The token is fresh for every hosting session and links nothing across sessions. The UUID identifies
 * only the protocol. Every field is an untrusted hint; peers authenticate through E2EE afterwards.
 */
internal object BleRendezvous {
    val SERVICE: ParcelUuid = ParcelUuid(UUID.fromString("7c3b1f2e-5a54-4d1e-9f0a-3b6e2c8d4a91"))
    private const val VERSION: Byte = 1
    private val random = SecureRandom()

    fun newToken(): ByteArray = ByteArray(4).also(random::nextBytes)

    fun encode(psm: Int, token: ByteArray): ByteArray {
        require(psm in 1..0xFFFF && token.size == 4)
        return byteArrayOf(VERSION, (psm ushr 8).toByte(), psm.toByte()) + token
    }

    /** A wake beacon carries PSM 0: "a peer has work for you", with no listener behind it. */
    fun encodeBeacon(token: ByteArray): ByteArray {
        require(token.size == 4)
        return byteArrayOf(VERSION, 0, 0) + token
    }

    fun isBeacon(data: ByteArray?): Boolean = data != null && data.size == 7 && data[0] == VERSION &&
        data[1] == 0.toByte() && data[2] == 0.toByte()

    /** Returns null for anything that is not a well-formed version-1 hint. */
    fun decode(data: ByteArray?): Pair<Int, ByteArray>? {
        if (data == null || data.size != 7 || data[0] != VERSION) return null
        val psm = ((data[1].toInt() and 0xFF) shl 8) or (data[2].toInt() and 0xFF)
        return if (psm == 0) null else psm to data.copyOfRange(3, 7)
    }
}

internal data class BleHint(
    val device: BluetoothDevice,
    val psm: Int,
    val token: ByteArray,
    val rssi: Int,
    val seenElapsedMs: Long,
) {
    val tokenHex: String get() = token.joinToString("") { "%02x".format(it) }
}

/** One advertising set owned by this object. close() stops only that set. */
internal class BleAdvertiser(context: Context) : Closeable {
    private val adapter = context.applicationContext.getSystemService(BluetoothManager::class.java)?.adapter
    private var advertiser: BluetoothLeAdvertiser? = null
    private var callback: AdvertiseCallback? = null

    /** Suspends until the controller confirms advertising, or throws a classified failure. */
    /** psm = 0 advertises a wake beacon instead of a listener hint. */
    suspend fun start(psm: Int, token: ByteArray, lowLatency: Boolean = true) {
        check(callback == null) { "Already advertising" }
        val le = try {
            adapter?.takeIf { it.isEnabled }?.bluetoothLeAdvertiser
        } catch (failure: SecurityException) {
            throw TransportException(TransportFailure.PERMISSION, failure)
        } ?: throw TransportException(TransportFailure.UNAVAILABLE)
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(if (lowLatency) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY else AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0) // Lifetime is bounded by the owning session, which always calls close().
            .build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
            .addServiceUuid(BleRendezvous.SERVICE).build()
        val response = AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
            .addServiceData(BleRendezvous.SERVICE,
                if (psm == 0) BleRendezvous.encodeBeacon(token) else BleRendezvous.encode(psm, token)).build()
        val started = withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine<Unit> { result ->
                val cb = object : AdvertiseCallback() {
                    override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                        if (result.isActive) result.resume(Unit)
                    }
                    override fun onStartFailure(errorCode: Int) {
                        val reason = when (errorCode) {
                            ADVERTISE_FAILED_TOO_MANY_ADVERTISERS, ADVERTISE_FAILED_ALREADY_STARTED -> TransportFailure.BUSY
                            else -> TransportFailure.UNAVAILABLE // DATA_TOO_LARGE, FEATURE_UNSUPPORTED, INTERNAL_ERROR
                        }
                        if (result.isActive) result.resumeWithException(TransportException(reason, BleFailure("advertise", errorCode)))
                    }
                }
                callback = cb
                advertiser = le
                try {
                    le.startAdvertising(settings, data, response, cb)
                } catch (failure: SecurityException) {
                    result.resumeWithException(TransportException(TransportFailure.PERMISSION, failure))
                }
            }
        }
        if (started == null) {
            close()
            throw TransportException(TransportFailure.TIMEOUT)
        }
    }

    override fun close() {
        val cb = callback ?: return
        callback = null
        runCatching { advertiser?.stopAdvertising(cb) }
        advertiser = null
    }
}

/**
 * Filtered scan for Pumping rendezvous hints. The flow stops scanning when collection ends.
 * Android silently throttles apps that start more than five scans per 30 seconds, so callers
 * must reuse a hint for reconnection rather than rescanning for every attempt.
 */
internal fun bleScan(context: Context, lowLatency: Boolean = true): Flow<BleHint> = callbackFlow {
    val adapter = context.applicationContext.getSystemService(BluetoothManager::class.java)?.adapter
    val scanner = try {
        adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
    } catch (failure: SecurityException) {
        throw TransportException(TransportFailure.PERMISSION, failure)
    } ?: throw TransportException(TransportFailure.UNAVAILABLE)
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val hint = BleRendezvous.decode(result.scanRecord?.getServiceData(BleRendezvous.SERVICE)) ?: return
            trySend(BleHint(result.device, hint.first, hint.second, result.rssi, SystemClock.elapsedRealtime()))
        }
        override fun onScanFailed(errorCode: Int) {
            val reason = if (errorCode == SCAN_FAILED_ALREADY_STARTED) TransportFailure.BUSY else TransportFailure.UNAVAILABLE
            close(TransportException(reason, BleFailure("scan", errorCode)))
        }
    }
    val filter = ScanFilter.Builder().setServiceUuid(BleRendezvous.SERVICE).build()
    val settings = ScanSettings.Builder()
        .setScanMode(if (lowLatency) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_LOW_POWER)
        .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
        .build()
    try {
        scanner.startScan(listOf(filter), settings, callback)
    } catch (failure: SecurityException) {
        throw TransportException(TransportFailure.PERMISSION, failure)
    }
    awaitClose { runCatching { scanner.stopScan(callback) } }
}

/** Platform callback code kept as a cause for classification. */
internal class BleFailure(val operation: String, val code: Int) : Exception("$operation failed: $code")
