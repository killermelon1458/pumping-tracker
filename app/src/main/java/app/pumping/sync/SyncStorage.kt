package app.pumping.sync

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName="sync_local")
data class SyncLocal(@PrimaryKey val id:Int=1,val replica:String,val epoch:String,val dataset:String,val sequence:Long=0,val linked:Boolean=false)
@Entity(tableName="sync_groups",indices=[Index(value=["dataset","origin","sequence"],unique=true)])
data class SyncGroup(@PrimaryKey val id:String,val dataset:String,val origin:String,val sequence:Long,val context:String,val payload:String,val digest:String,val kind:String="mutation",val importEvent:String?=null)
@Entity(tableName="sync_receipts")
data class SyncReceipt(@PrimaryKey val id:String,val digest:String,val outcome:String)
@Entity(tableName="sync_dirty",primaryKeys=["tableName","rowKey"])
data class SyncDirty(val tableName:String,val rowKey:String)
@Entity(tableName="sync_conflicts")
data class SyncConflict(@PrimaryKey val id:String,val kind:String,val summary:String,val data:String,val bags:String="[]")
@Entity(tableName="sync_holds")
data class SyncHold(@PrimaryKey val bagId:String,val reason:String)
@Entity(tableName="sync_decisions")
data class SyncDecision(@PrimaryKey val id:String,val action:String,val suppressed:String="[]")
@Entity(tableName="sync_imports")
data class SyncImportEvent(@PrimaryKey val id:String,val format:String,val version:Int,val digest:String,val acceptedAt:Long,val shared:Boolean)
@Entity(tableName="sync_reviews")
data class SyncReview(@PrimaryKey val id:String,val snapshot:String)
@Entity(tableName="sync_aliases",primaryKeys=["tableName","oldId"])
data class SyncAlias(val tableName:String,val oldId:String,val survivorId:String)
@Entity(tableName="sync_corrections")
data class SyncCorrection(@PrimaryKey val id:String,val originalMovement:String,val correctionMovement:String,val replacementMovement:String?,val oldAmount:Long,val newAmount:Long,val reason:String,val created:Long)
@Entity(tableName="shared_journey")
data class SharedJourney(@PrimaryKey val id:String="journey",val name:String="",val start:String="",val end:String="")

// Keep each projected cursor row below Android's cursor window, including on API 26.
private const val PAYLOAD_SLICE = 65_536
private const val GROUP_COLUMNS =
    "id,dataset,origin,sequence,context,digest,kind,importEvent,length(payload) AS payloadLength," +
        "CASE WHEN length(payload)<=65536 THEN payload ELSE '' END AS payload"

data class SyncGroupHeader(@Embedded val value: SyncGroup, val payloadLength: Int)
data class SyncSpan(val origin: String, val startSequence: Long, val endSequence: Long, val spanCount: Long)
/** Journal origins are 73 characters, or 117 for an import written before followup 22. */
internal const val MAX_ORIGIN_LENGTH = 128
data class SyncWriter(val origin: String, val kind: String)
data class SyncRoot(val digest: String, val context: String)

