package app.pumping

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import app.pumping.sync.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject

/** Real stores on disk, paired by the real join paths, exchanging through the real engine. Invented records only. */
internal class PairedStores : AutoCloseable {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val folder = File(System.getProperty("java.io.tmpdir"), "paired-${System.nanoTime()}").apply { mkdirs() }
    private val opened = mutableListOf<PumpDatabase>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun store(file: File = File(folder, "${opened.size}.db")): Repository = Repository(
        Room.databaseBuilder(context, PumpDatabase::class.java, file.absolutePath)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).allowMainThreadQueries()
            .addCallback(object : RoomDatabase.Callback() { override fun onCreate(db: SupportSQLiteDatabase) = installSyncTriggers(db) })
            .build().also { opened += it })

    /** What every version up to 1.6.41 wrote: one group for the whole file, unaware of anything else. */
    suspend fun earlierImport(r: Repository, text: String) {
        val rows = withParsedBackup(settings(r)) { temp -> Backup(temp, settings(r)).importRecords(text); SyncRows.snapshot(temp.db).values.toList() }
        val now = SyncRows.snapshot(r.db); val local = r.sync.localState(); val event = SyncImportEvent(newId(), "native", 7, "x", 1, true)
        val eventRow = SyncRow("sync_imports", SyncRows.key("sync_imports", event.id), stableJson(JSONObject().put("id", event.id).put("format", "native").put("version", 7).put("digest", "x").put("acceptedAt", 1).put("shared", 1)))
        val group = SyncGroup(event.id, local.dataset, "${local.replica}/${local.epoch}/import/${event.id}", 1, "{}",
            stableJson(JSONArray((rows.filter { now[it.token]?.value != it.value } + eventRow).map { it.json() })), "", "import", event.id)
        val digest = syncHash(stableJson(JSONObject().put("id", group.id).put("dataset", group.dataset).put("origin", group.origin).put("sequence", 1L).put("context", JSONObject())
            .put("payload", JSONArray(group.payload)).put("kind", "import").put("importEvent", event.id)))
        r.db.syncDao().group(group.copy(digest = digest)); r.sync.audit()
    }

    fun settings(repo: Repository) = SettingsStore(context, repo.dao,
        PreferenceDataStoreFactory.create(scope = scope) { File(folder, "s${System.nanoTime()}.preferences_pb") })

    fun backup(repo: Repository) = Backup(repo, settings(repo))

    /** Pair by Merge: both histories, no checkpoint. */
    suspend fun merge(a: Repository, b: Repository) {
        val dataset = UUID.randomUUID().toString()
        for (r in listOf(a, b)) r.sync.adoptReviewedMerge(dataset, r.sync.joinManifest().stamp)
        exchange(a, b)
    }

    /** Pair by Replace: [b] receives [a]'s history as a checkpoint. */
    suspend fun share(a: Repository, b: Repository) {
        val dataset = UUID.randomUUID().toString()
        val source = a.sync.joinManifest(); val recipient = b.sync.joinManifest()
        val checkpoint = a.sync.startReviewedReplacement(dataset, source)
        b.sync.installReviewedReplacement(checkpoint, dataset, recipient, source)
    }

    suspend fun exchange(a: Repository, b: Repository) = repeat(2) {
        a.sync.groups().filter { it.kind != "checkpoint" }.reversed().forEach { b.sync.receive(it) }
        b.sync.groups().filter { it.kind != "checkpoint" }.reversed().forEach { a.sync.receive(it) }
    }

    override fun close() { opened.forEach { it.close() }; scope.cancel(); folder.deleteRecursively() }
}

private val recordTables = setOf("pump_profiles", "formula_profiles", "sessions", "bags", "movements", "feedings",
    "feeding_withdrawals", "session_phases", "legacy_records", "shared_journey")

/** What a person's records are now, by identity: table/id -> stored value. */
internal fun records(repo: Repository): Map<String, String> = SyncRows.snapshot(repo.db).values.filter { it.table in recordTables }
    .associate { "${it.table}/${SyncRows.clauses(it.table, it.key).second.joinToString(":")}" to requireNotNull(it.value) }

/**
 * Where every record this store ever held is now: present, hidden (only in held journal groups), suppressed (only in groups a
 * resolution set aside), deleted, or erased (nowhere).
 */
internal suspend fun whereabouts(repo: Repository, known: Set<String>): Map<String, String> {
    val present = records(repo).keys
    val dao = repo.db.syncDao()
    val suppressed = dao.decisions().flatMap { JSONArray(it.suppressed).let { a -> (0 until a.length()).map(a::getString) } }.toSet()
    val states = mutableMapOf<String, MutableSet<String>>()
    for (g in repo.sync.groups()) {
        val rows = if (g.kind == "checkpoint") JSONObject(g.payload).getJSONArray("rows") else JSONArray(g.payload)
        val outcome = if (g.id in suppressed) "suppressed" else if (dao.receipt(g.id)?.outcome == "applied") "applied" else "hidden"
        for (i in 0 until rows.length()) {
            val r = SyncRow.from(rows.getJSONObject(i))
            if (r.table in recordTables) states.getOrPut("${r.table}/${SyncRows.clauses(r.table, r.key).second.joinToString(":")}") { mutableSetOf() } += if (r.value == null) "deleted" else outcome
        }
    }
    return known.associateWith { t ->
        val s = states[t].orEmpty()
        when { t in present -> "present"; "deleted" in s -> "deleted"; "hidden" in s -> "hidden"; "suppressed" in s -> "suppressed"
            s.isNotEmpty() -> "in journal only"; else -> "erased" }
    }
}

internal suspend fun reviews(repo: Repository) = repo.db.syncDao().allConflicts()
internal fun SyncConflict.groups(): List<String> = JSONObject(data).optJSONArray("groups")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
