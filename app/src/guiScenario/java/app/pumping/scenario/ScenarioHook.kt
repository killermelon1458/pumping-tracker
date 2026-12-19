package app.pumping.scenario

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Build
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.pumping.ScenarioStores
import java.io.File

/**
 * Synthetic owner testing scenarios (followup 18, docs/gui/SYNTHETIC_SCENARIOS.md), in the GUI debug identity only.
 *
 * The scenario screens run in a separate `:scenario` process. That process selects the scenario's own stores before
 * anything opens a store; the normal process never does, so its records, settings, synchronization identity, keys,
 * grant and journal are never opened by scenario code.
 */
internal const val scenariosAvailable: Boolean = true

internal fun openScenarioStores(app: Application): ScenarioStores? {
    if (!processName(app).endsWith(ScenarioFiles.PROCESS_SUFFIX)) return null
    val id = ScenarioFiles.active(app) ?: ScenarioFiles.NONE
    val folder = ScenarioFiles.folder(app, id).apply { mkdirs() }
    val settings = PreferenceDataStoreFactory.create(produceFile = { File(folder, ScenarioFiles.SETTINGS) })
    return ScenarioStores(id, folder, ScenarioContext(app, folder, id), File(folder, ScenarioFiles.DATABASE), settings)
}

private fun processName(app: Application): String =
    if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
    else runCatching { File("/proc/self/cmdline").readText().substringBefore('\u0000').trim() }.getOrDefault("")

/** Folder layout shared by the chooser (normal process) and the scenario process. */
internal object ScenarioFiles {
    const val PROCESS_SUFFIX = ":scenario"
    const val NONE = "none"
    const val DATABASE = "tracking.db"
    const val PEER_DATABASE = "peer.db"
    const val SETTINGS = "settings.preferences_pb"
    const val READY = "ready.json"
    private val ID = Regex("[a-z0-9][a-z0-9-]{0,40}")

    fun valid(id: String) = ID.matches(id)
    fun root(context: Context) = File(context.noBackupFilesDir, "scenarios")
    fun folder(context: Context, id: String): File {
        require(valid(id)) { "Invalid scenario ID" }
        return File(root(context), id)
    }
    fun active(context: Context): String? =
        File(root(context), "active").takeIf { it.isFile }?.readText()?.trim()?.takeIf(::valid)

    /** Written only while no scenario process runs (the chooser stops it first). */
    fun select(context: Context, id: String) {
        require(valid(id))
        val root = root(context).apply { mkdirs() }
        val partial = File(root, "active.partial")
        partial.writeText(id)
        check(partial.renameTo(File(root, "active")))
    }

    /**
     * Selects [id] for the next scenario process, which must not be running. An interrupted or failed preparation
     * leaves records without the ready marker, so such a folder starts afresh, like an explicit [reset].
     */
    fun choose(context: Context, id: String, reset: Boolean) {
        if (reset || !ready(context, id)) reset(context, id)
        select(context, id)
    }

    fun ready(context: Context, id: String) = File(folder(context, id), READY).isFile
    fun prefsPrefix(id: String) = "scenario-$id-"

    /** Deletes only this scenario's folder and its prefixed preference files. */
    fun reset(context: Context, id: String) {
        folder(context, id).deleteRecursively()
        File(context.applicationInfo.dataDir, "shared_prefs").listFiles()
            ?.filter { it.name.startsWith(prefsPrefix(id)) }?.forEach { it.delete() }
    }
}

/**
 * Redirects the file and shared-preference APIs used by local observability (its preferences and journals) into the
 * scenario folder. Database and settings files are passed explicitly; nothing reaches the ordinary locations.
 */
internal class ScenarioContext(base: Context, private val folder: File, private val id: String) : ContextWrapper(base) {
    private fun dir(name: String) = File(folder, name).apply { mkdirs() }
    override fun getNoBackupFilesDir(): File = dir("nobackup")
    override fun getFilesDir(): File = dir("files")
    override fun getCacheDir(): File = dir("cache")
    override fun getDatabasePath(name: String): File = File(dir("databases"), name)
    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
        super.getSharedPreferences(ScenarioFiles.prefsPrefix(id) + name, mode)
}
