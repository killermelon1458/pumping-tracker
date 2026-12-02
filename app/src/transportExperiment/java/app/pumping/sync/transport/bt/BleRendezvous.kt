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

    /** Returns null for anything that is not a well-formed hint with a listener PSM (version 1 or 2). */
    fun decode(data: ByteArray?): Pair<Int, ByteArray>? = parse(data)?.takeIf { it.psm != 0 }?.let { it.psm to it.token }

    /**
     * Version 2 sync request: [2][flags][PSM:2][token:4]. Flags say which listeners the initiator has
     * opened for this request only: [FLAG_L2CAP] (PSM valid) and/or [FLAG_LAN] (the peer uses its stored
     * pairing route). Flags are untrusted hints; they only select what the woken peer tries first.
     */
    fun encodeRequest(flags: Int, psm: Int, token: ByteArray): ByteArray {
        require(flags in 1..0xFF && psm in 0..0xFFFF && token.size == 4)
        require((flags and FLAG_L2CAP == 0) == (psm == 0))
        return byteArrayOf(VERSION_2, flags.toByte(), (psm ushr 8).toByte(), psm.toByte()) + token
    }

    fun parse(data: ByteArray?): Advert? = when {
        data == null -> null
        data.size == 7 && data[0] == VERSION -> Advert(1, if (data[1] == 0.toByte() && data[2] == 0.toByte()) 0 else FLAG_L2CAP,
            ((data[1].toInt() and 0xFF) shl 8) or (data[2].toInt() and 0xFF), data.copyOfRange(3, 7))
        data.size == 8 && data[0] == VERSION_2 -> {
            val flags = data[1].toInt() and 0xFF
            val psm = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
            // Unknown flag bits or an inconsistent PSM make the hint malformed; drop it cheaply.
            if (flags == 0 || flags and FLAG_MASK.inv() != 0 || (flags and FLAG_L2CAP == 0) != (psm == 0)) null
            else Advert(2, flags, psm, data.copyOfRange(4, 8))
        }
        else -> null
    }

    data class Advert(val version: Int, val flags: Int, val psm: Int, val token: ByteArray) {
        val tokenHex: String get() = token.joinToString("") { "%02x".format(it) }
        val l2cap: Boolean get() = flags and FLAG_L2CAP != 0
        val lan: Boolean get() = flags and FLAG_LAN != 0
    }

    const val VERSION_2: Byte = 2

    /** Hardware-offloadable filter for version-2 requests: service data for the protocol UUID starting with 2. */
    fun requestFilter(): ScanFilter = ScanFilter.Builder()
        .setServiceData(SERVICE, byteArrayOf(VERSION_2), byteArrayOf(0xFF.toByte())).build()
    const val FLAG_L2CAP = 1
    const val FLAG_LAN = 2
    private const val FLAG_MASK = FLAG_L2CAP or FLAG_LAN

    /**
     * Version 3 role-reversal offer from a woken peer: [3][0][PSM:2][request token:4]. It echoes the
     * token of the request it answers, so only that initiator connects to it (filtered in hardware), and
     * it carries nothing else. Version 3 never matches the version-2 wake filter, so an offer cannot wake
     * anyone. Like every hint it is untrusted; the session is authenticated by E2EE.
     */
    const val VERSION_3: Byte = 3

    fun encodeOffer(psm: Int, token: ByteArray): ByteArray {
        require(psm in 1..0xFFFF && token.size == 4)
        return byteArrayOf(VERSION_3, 0, (psm ushr 8).toByte(), psm.toByte()) + token
    }

    /** Returns the PSM of a well-formed offer for [token], or null. */
    fun parseOffer(data: ByteArray?, token: ByteArray): Int? {
        if (data == null || data.size != 8 || data[0] != VERSION_3 || data[1] != 0.toByte()) return null
        if (!data.copyOfRange(4, 8).contentEquals(token)) return null
        return (((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)).takeIf { it != 0 }
    }

    /** Offloadable filter: version 3 and exactly this request token. */
    fun offerFilter(token: ByteArray): ScanFilter = ScanFilter.Builder().setServiceData(SERVICE,
        byteArrayOf(VERSION_3, 0, 0, 0) + token,
        byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())).build()
}

