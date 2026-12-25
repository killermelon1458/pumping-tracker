package app.pumping.scenario

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** The two paired replicas of a conflict scenario, made by the real engine from invented records. */
class ReviewStores : AutoCloseable {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val folder = File(System.getProperty("java.io.tmpdir"), "review-${System.nanoTime()}").apply { mkdirs() }
    private val opened = mutableListOf<PumpDatabase>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun store(name: String) = Repository(ConflictScenarios.peer(context, File(folder, "$name.db")).also { opened += it })
    fun settings(repo: Repository) = SettingsStore(context, repo.dao, PreferenceDataStoreFactory.create(scope = scope) { File(folder, "s${System.nanoTime()}.preferences_pb") })

    internal suspend fun scenario(set: ConflictScenarios.Set, zone: ZoneId = ZoneId.of("UTC")): Pair<Repository, Repository> {
        val n = opened.size
        val a = store("${set.id}-$n-a"); val b = store("${set.id}-$n-b")
        ConflictScenarios.prepare(set, a, b, settings(a), LocalDate.of(2026, 12, 18), zone)
        return a to b
    }

    /** Importing an older backup over changed ([delete] false) or deleted records, as Backup & restore does. */
    internal suspend fun backupReview(delete: Boolean): Repository {
        val a = store("backup-${System.nanoTime()}"); val b = store("peer-${System.nanoTime()}")
        ConflictScenarios.pair(a, b)
        val pump = Session("pump", 1_000_000, 2_200_000, 1_200, 130_000, notes = "before", created = 1_000_000, updated = 1_000_000)
        a.saveSession(pump, listOf(Allocation(75_000, "Fridge", 4)))
        val old = Backup(a, settings(a)).export()
        if (delete) a.deleteSession("pump") else a.saveSession(pump.copy(notes = "newer", volume = 140_000))
        ConflictScenarios.exchange(a, b)
        if (!delete) a.sync.compact(a.sync.checkpointCandidate().digest)
        Backup(a, settings(a)).import(old, sharedConfirmed = true, restoreDeleted = delete)
        return a
    }

    /** A saved pump and a formula, archived here after the backup was made, and a pump edited since. One review each. */
    internal suspend fun backupItems(): Repository {
        val a = store("items-${System.nanoTime()}"); val b = store("peer-${System.nanoTime()}")
        ConflictScenarios.pair(a, b)
        a.savePumpProfile(PumpProfile(id = "wearable", nickname = "Wearable", brand = "Example", model = "One")); a.saveFormula(FormulaProfile(id = "gentle", name = "Gentle"))
        val pump = Session("pump", 1_798_000_000_000, 1_798_001_200_000, 1_200, 130_000, created = 1, updated = 1)
        a.saveSession(pump)
        val old = Backup(a, settings(a)).export()
        a.archivePumpProfile("wearable", true); a.archiveFormula("gentle", true); a.saveSession(pump.copy(volume = 140_000))
        Backup(a, settings(a)).import(old, sharedConfirmed = true)
        return a
    }

    override fun close() { opened.forEach { it.close() }; scope.cancel(); folder.deleteRecursively() }
}
