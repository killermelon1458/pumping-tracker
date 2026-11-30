package app.pumping

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[26,35],application=PumpingApp::class)
class FeedingRepositoryTest {
    private lateinit var db:PumpDatabase
    private lateinit var repo:Repository
    private val context get()=ApplicationProvider.getApplicationContext<Context>()
    private fun memory()=Room.inMemoryDatabaseBuilder(context,PumpDatabase::class.java).allowMainThreadQueries().build()
    @Before fun setup(){db=memory();repo=Repository(db)}
    @After fun close(){db.close()}
    private fun record(source:FeedingSource=FeedingSource.UNKNOWN,total:Long=100000,bm:Long?=null,fm:Long?=null)=Feeding(start=1000,total=total,source=source,breastMilk=bm,formula=fm)
    private fun backup(r:Repository)=Backup(r,SettingsStore(context,r.dao))
    @Test fun standaloneSourcesAndQuantityValidation()=runBlocking {
        for(f in listOf(record(),record(FeedingSource.BREAST_MILK,bm=100000,fm=0),record(FeedingSource.FORMULA,bm=0,fm=100000),record(FeedingSource.MIXED,bm=40000,fm=60000)))repo.saveFeeding(f)
        assertEquals(4,repo.feeding.allFeedings().size);assertTrue(repo.dao.allSessions().isEmpty());assertTrue(repo.dao.allBags().isEmpty())
        for(f in listOf(record(FeedingSource.MIXED,bm=0,fm=100000),record(FeedingSource.MIXED,bm=40000,fm=50000),record().copy(end=999),record().copy(total=-1),record().copy(formula=1000)))assertTrue(runCatching{repo.saveFeeding(f)}.isFailure)
        assertEquals(4,repo.feeding.allFeedings().size)
    }
    @Test fun profilesHaveStableHistoricalLabelsAndArchiveOrDeleteDoesNotEraseFeeding()=runBlocking {
        val p=FormulaProfile(name="Synthetic formula");repo.saveFormula(p)
        val f=repo.saveFeeding(record(FeedingSource.FORMULA).copy(formulaProfileId=p.id));assertEquals(p.name,f.formulaName)
        repo.saveFormula(p.copy(name="Renamed"));repo.archiveFormula(p.id,true)
        repo.saveFeeding(f.copy(notes="Synthetic note"));assertEquals(p.name,repo.feeding.feeding(f.id)!!.formulaName)
        assertTrue(runCatching{repo.saveFeeding(record(FeedingSource.FORMULA).copy(formulaProfileId=p.id))}.isFailure)
        repo.deleteFormula(p.id);assertNull(repo.feeding.feeding(f.id)!!.formulaProfileId);assertEquals(p.name,repo.feeding.feeding(f.id)!!.formulaName)
    }
    @Test fun withdrawalIsIndependentFromConsumptionAndRetrySafe()=runBlocking {
        repo.addBag(Allocation(100000,"Fridge",4),500);val b=repo.dao.allBags().single()
        val f=record(total=25000);val request=FeedingWithdrawalRequest(bagId=b.id,amount=30000)
        val saved=repo.saveFeeding(f,listOf(request));repo.saveFeeding(saved,listOf(request))
        assertEquals(70000L,repo.dao.remaining(b.id));assertEquals(1,repo.feeding.allWithdrawals().size)
        repo.saveFeeding(saved.copy(total=20000));assertEquals(70000L,repo.dao.remaining(b.id))
        assertEquals(20000L,repo.feeding.feeding(f.id)!!.total)
        assertTrue(runCatching{repo.saveFeeding(saved,listOf(request.copy(amount=40000)))}.isFailure)
    }
    @Test fun multipleBagsRollbackOnSecondFailure()=runBlocking {
        repeat(2){repo.addBag(Allocation(100000,"Fridge",4),500)};val bags=repo.dao.allBags()
        val f=record();assertTrue(runCatching{repo.saveFeeding(f,listOf(FeedingWithdrawalRequest(bagId=bags[0].id,amount=30000),FeedingWithdrawalRequest(bagId=bags[1].id,amount=200000)))}.isFailure)
        assertTrue(repo.feeding.allFeedings().isEmpty());assertTrue(repo.feeding.allWithdrawals().isEmpty());assertEquals(2,repo.dao.allMovements().size)
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER synthetic_abort BEFORE INSERT ON feeding_withdrawals BEGIN SELECT RAISE(ABORT,'synthetic rollback'); END")
        assertTrue(runCatching{repo.saveFeeding(f,listOf(FeedingWithdrawalRequest(bagId=bags[0].id,amount=30000)))}.isFailure)
        assertTrue(repo.feeding.allFeedings().isEmpty());assertEquals(100000L,repo.dao.remaining(bags[0].id))
    }
    @Test fun feedingDeletionDoesNotRefundAndMergeCannotResurrect()=runBlocking {
        repo.addBag(Allocation(100000,"Fridge",4),500);val b=repo.dao.allBags().single()
        val f=repo.saveFeeding(record(),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=30000)));val original=backup(repo).export()
        repo.deleteFeeding(f.id);assertEquals(70000L,repo.dao.remaining(b.id));assertNull(repo.feeding.allWithdrawals().single().feedingId)
        backup(repo).import(original);assertTrue(repo.feeding.allFeedings().isEmpty());assertEquals(70000L,repo.dao.remaining(b.id))
        assertTrue(runCatching{backup(repo).import(original,replace=true)}.isFailure)
        backup(repo).import(original,replace=true,replaceConfirmed=true);assertEquals(1,repo.feeding.allFeedings().size);assertEquals(70000L,repo.dao.remaining(b.id))
    }
    @Test fun bagDeletionRetainsFeedingAndWithdrawalSnapshotWithoutOrphans()=runBlocking {
        repo.addBag(Allocation(100000,"Fridge",4),500);val b=repo.dao.allBags().single()
        val f=repo.saveFeeding(record(),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=30000)));val original=backup(repo).export()
        repo.deleteBag(b.id);val w=repo.feeding.allWithdrawals().single();assertEquals(f.id,w.feedingId);assertEquals(b.id,w.bagRecordId);assertNull(w.bagId);assertNull(w.movementId)
        backup(repo).import(original);assertTrue(repo.dao.allBags().isEmpty());assertEquals(f,repo.feeding.feeding(f.id));assertEquals(1,repo.feeding.allWithdrawals().size)
        val other=memory();try {val r=Repository(other);backup(r).import(backup(repo).export());assertEquals(w,r.feeding.allWithdrawals().single())}finally{other.close()}
    }
    @Test fun unlinkAndExplicitReversalAreDistinctAndIdempotent()=runBlocking {
        repo.addBag(Allocation(100000,"Fridge",4),500);val b=repo.dao.allBags().single()
        val f=repo.saveFeeding(record(),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=30000)));val w=repo.feeding.allWithdrawals().single()
        assertTrue(runCatching{repo.reverseFeedingWithdrawal(w.id,false,2000)}.isFailure)
        repo.reverseFeedingWithdrawal(w.id,true,2000);repo.reverseFeedingWithdrawal(w.id,true,2000)
        assertEquals(100000L,repo.dao.remaining(b.id));assertEquals(3,repo.dao.allMovements().size);assertEquals(100000L,repo.feeding.feeding(f.id)!!.total)
        repo.unlinkFeedingWithdrawal(w.id,true);assertNull(repo.feeding.allWithdrawals().single().feedingId);assertEquals(100000L,repo.dao.remaining(b.id))
        val other=memory();try{val r=Repository(other);backup(r).import(backup(repo).export());assertEquals(100000L,r.dao.remaining(b.id))}finally{other.close()}
    }
    @Test fun nativeV5RoundTripPreservesAllNewAndPriorData()=runBlocking {
        val profile=FormulaProfile(name="Synthetic");repo.saveFormula(profile)
        repo.addBag(Allocation(100000,"Freezer",180),500);val b=repo.dao.allBags().single()
        repo.saveFeeding(record(FeedingSource.MIXED,bm=40000,fm=60000).copy(formulaProfileId=profile.id,notes="Synthetic feeding",end=2000),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=50000)))
        repo.archiveFormula(profile.id,true);val text=backup(repo).export();assertEquals(7, JSONObject(text).getInt("version"))
        val other=memory();try{val r=Repository(other);backup(r).import(text);backup(r).import(text);assertEquals(repo.feeding.allFeedings(),r.feeding.allFeedings());assertEquals(repo.feeding.allFormulas(),r.feeding.allFormulas());assertEquals(repo.feeding.allWithdrawals(),r.feeding.allWithdrawals());assertEquals(repo.dao.allMovements(),r.dao.allMovements())}finally{other.close()}
        assertTrue(runCatching{LegacyBackup(repo,SettingsStore(context,repo.dao)).export()}.isFailure)
        val malformed=JSONObject(text);malformed.getJSONArray("feedings").getJSONObject(0).put("total",99999)
        assertTrue(runCatching{backup(repo).import(malformed.toString())}.isFailure)
    }
    @Test fun oldNativeVersionsImportWithoutInventingFeedingRecords()=runBlocking {
        val root=JSONObject(backup(repo).export());root.remove("feedings");root.remove("formula_profiles");root.remove("feeding_withdrawals")
        for(version in 1..4){val j=JSONObject(root.toString()).asHistoricalBackup(version);if(version<4)j.remove("session_phases");if(version<3)j.remove("pump_profiles");backup(repo).import(j.toString());assertTrue(repo.feeding.allFeedings().isEmpty())}
    }
}
