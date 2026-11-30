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
data class SharedImportPreview(val newRecords:Int,val duplicates:Int,val conflicts:Int,val deleted:Int,val linked:Boolean,val reviewStamp:String)
internal suspend fun Repository.importPreview(incoming:List<SyncRow>):SharedImportPreview {
    val current=SyncRows.snapshot(db);val markers=dao.deletions();var fresh=0;var duplicate=0;var conflicts=0;var deleted=0
    incoming.forEach {r->
        val existing=current[r.token]
        val id=r.value?.let{JSONObject(it).optString("id")}
        if(id!=null && markers.any{it.id==id && markerTable(it.kind)==r.table})deleted++
        else if(existing==null)fresh++ else if(existing.value==r.value)duplicate++ else conflicts++
    }
    val state = sync.localState()
    val groups = db.syncDao().groups(state.dataset)
    val stamp = JSONArray().put(state.dataset).put(state.linked)
        .put(JSONArray(groups.map { it.digest }.sorted()))
        .put(JSONArray(incoming.sortedBy { it.token }.map { it.json() }))
    return SharedImportPreview(fresh, duplicate, conflicts, deleted, state.linked, syncHash(stableJson(stamp)))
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
