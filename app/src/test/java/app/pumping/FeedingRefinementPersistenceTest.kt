package app.pumping

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import app.pumping.data.*
import app.pumping.domain.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[26,35],application=PumpingApp::class)
class FeedingRefinementPersistenceTest {
    private val context get()=ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db:PumpDatabase;private lateinit var repo:Repository
    @Before fun setup(){db=Room.inMemoryDatabaseBuilder(context,PumpDatabase::class.java).allowMainThreadQueries().build();repo=Repository(db)}
    @After fun close(){db.close()}
    private fun backup(r:Repository)=Backup(r,SettingsStore(context,r.dao))
    @Test fun allNursingCombinationsRoundTripV6AndMergeOnlyOnce()=runBlocking {
        val p=FormulaProfile(name="Synthetic retained formula");repo.saveFormula(p)
        for(mask in 0..7)for(measured in listOf<Long?>(null,0,12345)) {
            val s=FeedingSelection(mask and 1!=0,mask and 2!=0,mask and 4!=0)
            if(!s.nursing && measured!=null)continue
            val f=Feeding(start=1000,total=if(s.nursingOnly)0 else 30000,source=s.source,
                breastMilk=if(s.source==FeedingSource.MIXED)10000 else null,formula=if(s.source==FeedingSource.MIXED)20000 else null,
                formulaProfileId=if(s.formula)p.id else null,breastfeeding=s.nursing,breastfeedingVolume=measured)
            repo.saveFeeding(f)
        }
        repo.archiveFormula(p.id,true);val text=backup(repo).export();assertEquals(7, JSONObject(text).getInt("version"))
        val target=Room.inMemoryDatabaseBuilder(context,PumpDatabase::class.java).allowMainThreadQueries().build()
        try{val r=Repository(target);repeat(2){backup(r).import(text)};assertEquals(repo.feeding.allFeedings(),r.feeding.allFeedings());assertEquals(repo.feeding.allFormulas(),r.feeding.allFormulas())}finally{target.close()}
    }
    @Test fun oldV5SourcesAndZeroAmountsAreNotReinterpreted()=runBlocking {
        for(source in FeedingSource.entries)repo.feeding.insertFeeding(Feeding(start=1000,total=if(source==FeedingSource.MIXED)30000 else 0,source=source,breastMilk=if(source==FeedingSource.MIXED)10000 else null,formula=if(source==FeedingSource.MIXED)20000 else null))
        val old=JSONObject(backup(repo).export()).asHistoricalBackup(5);val fs=old.getJSONArray("feedings");for(i in 0 until fs.length()){fs.getJSONObject(i).remove("breastfeeding");fs.getJSONObject(i).remove("breastfeedingVolume")}
        val rows=repo.feeding.allFeedings();db.clearAllTables();repeat(2){backup(repo).import(old.toString())};assertEquals(rows,repo.feeding.allFeedings());assertTrue(repo.feeding.allFeedings().none{it.breastfeeding})
        assertTrue(runCatching{repo.saveFeeding(Feeding(start=2000,total=0))}.isFailure)
        repo.saveFeeding(repo.feeding.allFeedings().first{it.source==FeedingSource.UNKNOWN}.copy(notes="Synthetic preserved zero"));Unit
    }
    @Test fun nursingDoesNotCreateStockOrPumpLinksAndDeletionStaysDeleted()=runBlocking {
        val f=repo.saveFeeding(Feeding(start=1000,total=0,breastfeeding=true));val text=backup(repo).export();assertTrue(repo.dao.allSessions().isEmpty());assertTrue(repo.dao.allMovements().isEmpty());repo.deleteFeeding(f.id);backup(repo).import(text);assertTrue(repo.feeding.allFeedings().isEmpty())
    }
    @Test fun endPreferenceIsDeviceLocalAndOldLayoutsRetainStableIds()=runBlocking {
        val store=SettingsStore(context,repo.dao);store.bool("feedingRecordEnd",true);assertTrue(SettingsStore(context,repo.dao).settings.first().feedingRecordEnd)
        assertFalse(JSONObject(backup(repo).export()).getJSONObject("preferences_snapshot").has("feedingRecordEnd"))
        val saved="1|source,details,notes,formula,stash,reminder|notes,formula";val a=EditorArrangement.decode(EditorKind.FEEDING,saved);assertEquals(listOf("source","details","notes","formula","stash","reminder"),a.order);assertEquals(setOf("notes","formula"),a.hidden);assertEquals("Time",EditorKind.FEEDING.sections[0].title);assertEquals("Consumed",EditorKind.FEEDING.sections[1].title)
    }
    @Test fun migration7To8PreservesAllOldColumnsAndRelationships()=runBlocking {
        val formula=FormulaProfile(name="Synthetic migration formula");repo.saveFormula(formula)
        repo.addBag(Allocation(100000,"Fridge",4),500);val bag=repo.dao.allBags().single()
        for(source in FeedingSource.entries)repo.saveFeeding(Feeding(start=1000,total=30000,source=source,breastMilk=if(source==FeedingSource.MIXED)10000 else null,formula=if(source==FeedingSource.MIXED)20000 else null,formulaProfileId=if(source in listOf(FeedingSource.FORMULA,FeedingSource.MIXED))formula.id else null),listOf(FeedingWithdrawalRequest(bagId=bag.id,amount=10000)))
        val name="synthetic-seven-${System.nanoTime()}.db";val old=context.openOrCreateDatabase(name,0,null)
        val schema=JSONObject(javaClass.classLoader!!.getResourceAsStream("legacy/schema-v7.json")!!.bufferedReader().use{it.readText()}).getJSONObject("database")
        try {val es=schema.getJSONArray("entities");for(i in 0 until es.length()){
            val e=es.getJSONObject(i);val table=e.getString("tableName");fun sql(x:String)=x.replace("\${TABLE_NAME}",table)
            old.execSQL(sql(e.getString("createSql")));e.optJSONArray("indices")?.let{ix->for(n in 0 until ix.length())old.execSQL(sql(ix.getJSONObject(n).getString("createSql")))}
            val cols=old.rawQuery("PRAGMA table_info($table)",null).use{c->buildList{while(c.moveToNext())add(c.getString(1))}}
            db.openHelper.readableDatabase.query("SELECT ${cols.joinToString()} FROM $table").use{c->while(c.moveToNext()){val values=cols.indices.map<Int,Any?>{n->when(c.getType(n)){android.database.Cursor.FIELD_TYPE_NULL->null;android.database.Cursor.FIELD_TYPE_INTEGER->c.getLong(n);else->c.getString(n)}}.toTypedArray();old.execSQL("INSERT INTO $table (${cols.joinToString()}) VALUES (${cols.joinToString{"?"}})",values)}}
        };val setup=schema.getJSONArray("setupQueries");for(i in 0 until setup.length())old.execSQL(setup.getString(i));old.version=7}finally{old.close()}
        val upgraded=Room.databaseBuilder(context,PumpDatabase::class.java,name).addMigrations(MIGRATION_7_8, app.pumping.sync.MIGRATION_8_9).allowMainThreadQueries().build()
        try{val r=Repository(upgraded);assertEquals(repo.feeding.allFeedings(),r.feeding.allFeedings());assertEquals(repo.feeding.allFormulas(),r.feeding.allFormulas());assertEquals(repo.feeding.allWithdrawals(),r.feeding.allWithdrawals());assertEquals(repo.dao.allBags().map { it.copy(originId = "") },r.dao.allBags());assertEquals(repo.dao.allMovements(),r.dao.allMovements());assertEquals(9, upgraded.openHelper.readableDatabase.version);upgraded.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use{assertEquals(0,it.count)}}finally{upgraded.close();context.deleteDatabase(name)}
    }
    @Test fun invalidNursingAndNewZeroBottleAmountsCannotCreateRecordsOrStock()=runBlocking {
        for(f in listOf(Feeding(start=1000,total=0),Feeding(start=1000,total=0,source=FeedingSource.BREAST_MILK),Feeding(start=1000,total=0,source=FeedingSource.FORMULA),Feeding(start=1000,total=0,source=FeedingSource.FORMULA,breastfeeding=true),Feeding(start=1000,total=1000,breastfeedingVolume=0),Feeding(start=1000,total=0,breastfeeding=true,breastfeedingVolume=-1),Feeding(start=1000,total=1000,breastfeeding=true)))assertTrue(runCatching{repo.saveFeeding(f)}.isFailure)
        repo.addBag(Allocation(100000,"Fridge",4),500);val bag=repo.dao.allBags().single();assertTrue(runCatching{repo.saveFeeding(Feeding(start=1000,total=0,breastfeeding=true),listOf(FeedingWithdrawalRequest(bagId=bag.id,amount=1000)))}.isFailure)
        assertTrue(repo.feeding.allFeedings().isEmpty());assertEquals(100000L,repo.dao.remaining(bag.id));assertTrue(repo.feeding.allWithdrawals().isEmpty())
    }

}
