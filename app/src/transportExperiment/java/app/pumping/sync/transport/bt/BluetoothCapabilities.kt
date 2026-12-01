package app.pumping.sync.transport.bt

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.pumping.sync.transport.TransportFailure

/**
 * Runtime capability snapshot. Reports platform flags only, with no adapter address, name or bonded
 * devices. Reading the flags does not start any radio activity.
 */
internal data class BluetoothCapabilities(
    val api: Int,
    val classic: Boolean,
    val le: Boolean,
    val enabled: Boolean,
    val l2capApi: Boolean,
    val le2mPhy: Boolean?,
    val leCodedPhy: Boolean?,
    val extendedAdvertising: Boolean?,
    val multipleAdvertisement: Boolean?,
    val offloadedFiltering: Boolean?,
    val maxAdvertisingDataLength: Int?,
    val missingPermissions: List<String>,
) {
    /** Compact single-line report for fixtures and the Lab. */
    fun report(): String = listOf(
        "api=$api", "classic=$classic", "le=$le", "enabled=$enabled", "l2capApi=$l2capApi",
        "le2M=$le2mPhy", "leCoded=$leCodedPhy", "extAdv=$extendedAdvertising",
        "multiAdv=$multipleAdvertisement", "offloadFilter=$offloadedFiltering",
        "maxAdvData=$maxAdvertisingDataLength",
        "missing=" + missingPermissions.joinToString("|") { it.substringAfterLast('.') }.ifEmpty { "none" },
    ).joinToString(" ")

    /** Why a BLE L2CAP route cannot be offered, or null when it can be attempted. */
    fun l2capBlocker(): TransportFailure? = when {
        !le || !l2capApi -> TransportFailure.UNAVAILABLE
        missingPermissions.isNotEmpty() -> TransportFailure.PERMISSION
        !enabled -> TransportFailure.UNAVAILABLE
        else -> null
    }

    companion object {
        fun requiredPermissions(): List<String> = if (Build.VERSION.SDK_INT >= 31) listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

        fun probe(context: Context): BluetoothCapabilities {
            val app = context.applicationContext
            val pm = app.packageManager
            val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter
            val missing = requiredPermissions().filter {
                ContextCompat.checkSelfPermission(app, it) != PackageManager.PERMISSION_GRANTED
            }
            // isEnabled and the LE feature getters need no runtime permission.
            val on = runCatching { adapter?.isEnabled == true }.getOrDefault(false)
            fun <T> flag(read: (BluetoothAdapter) -> T): T? =
                if (adapter == null || !on) null else runCatching { read(adapter) }.getOrNull()
            return BluetoothCapabilities(
                api = Build.VERSION.SDK_INT,
                classic = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH),
                le = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE),
                enabled = on,
                l2capApi = Build.VERSION.SDK_INT >= 29,
                le2mPhy = flag { it.isLe2MPhySupported },
                leCodedPhy = flag { it.isLeCodedPhySupported },
                extendedAdvertising = flag { it.isLeExtendedAdvertisingSupported },
                multipleAdvertisement = flag { it.isMultipleAdvertisementSupported },
                offloadedFiltering = flag { it.isOffloadedFilteringSupported },
                maxAdvertisingDataLength = flag { it.leMaximumAdvertisingDataLength },
                missingPermissions = missing,
            )
        }
    }
}
