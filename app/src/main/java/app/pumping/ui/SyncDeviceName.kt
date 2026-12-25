package app.pumping.ui

import android.content.Context
import app.pumping.BuildConfig
import kotlinx.coroutines.flow.Flow

/**
 * The synchronization device name (followup 17 CP2): the one existing setting, read and written through the
 * synchronization runtime's own handler, so Profile and Settings → Synchronization show and edit the same value with
 * the same validation. It exists only in builds that include the synchronization runtime. Reading it, or saving a new
 * name, never changes the synchronization identity, registers anything or enables synchronization.
 */
interface SyncDeviceNameSource {
    /** The saved name ("" when none was set). */
    val name: Flow<String>
    val current: String
    /** The paired device's received name, for labels only; null when none was received or nothing is paired. */
    val pairedName: Flow<String?> get() = kotlinx.coroutines.flow.flowOf(null)
    /** The runtime's own validation (trim, 48 characters, no control characters). */
    fun clean(raw: String): String
    suspend fun save(name: String)
    /** Saves a pending name even while the screen is closing. */
    fun saveDetached(name: String)
}

/** The runtime-backed source, or null in builds without the synchronization runtime. */
fun syncDeviceNameSource(context: Context): SyncDeviceNameSource? = if (!BuildConfig.TRACKING_SYNC || app.pumping.isScenarioProcess(context)) null else runCatching {
    Class.forName("app.pumping.sync.preview.SyncDeviceNameBridge")
        .getMethod("create", Context::class.java).invoke(null, context.applicationContext) as SyncDeviceNameSource
}.getOrNull()
