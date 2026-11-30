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
class FeedingStockIntegrityTest {
    private val context get()=ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db:PumpDatabase;private lateinit var repo:Repository
    @Before fun setup(){db=Room.inMemoryDatabaseBuilder(context,PumpDatabase::class.java).allowMainThreadQueries().build();repo=Repository(db)}
    @After fun close(){db.close()}
    private fun backup(r:Repository)=Backup(r,SettingsStore(context,r.dao))
    private suspend fun bag():Bag {repo.addBag(Allocation(100000,"Fridge",4),500);return repo.dao.allBags().last()}
    @Test fun successfulMultipleBagWithdrawalsDoNotMultiplyIntake()=runBlocking {
        val a=bag();val b=bag();val f=repo.saveFeeding(Feeding(start=1000,total=45000),listOf(FeedingWithdrawalRequest(bagId=a.id,amount=30000),FeedingWithdrawalRequest(bagId=b.id,amount=25000)))
        assertEquals(70000L,repo.dao.remaining(a.id));assertEquals(75000L,repo.dao.remaining(b.id));assertEquals(1,repo.feeding.allFeedings().size);assertEquals(45000L,f.total)
        assertEquals(2,repo.feeding.allWithdrawals().size);assertTrue(repo.dao.allSessions().isEmpty())
    }
    @Test fun editingIntakeSourceAndFormulaNeverRewritesCommittedStock()=runBlocking {
        val b=bag();val f=repo.saveFeeding(Feeding(start=1000,total=25000),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=30000)));val moves=repo.dao.allMovements();val links=repo.feeding.allWithdrawals()
        val p=FormulaProfile(name="Synthetic formula");repo.saveFormula(p)
        repo.saveFeeding(f.copy(total=10000,source=FeedingSource.FORMULA,formula=10000,breastMilk=0,formulaProfileId=p.id))
        repo.saveFeeding(repo.feeding.feeding(f.id)!!.copy(source=FeedingSource.BREAST_MILK,formula=0,breastMilk=10000,formulaProfileId=null,formulaName=""))
        assertEquals(moves,repo.dao.allMovements());assertEquals(links,repo.feeding.allWithdrawals());assertEquals(70000L,repo.dao.remaining(b.id))
    }
    @Test fun failedNewWithdrawalRollsBackAnExistingFeedingEdit()=runBlocking {
        val b=bag();val f=repo.saveFeeding(Feeding(start=1000,total=25000));val before=backup(repo).export()
        assertTrue(runCatching{repo.saveFeeding(f.copy(total=50000,notes="Should roll back"),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=200000)))}.isFailure)
        assertEquals(before,backup(repo).export())
    }
    @Test fun failedReversalRollsBackPositiveLedgerMovement()=runBlocking {
        val b=bag();repo.saveFeeding(Feeding(start=1000,total=25000),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=30000)));val w=repo.feeding.allWithdrawals().single();val before=backup(repo).export()
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER synthetic_reverse_abort BEFORE UPDATE ON feeding_withdrawals BEGIN SELECT RAISE(ABORT,'synthetic correction rollback'); END")
        assertTrue(runCatching{repo.reverseFeedingWithdrawal(w.id,true,2000)}.isFailure);assertEquals(before,backup(repo).export());assertEquals(70000L,repo.dao.remaining(b.id))
    }
    @Test fun sourcePumpDeletionNeverDeletesFeedingAndCascadePreservesSnapshots()=runBlocking {
        val s=Session(start=0,end=1000,activeSeconds=1,volume=200000)
        repo.saveSession(s,listOf(Allocation(100000,"Fridge",4),Allocation(100000,"Fridge",4)))
        val bags=repo.dao.linkedBags(s.id);val f=repo.saveFeeding(Feeding(start=2000,total=40000),bags.map{FeedingWithdrawalRequest(bagId=it.id,amount=25000)})
        val plan=repo.deletionPlan(DeleteTarget.SESSION,s.id);assertEquals(2,plan.feedingLinks.size);assertEquals(listOf(f),plan.feedings)
        repo.delete(plan,true);assertEquals(f,repo.feeding.feeding(f.id));assertTrue(repo.feeding.allWithdrawals().all{it.bagId==null && it.movementId==null});assertTrue(repo.dao.allBags().isEmpty())
        db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use{assertEquals(0,it.count)}
    }
    @Test fun keepingBagWhileDeletingPumpKeepsFeedingStockAssociations()=runBlocking {
        val s=Session(start=0,end=1000,activeSeconds=1,volume=100000);repo.saveSession(s,listOf(Allocation(100000,"Fridge",4)));val b=repo.dao.allBags().single()
        val f=repo.saveFeeding(Feeding(start=2000,total=20000),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=25000)))
        repo.deleteSession(s.id,false);assertNull(repo.dao.bag(b.id)!!.sourceSession);assertEquals(f,repo.feeding.feeding(f.id));assertEquals(b.id,repo.feeding.allWithdrawals().single().bagId);assertEquals(75000L,repo.dao.remaining(b.id))
    }
    @Test fun stockCorrectionRemainsAvailableAfterFeedingDeletionAndIsNotIntake()=runBlocking {
        val b=bag();val f=repo.saveFeeding(Feeding(start=1000,total=20000),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=25000)));val w=repo.feeding.allWithdrawals().single()
        repo.deleteFeeding(f.id);repo.reverseFeedingWithdrawal(w.id,true,2000)
        val totals=inventorySummary(repo.dao.allMovements());assertEquals(100000L,totals.added);assertEquals(25000L,totals.withdrawn);assertEquals(25000L,totals.corrections);assertEquals(100000L,totals.net)
        assertTrue(repo.feeding.allFeedings().isEmpty());assertEquals(100000L,repo.dao.remaining(b.id))
        val other=Room.inMemoryDatabaseBuilder(context,PumpDatabase::class.java).allowMainThreadQueries().build()
        try{val r=Repository(other);backup(r).import(backup(repo).export());assertEquals(repo.feeding.allWithdrawals(),r.feeding.allWithdrawals());assertEquals(100000L,r.dao.remaining(b.id))}finally{other.close()}
    }
    @Test fun staleAndDuplicateMovementIdentitiesRejectWholeMerge()=runBlocking {
        val b=bag();repo.saveFeeding(Feeding(start=1000,total=20000),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=25000)))
        val old=backup(repo).export();val w=repo.feeding.allWithdrawals().single();repo.reverseFeedingWithdrawal(w.id,true,2000);val corrected=backup(repo).export()
        assertTrue(runCatching{backup(repo).import(old)}.isFailure);assertEquals(corrected,backup(repo).export())
        val j=JSONObject(corrected);val duplicate=JSONObject(j.getJSONArray("feeding_withdrawals").getJSONObject(0).toString()).put("id",newId());j.getJSONArray("feeding_withdrawals").put(duplicate)
        assertTrue(runCatching{backup(repo).import(j.toString())}.isFailure);assertEquals(corrected,backup(repo).export())
    }
    @Test fun deletedFormulaAndBagStayDeletedDuringRepeatedMerge()=runBlocking {
        val b=bag();val p=FormulaProfile(name="Synthetic historical formula");repo.saveFormula(p)
        val f=repo.saveFeeding(Feeding(start=1000,total=20000,source=FeedingSource.MIXED,breastMilk=10000,formula=10000,formulaProfileId=p.id),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=25000)));val text=backup(repo).export()
        repo.deleteFormula(p.id);repo.deleteBag(b.id);repeat(2){backup(repo).import(text)}
        val saved=repo.feeding.feeding(f.id)!!;assertEquals(p.name,saved.formulaName);assertNull(saved.formulaProfileId);assertEquals(20000L,saved.total);assertTrue(repo.feeding.allFormulas().isEmpty());assertTrue(repo.dao.allMovements().isEmpty());assertEquals(1,repo.feeding.allWithdrawals().size)
    }
    @Test fun stashOnlyUseNeverCreatesIntakeAndOldReplaceRequiresConfirmation()=runBlocking {
        val b=bag();repo.useBag(b.id,25000,"Feeding",1000,"");assertTrue(repo.feeding.allFeedings().isEmpty());assertTrue(repo.feeding.allWithdrawals().isEmpty())
        repo.saveFeeding(Feeding(start=2000,total=20000));val current=backup(repo).export();val older=JSONObject(current).asHistoricalBackup(4).apply{remove("feedings");remove("formula_profiles");remove("feeding_withdrawals")}.toString()
        assertTrue(runCatching{backup(repo).import(older,replace=true)}.isFailure);assertEquals(1,repo.feeding.allFeedings().size)
        backup(repo).import(older,replace=true,replaceConfirmed=true);assertTrue(repo.feeding.allFeedings().isEmpty());assertEquals(75000L,repo.dao.remaining(b.id))
    }
    @Test fun backdatedWithdrawalCannotInvalidateStockHistoryAfterCorrection()=runBlocking {
        val b=bag();repo.saveFeeding(Feeding(start=1000,total=100000),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=100000)));repo.reverseFeedingWithdrawal(repo.feeding.allWithdrawals().single().id,true,3000)
        val before=backup(repo).export();assertTrue(runCatching{repo.saveFeeding(Feeding(start=2000,total=10000),listOf(FeedingWithdrawalRequest(bagId=b.id,amount=10000)))}.isFailure)
        assertEquals(before,backup(repo).export())
    }
}