internal data class BleHint(
    val device: BluetoothDevice,
    val psm: Int,
    val token: ByteArray,
    val rssi: Int,
    val seenElapsedMs: Long,
    /** 1 = listener hint, 2 = sync request. */
    val version: Int = 1,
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
    /** [flags] non-null advertises a version-2 sync request instead of a version-1 hint. */
    /** [serviceData] non-null advertises exactly that primary-packet service data (version-3 offer). */
    suspend fun start(psm: Int, token: ByteArray, lowLatency: Boolean = true, flags: Int? = null, serviceData: ByteArray? = null) {
        check(callback == null) { "Already advertising" }
        val le = try {
            adapter?.takeIf { it.isEnabled }?.bluetoothLeAdvertiser
        } catch (failure: SecurityException) {
            throw TransportException(TransportFailure.PERMISSION, failure)
        } ?: throw TransportException(TransportFailure.UNAVAILABLE)
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(if (lowLatency) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY else AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(psm != 0)
            .setTimeout(0) // Lifetime is bounded by the owning session, which always calls close().
            .build()
        // Version 2 puts the request in the primary packet (flags 3 + service data 26 = 29 of 31 bytes) so a
        // hardware-filtered FIRST_MATCH delivery carries it even when no scan response was collected.
        // Version 1 keeps the UUID in the primary packet and the hint in the scan response.
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false).apply {
            if (serviceData != null) addServiceData(BleRendezvous.SERVICE, serviceData)
            else if (flags != null) addServiceData(BleRendezvous.SERVICE, BleRendezvous.encodeRequest(flags, psm, token))
            else addServiceUuid(BleRendezvous.SERVICE)
        }.build()
        val response = if (flags != null || serviceData != null) null else AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
            .addServiceData(BleRendezvous.SERVICE, if (psm == 0) BleRendezvous.encodeBeacon(token) else BleRendezvous.encode(psm, token))
            .build()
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
            val advert = BleRendezvous.parse(result.scanRecord?.getServiceData(BleRendezvous.SERVICE))?.takeIf { it.psm != 0 } ?: return
            trySend(BleHint(result.device, advert.psm, advert.token, result.rssi, SystemClock.elapsedRealtime(), advert.version))
        }
        override fun onScanFailed(errorCode: Int) {
            val reason = if (errorCode == SCAN_FAILED_ALREADY_STARTED) TransportFailure.BUSY else TransportFailure.UNAVAILABLE
            close(TransportException(reason, BleFailure("scan", errorCode)))
        }
    }
    val filters = listOf(ScanFilter.Builder().setServiceUuid(BleRendezvous.SERVICE).build(), BleRendezvous.requestFilter())
    val settings = ScanSettings.Builder()
        .setScanMode(if (lowLatency) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_LOW_POWER)
        .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
        .build()
    try {
        scanner.startScan(filters, settings, callback)
    } catch (failure: SecurityException) {
        throw TransportException(TransportFailure.PERMISSION, failure)
    }
    awaitClose { runCatching { scanner.stopScan(callback) } }
}

/**
 * Bounded foreground scan, used only by an initiator during its own sync opportunity, for the
 * role-reversal offer that echoes [token]. Emits (device, PSM). Stops when collection ends.
 */
internal fun offerScan(context: Context, token: ByteArray): Flow<Pair<BluetoothDevice, Int>> = callbackFlow {
    val scanner = try {
        context.applicationContext.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
    } catch (failure: SecurityException) {
        throw TransportException(TransportFailure.PERMISSION, failure)
    } ?: throw TransportException(TransportFailure.UNAVAILABLE)
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val psm = BleRendezvous.parseOffer(result.scanRecord?.getServiceData(BleRendezvous.SERVICE), token) ?: return
            trySend(result.device to psm)
        }
        override fun onScanFailed(errorCode: Int) {
            close(TransportException(TransportFailure.UNAVAILABLE, BleFailure("scan", errorCode)))
        }
    }
    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES).build()
    try {
        scanner.startScan(listOf(BleRendezvous.offerFilter(token)), settings, callback)
    } catch (failure: SecurityException) {
        throw TransportException(TransportFailure.PERMISSION, failure)
    }
    awaitClose { runCatching { scanner.stopScan(callback) } }
}

/** Platform callback code kept as a cause for classification. */
internal class BleFailure(val operation: String, val code: Int) : Exception("$operation failed: $code")
