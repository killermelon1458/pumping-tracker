package app.pumping

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import app.pumping.domain.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[26,35],application=PumpingApp::class)
class FeedingMigrationTest {
    @Test fun schemaSixPreservesProductionShapedDataAndNewForeignKeys()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>();val name="synthetic-v6-feed-${System.nanoTime()}.db"
        val source=Room.inMemoryDatabaseBuilder(context,PumpDatabase::class.java).allowMainThreadQueries().build()
        try {
            val r=Repository(source)
            val fixture=javaClass.classLoader!!.getResourceAsStream("legacy/synthetic_fixture.pumping")!!.bufferedReader().use{it.readText()}
            LegacyBackup(r,SettingsStore(context,r.dao)).let{it.import(it.prepare(fixture))}
            val p=PumpProfile(nickname="Synthetic archived pump");r.savePumpProfile(p)
            val s=Session(start=1000,end=3601000,activeSeconds=2400,volume=100000,left=40000,right=60000,notes="Synthetic production-shaped note",pumpProfileId=p.id,powerStatus=PowerPumpStatus.POWER,breastfedBefore=BreastfeedingStatus.NO)
            r.saveSession(s,listOf(Allocation(50000,"Fridge",4)),powerPreset(s.id));r.archivePumpProfile(p.id,true)
            val bag=r.dao.linkedBags(s.id).single();r.useBag(bag.id,10000,"Feeding",3602000,"Synthetic use")
            val deleted=Session(start=1000,end=61000,activeSeconds=60,volume=1000);r.saveSession(deleted);r.deleteSession(deleted.id)
            val schema=JSONObject(javaClass.classLoader!!.getResourceAsStream("legacy/schema-v6.json")!!.bufferedReader().use{it.readText()}).getJSONObject("database")
            val old=context.openOrCreateDatabase(name,Context.MODE_PRIVATE,null)
            try {
                val entities=schema.getJSONArray("entities")
                for(i in 0 until entities.length()) {
                    val e=entities.getJSONObject(i);val table=e.getString("tableName");fun sql(v:String)=v.replace("\${TABLE_NAME}",table)
                    old.execSQL(sql(e.getString("createSql")))
                    e.optJSONArray("indices")?.let { a -> for(n in 0 until a.length())old.execSQL(sql(a.getJSONObject(n).getString("createSql"))) }
                    source.openHelper.readableDatabase.query("SELECT * FROM $table").use { c ->
                        while(c.moveToNext()) {
                            val columns=c.columnNames.filterNot { table=="bags" && it=="originId" };val values=columns.map { c.getColumnIndexOrThrow(it) }.map<Int,Any?> { n -> when(c.getType(n)){android.database.Cursor.FIELD_TYPE_NULL->null;android.database.Cursor.FIELD_TYPE_INTEGER->c.getLong(n);else->c.getString(n)} }.toTypedArray()
                            old.execSQL("INSERT INTO $table (${columns.joinToString()}) VALUES (${columns.joinToString{"?"}})",values)
                        }
                    }
                }
                val setup=schema.getJSONArray("setupQueries");for(i in 0 until setup.length())old.execSQL(setup.getString(i));old.version=6
            } finally {old.close()}
            val upgraded=Room.databaseBuilder(context,PumpDatabase::class.java,name).addMigrations(MIGRATION_6_7, MIGRATION_7_8, app.pumping.sync.MIGRATION_8_9).allowMainThreadQueries().build()
            try {
                val target=Repository(upgraded)
                assertEquals(r.dao.allSessions().toSet(),target.dao.allSessions().toSet());assertEquals(r.dao.allBags().map { it.copy(originId = "") },target.dao.allBags());assertEquals(r.dao.allMovements().toSet(),target.dao.allMovements().toSet());assertEquals(r.dao.deletions(),target.dao.deletions());assertEquals(r.dao.allPhases(),target.dao.allPhases());assertEquals(r.dao.allPumpProfiles(),target.dao.allPumpProfiles());assertEquals(r.dao.legacyRecords().toSet(),target.dao.legacyRecords().toSet());assertEquals(r.dao.legacyMetadata().toSet(),target.dao.legacyMetadata().toSet())
                assertTrue(target.feeding.allFeedings().isEmpty())
                val formula=FormulaProfile(name="Synthetic formula");target.saveFormula(formula)
                val f=target.saveFeeding(Feeding(start=3603000,total=20000,source=FeedingSource.FORMULA,formulaProfileId=formula.id),listOf(FeedingWithdrawalRequest(bagId=bag.id,amount=30000)))
                target.deleteFormula(formula.id);assertEquals(formula.name,target.feeding.feeding(f.id)!!.formulaName)
                target.deleteBag(bag.id);assertEquals(20000L,target.feeding.feeding(f.id)!!.total);assertNull(target.feeding.allWithdrawals().single().movementId)
                upgraded.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use{assertEquals(0,it.count)}
                assertEquals(9, upgraded.openHelper.readableDatabase.version)
            } finally {upgraded.close()}
        } finally {source.close();context.deleteDatabase(name)}
    }
}
