package app.pumping.sync

import androidx.room.Room
import app.pumping.data.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

val businessSyncTables=setOf("shared_journey","sync_aliases","sync_imports","sync_reviews","sync_decisions","sync_corrections")
suspend fun Repository.syncBusinessSnapshot():JSONArray {
    val rows=businessSyncTables.flatMap{SyncRows.read(db,it)}.associateBy{it.token}.toMutableMap()
    db.syncDao().allConflicts().forEach { conflict ->
        val data = JSONObject(conflict.data)
        val groups = data.optJSONArray("groups") ?: JSONArray()
        val alternatives = data.optJSONObject("restoredAlternatives") ?: JSONObject()
        for (index in 0 until groups.length()) {
            val id = groups.getString(index)
            db.syncDao().group(id)?.let { alternatives.put(id, JSONArray(it.payload)) }
        }
        if (alternatives.length() > 0) data.put("restoredAlternatives", alternatives)
        val snapshot = conflictJson(conflict.copy(data = stableJson(data)))
        val value = JSONObject().put("id", conflict.id).put("snapshot", stableJson(snapshot))
        val row = SyncRow("sync_reviews", SyncRows.key("sync_reviews", conflict.id), stableJson(value))
        rows[row.token] = row
    }
    return JSONArray(rows.values.sortedBy{it.token}.map{it.json()})
}
internal suspend fun Repository.restoreSyncBusiness(root:JSONObject) {
    val array=root.getJSONArray("sync_business");require(array.length()<=100000)
    for(i in 0 until array.length()) {
        val row=SyncRow.from(array.getJSONObject(i));require(row.table in businessSyncTables && row.value!=null){"Unsupported shared backup metadata"}
        val old=SyncRows.read(db,row.table,row.key).singleOrNull();require(old==null || old.value==row.value){"Shared backup metadata conflicts"}
        SyncRows.write(db,row)
    }
}
/** Bags whose recorded stock may be inconsistent because its inventory review is open; every such bag has one. */
internal fun inventoryReviewBags(reviews: List<SyncConflict>): Set<String> = reviews.filter { it.kind == "INVENTORY" }
    .flatMap { c -> JSONArray(c.bags).let { a -> (0 until a.length()).map(a::getString) } }.toSet()

/**
 * Linked bags may exceed a pump's output only while the review of exactly these records is open, as two devices can store
 * the same milk before they synchronize. [open] holds the open reviews; any other over-allocation rejects the import.
 */
internal suspend fun Repository.requireReviewedAllocations(open: List<SyncConflict>) {
    val sessions = dao.allSessions().sortedBy { it.id }
    val bags = dao.allBags().sortedBy { it.id }
    val linked = bags.filter { it.sourceSession != null }.groupBy { it.sourceSession }
    if (sessions.none { s -> linked[s.id].orEmpty().sumOf { it.initial } > s.volume }) return
    val decided = db.syncDao().decisions().map { it.id }.toSet()
    val reviewed = open.filter { it.kind == "ALLOCATION" && it.id !in decided }.map { it.id }.toSet()
    require(SemanticConflicts.allocations(sessions, bags, SyncRows.snapshot(db)).all { it.id in reviewed }) {
        "Allocations exceed output"
    }
}
/** The records changed after the preview, so its numbers no longer hold. Nothing was imported. */
class ImportChanged : IllegalArgumentException("Shared history changed after review. Reopen the backup and review the updated preview.")
data class SharedImportPreview(val newRecords:Int,val duplicates:Int,val conflicts:Int,val deleted:Int,val linked:Boolean,val reviewStamp:String)
internal suspend fun Repository.importPreview(incoming:List<SyncRow>):SharedImportPreview {
    val plan = sync.planImport(incoming)
    fun count(state: ImportState) = plan.states.values.count { it == state }
    val state = sync.localState()
    val groups = db.syncDao().groups(state.dataset)
    val stamp = JSONArray().put(state.dataset).put(state.linked)
        .put(JSONArray(groups.map { it.digest }.sorted()))
        .put(JSONArray(incoming.sortedBy { it.token }.map { it.json() }))
    return SharedImportPreview(count(ImportState.NEW), count(ImportState.SAME) + count(ImportState.HELD), plan.competing.size,
        count(ImportState.DELETED), state.linked, syncHash(stableJson(stamp)))
}
internal fun markerTable(kind:String)=when(kind){"session"->"sessions";"bag"->"bags";"movement"->"movements";"feeding"->"feedings";"formula"->"formula_profiles";"feeding-withdrawal"->"feeding_withdrawals";else->null}

/** Parsers are reused in an isolated Room database; no backup preferences are applied there. */
internal suspend fun <T> withParsedBackup(settings:SettingsStore,parser:suspend(Repository)->T):T {
    val temporary=Room.inMemoryDatabaseBuilder(settings.context.applicationContext,PumpDatabase::class.java).build()
    try {return parser(Repository(temporary,journalEnabled=false))} finally {temporary.close()}
}
internal suspend fun Backup.performImport(
    repo:Repository,settings:SettingsStore,text:String,applySettings:Boolean,replace:Boolean,confirmed:Boolean,
    eventId:String,sharedConfirmed:Boolean,separate:Boolean,restoreDeleted:Boolean,reviewStamp:String?,
) {
    val root=LegacyFormat.parseJson(text);val version=LegacyFormat.integer(root.get("version"),1,7)
    val event=SyncImportEvent(eventId,"native",version,syncHash(text),System.currentTimeMillis(),repo.sync.localState().linked)
    require(!event.shared || sharedConfirmed){"Review and approve importing these changes into shared history"}
    if(event.shared && replace)require(separate){"Replace requires explicitly separating this dataset"}
    if(event.shared && !replace) {
        val rows=withParsedBackup(settings) {temp->Backup(temp,settings).importRecords(text);SyncRows.snapshot(temp.db).values.toList()}
        repo.sync.acceptImport(event,rows,restoreDeleted,reviewStamp)
        // Unit/theme preferences stay device-local even when shared records enter the engine.
        if(applySettings)repo.mutate {root.optJSONObject("preferences_snapshot")?.let {p->validateLegacyPreferences(p);repo.dao.putLegacyPreferences(LegacyPreferences(token=newId(),json=mergeLegacyPreferences(settings.settings.first(),p).toString()))}}
    } else repo.mutate("import",event.id) {
        repo.db.syncDao().importEvent(event.id)?.let{require(it.digest==event.digest);return@mutate}
        if(event.shared && separate)repo.sync.separateDataset()
        importRecords(text,applySettings,replace,confirmed)
        repo.db.syncDao().importEvent(event)
    }
}