@Dao interface SyncDao {
    @Query("SELECT * FROM sync_local WHERE id=1") suspend fun local():SyncLocal?
    @Query("SELECT * FROM sync_local WHERE id=1") fun watchLocal(): Flow<SyncLocal?>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun local(value:SyncLocal)
    @Query("""
        SELECT g.origin, min(g.sequence) AS startSequence, max(g.sequence) AS endSequence, count(*) AS spanCount
        FROM sync_groups g WHERE g.dataset=:dataset AND g.sequence>0
        GROUP BY g.origin
    """)
    suspend fun receivedSpans(dataset: String): List<SyncSpan>
    @Query("""
        SELECT g.sequence FROM sync_groups g
        WHERE g.dataset=:dataset AND g.origin=:origin AND g.sequence>:floor
        ORDER BY g.sequence
    """)
    suspend fun receivedSequences(dataset: String, origin: String, floor: Long): List<Long>
    /** What the changes that still wait for something build on. Empty for a change that was stored but not looked at yet. */
    @Query("""
        SELECT DISTINCT CASE WHEN r.outcome IS NULL THEN '' ELSE g.context END
        FROM sync_groups g LEFT JOIN sync_receipts r ON r.id=g.id
        WHERE g.dataset=:dataset AND (r.outcome IS NULL OR r.outcome='pending-dependency')
    """)
    suspend fun waitingContexts(dataset: String): List<String>
    @Query("SELECT digest FROM sync_groups WHERE dataset=:dataset AND origin=:origin AND sequence=:sequence")
    suspend fun digestAt(dataset: String, origin: String, sequence: Long): String?
    @Query("SELECT digest,context FROM sync_groups WHERE dataset=:dataset AND origin='checkpoint' AND sequence=0")
    suspend fun progressRoot(dataset: String): SyncRoot?
    @Query("SELECT " + GROUP_COLUMNS + " FROM sync_groups WHERE dataset=:dataset ORDER BY origin,sequence")
    suspend fun groupHeaders(dataset: String): List<SyncGroupHeader>
    suspend fun groups(dataset: String): List<SyncGroup> = groupHeaders(dataset).map { loadGroup(it) }
    @Query("SELECT EXISTS(SELECT 1 FROM sync_groups WHERE dataset=:dataset AND origin=:origin AND sequence=:sequence)")
    suspend fun hasSequence(dataset:String,origin:String,sequence:Long):Boolean
    @Query("SELECT EXISTS(SELECT 1 FROM sync_groups AS g LEFT JOIN sync_receipts AS r ON g.id=r.id WHERE g.dataset=:dataset AND (r.outcome IS NULL OR r.outcome!='applied'))")
    suspend fun hasUnappliedGroups(dataset:String):Boolean
    @Query("SELECT " + GROUP_COLUMNS + " FROM sync_groups WHERE dataset=:dataset AND origin='checkpoint' AND sequence=0")
    suspend fun checkpointHeader(dataset: String): SyncGroupHeader?
    suspend fun checkpoint(dataset: String): SyncGroup? = checkpointHeader(dataset)?.let { loadGroup(it) }
    /** Which devices wrote groups containing [text] (a row's encoded key). Read-only, for review labels. */
    @Query("SELECT DISTINCT origin,kind FROM sync_groups WHERE dataset=:dataset AND instr(payload,:text)>0")
    suspend fun writers(dataset: String, text: String): List<SyncWriter>
    @Query("DELETE FROM sync_groups WHERE dataset=:dataset") suspend fun clearGroups(dataset:String)
    @Insert suspend fun group(value:SyncGroup)
    @Query("SELECT " + GROUP_COLUMNS + " FROM sync_groups WHERE id=:id")
    suspend fun groupHeader(id: String): SyncGroupHeader?
    @Query("SELECT substr(payload,:position,:length) FROM sync_groups WHERE id=:id")
    suspend fun payloadSlice(id: String, position: Long, length: Int): String?
    suspend fun group(id: String): SyncGroup? = groupHeader(id)?.let { loadGroup(it) }

    private suspend fun loadGroup(header: SyncGroupHeader): SyncGroup {
        if (header.payloadLength <= PAYLOAD_SLICE) return header.value
        val payload = buildString {
            var position = 1L
            while (position <= header.payloadLength) {
                // SQLite counts Unicode code points. It never splits a supplementary character.
                append(requireNotNull(payloadSlice(header.value.id, position, PAYLOAD_SLICE)))
                position += PAYLOAD_SLICE
            }
        }
        return header.value.copy(payload = payload)
    }
    @Query("SELECT * FROM sync_receipts WHERE id=:id") suspend fun receipt(id:String):SyncReceipt?
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun receipt(value:SyncReceipt)
    @Query("SELECT * FROM sync_dirty") suspend fun dirty():List<SyncDirty>
    @Query("DELETE FROM sync_dirty") suspend fun clearDirty()
    @Query("SELECT EXISTS(SELECT 1 FROM sync_conflicts)") suspend fun hasConflicts():Boolean
    @Query("SELECT * FROM sync_conflicts ORDER BY kind,id") fun conflicts():Flow<List<SyncConflict>>
    @Query("SELECT * FROM sync_conflicts ORDER BY kind,id") suspend fun allConflicts():List<SyncConflict>
    @Query("SELECT * FROM sync_conflicts WHERE id=:id") suspend fun conflict(id:String):SyncConflict?
    @Query("DELETE FROM sync_conflicts") suspend fun clearConflicts()
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun conflict(value:SyncConflict)
    @Query("DELETE FROM sync_holds") suspend fun clearHolds()
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun hold(value:SyncHold)
    @Query("SELECT EXISTS(SELECT 1 FROM sync_holds WHERE bagId=:id)") suspend fun held(id:String):Boolean
    @Query("SELECT * FROM shared_journey WHERE id='journey'") fun journey():Flow<SharedJourney?>
    @Query("SELECT * FROM shared_journey WHERE id='journey'") suspend fun currentJourney():SharedJourney?
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun journey(value:SharedJourney)
    @Query("SELECT * FROM sync_aliases") suspend fun aliases():List<SyncAlias>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun alias(value:SyncAlias)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun decision(value:SyncDecision)
    @Query("SELECT * FROM sync_decisions") suspend fun decisions():List<SyncDecision>
    @Query("SELECT * FROM sync_reviews") suspend fun reviews():List<SyncReview>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun review(value:SyncReview)
    @Query("SELECT * FROM sync_corrections") suspend fun corrections():List<SyncCorrection>
    @Insert suspend fun correction(value:SyncCorrection)
    @Query("SELECT * FROM sync_imports WHERE id=:id") suspend fun importEvent(id:String):SyncImportEvent?
    @Query("SELECT * FROM sync_imports") suspend fun imports():List<SyncImportEvent>
    @Insert suspend fun importEvent(value:SyncImportEvent)
}

