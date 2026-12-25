package app.pumping.sync.preview

import android.content.Context
import app.pumping.ui.SyncDeviceNameSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Gives Profile the synchronization device name through the runtime's existing handlers (followup 17 CP2). Loaded by
 * name from the main source set, which cannot reference the runtime directly. Same value, same validation
 * ([cleanDeviceName]) and the same writes as the Synchronization screen; no identity or registration change.
 */
object SyncDeviceNameBridge {
    @JvmStatic
    fun create(context: Context): SyncDeviceNameSource {
        val runtime = TrackingSyncRuntime.get(context)
        return object : SyncDeviceNameSource {
            override val name: Flow<String> = runtime.options.map { it.deviceName }.distinctUntilChanged()
            override val current: String get() = runtime.options.value.deviceName
            override val pairedName: Flow<String?> = runtime.pairedName
            override fun clean(raw: String) = cleanDeviceName(raw)
            override suspend fun save(name: String) = runtime.nameDevice(name)
            override fun saveDetached(name: String) = runtime.nameDeviceDetached(name)
        }
    }
}