/** Dirty-key triggers require no JSON1 extension and include SQLite FK cascades. */
val MIGRATION_8_9=object:Migration(8,9) {
    override fun migrate(db:SupportSQLiteDatabase) {
        db.execSQL("DROP INDEX IF EXISTS index_bags_number")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_bags_number ON bags(number)")
        db.execSQL("ALTER TABLE bags ADD COLUMN originId TEXT NOT NULL DEFAULT ''")
        db.execSQL("DROP INDEX IF EXISTS index_pump_profiles_nickname")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_pump_profiles_nickname ON pump_profiles(nickname)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_local (id INTEGER NOT NULL PRIMARY KEY,replica TEXT NOT NULL,epoch TEXT NOT NULL,dataset TEXT NOT NULL,sequence INTEGER NOT NULL,linked INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_groups (id TEXT NOT NULL PRIMARY KEY,dataset TEXT NOT NULL,origin TEXT NOT NULL,sequence INTEGER NOT NULL,context TEXT NOT NULL,payload TEXT NOT NULL,digest TEXT NOT NULL,kind TEXT NOT NULL,importEvent TEXT)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_sync_groups_dataset_origin_sequence ON sync_groups(dataset,origin,sequence)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_receipts (id TEXT NOT NULL PRIMARY KEY,digest TEXT NOT NULL,outcome TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_dirty (tableName TEXT NOT NULL,rowKey TEXT NOT NULL,PRIMARY KEY(tableName,rowKey))")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_conflicts (id TEXT NOT NULL PRIMARY KEY,kind TEXT NOT NULL,summary TEXT NOT NULL,data TEXT NOT NULL,bags TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_holds (bagId TEXT NOT NULL PRIMARY KEY,reason TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_decisions (id TEXT NOT NULL PRIMARY KEY,action TEXT NOT NULL,suppressed TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_imports (id TEXT NOT NULL PRIMARY KEY,format TEXT NOT NULL,version INTEGER NOT NULL,digest TEXT NOT NULL,acceptedAt INTEGER NOT NULL,shared INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_reviews (id TEXT NOT NULL PRIMARY KEY,snapshot TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_aliases (tableName TEXT NOT NULL,oldId TEXT NOT NULL,survivorId TEXT NOT NULL,PRIMARY KEY(tableName,oldId))")
        db.execSQL("CREATE TABLE IF NOT EXISTS shared_journey (id TEXT NOT NULL PRIMARY KEY,name TEXT NOT NULL,start TEXT NOT NULL,end TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_corrections (id TEXT NOT NULL PRIMARY KEY,originalMovement TEXT NOT NULL,correctionMovement TEXT NOT NULL,replacementMovement TEXT,oldAmount INTEGER NOT NULL,newAmount INTEGER NOT NULL,reason TEXT NOT NULL,created INTEGER NOT NULL)")
        installSyncTriggers(db)
    }
}

fun installSyncTriggers(db:SupportSQLiteDatabase) {
    SyncRows.tables.forEach { (table,keys) ->
        listOf("INSERT" to "NEW","UPDATE" to "NEW","DELETE" to "OLD").forEach { (action,source) ->
            val expression=keys.joinToString(" || ':' || "){"hex($source.`$it`)"}
            db.execSQL("CREATE TRIGGER IF NOT EXISTS sync_${table}_${action.lowercase()} AFTER $action ON `$table` BEGIN INSERT INTO sync_dirty(tableName,rowKey) SELECT '$table',$expression WHERE NOT EXISTS (SELECT 1 FROM sync_dirty WHERE tableName='$table' AND rowKey=($expression)); END")
        }
    }
}
