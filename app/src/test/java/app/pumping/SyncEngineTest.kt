package app.pumping

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import app.pumping.sync.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[26,35],application=PumpingApp::class)
class SyncEngineTest {
    private val context:Context get()=ApplicationProvider.getApplicationContext()
    private val opened=mutableListOf<PumpDatabase>();private val names=mutableListOf<String>()
    private fun database(name:String="sync-test-${UUID.randomUUID()}.db"):PumpDatabase {
        names+=name;return Room.databaseBuilder(context,PumpDatabase::class.java,name).allowMainThreadQueries().build().also{opened+=it}
    }
    @After fun close(){opened.forEach{it.close()};names.distinct().forEach{context.deleteDatabase(it)}}
    private suspend fun pair(a:Repository,b:Repository){val dataset=a.sync.localState().dataset;a.sync.adoptDataset(dataset);b.sync.adoptDataset(dataset)}
    private suspend fun exchange(a:Repository,b:Repository){repeat(2){a.sync.groups().reversed().forEach{b.sync.receive(it)};b.sync.groups().reversed().forEach{a.sync.receive(it)}}}
    private fun session(id:String=newId(),start:Long=1000000)=Session(id,start,start+1200000,1200,100000)

    @Test fun duplicateAndReorderedDeliveryConvergesAcrossPersistedDatabases()=runBlocking {
        val a=Repository(database());val b=Repository(database());pair(a,b)
        repeat(3){a.saveSession(session(start=1000000+it*4000000L))}
        val gs=a.sync.groups();assertEquals("pending-dependency",b.sync.receive(gs.last()).outcome)
        assertEquals(listOf(1L,2L),b.sync.missing().values.single());assertTrue(b.dao.allSessions().isEmpty())
        gs.forEach{b.sync.receive(it);b.sync.receive(it)}
        assertEquals(a.dao.allSessions().toSet(),b.dao.allSessions().toSet());assertEquals(3,b.sync.groups().size)
        assertTrue(b.db.syncDao().allConflicts().isEmpty())
    }
    @Test fun concurrentEditDeletePreservesBothIntentionsUntilExplicitChoice()=runBlocking {
        val a=Repository(database());val b=Repository(database());pair(a,b);val s=session();a.saveSession(s);exchange(a,b)
        a.saveSession(s.copy(notes="Synthetic edited intention"));b.deleteSession(s.id);exchange(a,b)
        val conflict=a.db.syncDao().allConflicts().single{it.kind=="DELETE_EDIT"}
        assertEquals(s,a.dao.session(s.id));assertEquals(s,b.dao.session(s.id))
        val edited=a.sync.groups().single{it.payload.contains("Synthetic edited intention")}
        a.sync.selectVersion(conflict.id,edited.id);exchange(a,b)
        assertEquals("Synthetic edited intention",b.dao.session(s.id)!!.notes)
        assertEquals(a.dao.session(s.id),b.dao.session(s.id));assertTrue(b.db.syncDao().allConflicts().isEmpty())
    }
    @Test fun twoOfflineWithdrawalsHoldMilkButPreserveFeedingIntake()=runBlocking {
        val a=Repository(database());val b=Repository(database());pair(a,b)
        a.addBag(Allocation(177441,"Fridge",4),1000);exchange(a,b);val bag=a.dao.allBags().single()
        a.saveFeeding(Feeding(start=200000,total=100000),listOf(FeedingWithdrawalRequest(bagId=bag.id,amount=118294)))
        b.saveFeeding(Feeding(start=500000,total=90000),listOf(FeedingWithdrawalRequest(bagId=bag.id,amount=118294)));exchange(a,b)
        assertEquals(2,a.feeding.allFeedings().size);assertEquals(190000,a.feeding.allFeedings().sumOf{it.total})
        assertEquals(-59147,a.dao.remaining(bag.id));assertTrue(a.db.syncDao().held(bag.id));assertTrue(b.db.syncDao().held(bag.id))
        assertTrue(runCatching{a.useBag(bag.id,1,"Feeding",600000,"")}.isFailure)
        val c=a.db.syncDao().allConflicts().single{it.kind=="INVENTORY"};assertTrue(runCatching{a.sync.keepBoth(c.id)}.isFailure)
    }
    @Test fun keepBothIsSharedAndDoesNotReturnForUnchangedPair()=runBlocking {
        val a=Repository(database());val b=Repository(database());pair(a,b)
        a.saveSession(session("synthetic-a"));b.saveSession(session("synthetic-b"));exchange(a,b)
        val conflict=a.db.syncDao().allConflicts().single();a.sync.keepBoth(conflict.id);exchange(a,b)
        assertTrue(a.db.syncDao().allConflicts().isEmpty());assertTrue(b.db.syncDao().allConflicts().isEmpty());assertEquals(2,b.dao.allSessions().size)
    }
    @Test fun concurrentResolutionsRemainReviewable()=runBlocking {
        val a=Repository(database());val b=Repository(database());pair(a,b);val s=session();a.saveSession(s);exchange(a,b)
        a.saveSession(s.copy(notes="Synthetic A"));b.saveSession(s.copy(notes="Synthetic B"));exchange(a,b)
        val c=a.db.syncDao().allConflicts().single();val ga=a.sync.groups().single{it.payload.contains("Synthetic A")};val gb=b.sync.groups().single{it.payload.contains("Synthetic B")}
        a.sync.selectVersion(c.id,ga.id);b.sync.selectVersion(c.id,gb.id);exchange(a,b)
        assertTrue(a.db.syncDao().allConflicts().any{it.kind=="RESOLUTION"});assertEquals(a.dao.session(s.id),b.dao.session(s.id))
    }
    @Test fun restartRetainsQueuedOperationsAndWriterCounter()=runBlocking {
        val name="sync-restart-${UUID.randomUUID()}.db";val first=database(name);val a=Repository(first);val s=session();a.saveSession(s);val before=a.sync.localState();val groups=a.sync.groups();first.close()
        val reopened=Repository(database(name));assertEquals(groups,reopened.sync.groups());assertEquals(before,reopened.sync.localState())
        reopened.saveSession(session(start=5000000));assertEquals(before.sequence+1,reopened.sync.localState().sequence)
        assertEquals(s,reopened.dao.session(s.id))
    }
    @Test fun failedLinkedMutationLeavesNoJournalOrInventoryEffect()=runBlocking {
        val a=Repository(database());a.sync.localState();val before=a.sync.groups()
        assertTrue(runCatching{a.saveFeeding(Feeding(start=1000,total=50000),listOf(FeedingWithdrawalRequest(bagId="missing",amount=50000)))}.isFailure)
        assertEquals(before,a.sync.groups());assertTrue(a.feeding.allFeedings().isEmpty());assertTrue(a.dao.allMovements().isEmpty())
    }
    @Test fun noCrossActivityOverlapAndNoInventedFeedingEnd()=runBlocking {
        val a=Repository(database());val s=session();a.saveSession(s);a.saveFeeding(Feeding(start=s.start,total=10000));a.saveFeeding(Feeding(start=s.start+180000,total=20000))
        assertTrue(a.db.syncDao().allConflicts().isEmpty())
    }

    @Test fun linkedNativeImportRequiresApprovalAndReplaysOneDurableEvent() = runBlocking {
        val source = Repository(database())
        val target = Repository(database())
        val peer = Repository(database())
        val saved = session()
        source.saveSession(saved)
        pair(target, peer)
        val settings = SettingsStore(context)
        val text = Backup(source, settings).export()
        val backup = Backup(target, settings)
        val preview = requireNotNull(backup.sharedPreview(text))
        assertEquals(1, preview.newRecords)
        assertEquals(0, preview.conflicts)
        assertTrue(runCatching { backup.import(text) }.isFailure)
        assertTrue(target.dao.allSessions().isEmpty())
        val event = newId()
        repeat(2) { backup.import(text, importEventId = event, sharedConfirmed = true) }
        exchange(target, peer)
        assertEquals(saved, peer.dao.session(saved.id))
        assertEquals(event, peer.db.syncDao().imports().single().id)
        assertEquals(1, target.sync.groups().count { it.importEvent == event })
    }

    @Test fun coupledWithdrawalsHoldAllBagsWhenOneLedgerConflicts() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        a.addBag(Allocation(100000, "Fridge", 4), 1000)
        a.addBag(Allocation(80000, "Freezer", 4), 2000)
        exchange(a, b)
        val bags = a.dao.allBags().sortedBy { it.number }
        a.saveFeeding(Feeding(start = 200000, total = 90000), listOf(
            FeedingWithdrawalRequest(bagId = bags[0].id, amount = 75000),
            FeedingWithdrawalRequest(bagId = bags[1].id, amount = 15000),
        ))
        b.useBag(bags[0].id, 50000, "Feeding", 500000, "")
        exchange(a, b)
        for (replica in listOf(a, b)) {
            assertEquals(90000L, replica.feeding.allFeedings().single().total)
            assertEquals(65000L, replica.dao.remaining(bags[1].id))
            assertTrue(bags.all { replica.db.syncDao().held(it.id) })
            assertTrue(runCatching {
                replica.useBag(bags[1].id, 1, "Feeding", 600000, "")
            }.isFailure)
        }
    }

    @Test fun nativeRestoreCanResolveAnAlternativeWithoutCloningItsJournal() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        val saved = session()
        a.saveSession(saved)
        exchange(a, b)
        a.saveSession(saved.copy(notes = "Synthetic edited record"))
        b.deleteSession(saved.id)
        exchange(a, b)
        val selected = a.sync.groups().single { it.payload.contains("Synthetic edited record") }
        val restored = Repository(database())
        val settings = SettingsStore(context)
        Backup(restored, settings).import(Backup(a, settings).export())
        val conflict = restored.db.syncDao().allConflicts().single { it.kind == "DELETE_EDIT" }
        assertNull(restored.db.syncDao().group(selected.id))
        restored.sync.selectVersion(conflict.id, selected.id)
        assertEquals("Synthetic edited record", restored.dao.session(saved.id)?.notes)
        assertTrue(restored.db.syncDao().allConflicts().isEmpty())
    }

    @Test fun transitiveDependencyWaitsAcrossRestartWithoutBlockingLocalEdits() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        val c = Repository(database())
        val name = "sync-transitive-${UUID.randomUUID()}.db"
        val first = database(name)
        val receiver = Repository(first)
        for (peer in listOf(b, c, receiver)) pair(a, peer)
        val root = session(start = 1_000_000)
        val intermediate = session(start = 5_000_000)
        val dependent = session(start = 9_000_000)
        val local = session(start = 13_000_000)
        a.saveSession(root)
        val prerequisite = a.sync.groups().single()
        b.sync.receive(prerequisite)
        b.saveSession(intermediate)
        val middle = b.sync.groups().single { it.id != prerequisite.id }
        c.sync.receive(prerequisite)
        c.sync.receive(middle)
        c.saveSession(dependent)
        val leaf = c.sync.groups().single { it.id !in setOf(prerequisite.id, middle.id) }

        assertEquals("pending-dependency", receiver.sync.receive(middle).outcome)
        assertEquals("pending-dependency", receiver.sync.receive(leaf).outcome)
        assertEquals(listOf(prerequisite.sequence), receiver.sync.missing().getValue(prerequisite.origin))
        receiver.saveSession(local)
        assertEquals(listOf(local), receiver.dao.allSessions())
        first.close()

        val reopened = Repository(database(name))
        assertEquals("pending-dependency", reopened.sync.receive(leaf).outcome)
        reopened.sync.receive(prerequisite)
        assertEquals("applied", reopened.sync.receive(leaf).outcome)
        assertEquals(setOf(root, intermediate, dependent, local), reopened.dao.allSessions().toSet())
    }

    @Test fun sharedPreviewCannotApproveAChangedDataset() = runBlocking {
        val source = Repository(database())
        val target = Repository(database())
        pair(target, Repository(database()))
        val incoming = session(start = 1_000_000)
        val independent = session(start = 5_000_000)
        source.saveSession(incoming)
        val settings = SettingsStore(context)
        val text = Backup(source, settings).export()
        val backup = Backup(target, settings)
        val old = requireNotNull(backup.sharedPreview(text))
        target.saveSession(independent)
        assertTrue(runCatching {
            backup.import(text, sharedConfirmed = true, reviewStamp = old.reviewStamp)
        }.isFailure)
        assertEquals(listOf(independent), target.dao.allSessions())
        assertTrue(target.db.syncDao().imports().isEmpty())
        val updated = requireNotNull(backup.sharedPreview(text))
        backup.import(text, sharedConfirmed = true, reviewStamp = updated.reviewStamp)
        assertEquals(setOf(incoming, independent), target.dao.allSessions().toSet())
    }

    @Test fun shuffledStockDeliveryConvergesAfterLostReceiptAndRestart() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        a.addBag(Allocation(100000, "Fridge", 4), 1000)
        exchange(a, b)
        val bag = a.dao.allBags().single()
        val first = Feeding(start = 200000, total = 75000)
        val second = Feeding(start = 500000, total = 50000)
        a.saveFeeding(first, listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 75000)))
        b.saveFeeding(second, listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 50000)))
        val batch = (a.sync.groups() + b.sync.groups()).distinctBy { it.id }
        repeat(5) { seed ->
            val name = "sync-shuffle-${UUID.randomUUID()}.db"
            val disk = database(name)
            val receiver = Repository(disk)
            pair(a, receiver)
            val shuffled = batch.shuffled(kotlin.random.Random(seed))
            shuffled.dropLast(1).forEach { receiver.sync.receive(it) }
            disk.close()

            val recovered = Repository(database(name))
            recovered.sync.receive(shuffled.last())
            batch.reversed().forEach { assertEquals("applied", recovered.sync.receive(it).outcome) }
            assertEquals(setOf(first.id, second.id), recovered.feeding.allFeedings().map { it.id }.toSet())
            assertEquals(3, recovered.dao.allMovements().size)
            assertEquals(-25000L, recovered.dao.remaining(bag.id))
            assertTrue(recovered.db.syncDao().held(bag.id))
        }
    }

    @Test fun correctingDisputedAllocationConvergesWithoutChangingIntake() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        a.addBag(Allocation(100000, "Fridge", 4), 1000)
        exchange(a, b)
        val bag = a.dao.allBags().single()
        val first = Feeding(start = 200000, total = 75000)
        val second = Feeding(start = 500000, total = 50000)
        a.saveFeeding(first, listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 75000)))
        b.saveFeeding(second, listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 50000)))
        exchange(a, b)
        val conflict = a.db.syncDao().allConflicts().single { it.kind == "INVENTORY" }
        val withdrawal = a.dao.allMovements().single { it.delta == -50000L }
        a.correctWithdrawal(conflict.id, withdrawal.id, 25000)
        exchange(a, b)
        for (replica in listOf(a, b)) {
            assertEquals(0L, replica.dao.remaining(bag.id))
            assertFalse(replica.db.syncDao().held(bag.id))
            assertEquals(125000L, replica.feeding.allFeedings().sumOf { it.total })
            assertEquals(1, replica.db.syncDao().corrections().size)
        }
    }

    @Test fun equalBagLabelsKeepDistinctOriginAndStableIdentity() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        a.addBag(Allocation(100000, "Fridge", 4), 200000)
        b.addBag(Allocation(200000, "Freezer", 4), 500000)
        exchange(a, b)
        val bags = a.dao.allBags().toSet()
        assertEquals(2, bags.size)
        assertEquals(setOf(1), bags.map { it.number }.toSet())
        assertEquals(2, bags.map { it.originId }.toSet().size)
        assertEquals(bags, b.dao.allBags().toSet())
        assertTrue(a.db.syncDao().allConflicts().any { it.summary.contains("numerical label") })
    }

    @Test fun feedingOverlapThresholdUsesSavedEndpointsAndIncludesExactlyOneMinute() = runBlocking {
        val repo = Repository(database())
        val a = Feeding(start = 1_000_000, end = 1_180_000, total = 10000)
        val b = Feeding(start = 1_120_001, end = 1_300_000, total = 30000)
        repo.saveFeeding(a)
        repo.saveFeeding(b)
        assertTrue(repo.db.syncDao().allConflicts().isEmpty())
        repo.saveFeeding(b.copy(start = 1_120_000))
        assertEquals("Feeding times overlap", repo.db.syncDao().allConflicts().single().summary)
    }

    @Test fun concurrentIdenticalShortageCorrectionsNeverCreditStockTwice() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        a.addBag(Allocation(100000, "Fridge", 4), 1000)
        exchange(a, b)
        val bag = a.dao.allBags().single()
        a.useBag(bag.id, 75000, "Feeding", 200000, "")
        b.useBag(bag.id, 50000, "Feeding", 500000, "")
        exchange(a, b)
        val hold = a.db.syncDao().allConflicts().single { it.kind == "INVENTORY" }
        val claim = a.dao.allMovements().single { it.delta == -50000L }
        a.correctWithdrawal(hold.id, claim.id, 25000)
        b.correctWithdrawal(hold.id, claim.id, 25000)
        exchange(a, b)
        val review = a.db.syncDao().allConflicts().single { it.kind == "RESOLUTION" }
        assertTrue(a.db.syncDao().held(bag.id))
        assertTrue(b.db.syncDao().held(bag.id))
        val choices = org.json.JSONObject(review.data).getJSONArray("groups")
        a.sync.selectVersion(review.id, choices.getString(0))
        exchange(a, b)
        for (replica in listOf(a, b)) {
            assertEquals(0L, replica.dao.remaining(bag.id))
            assertEquals(1, replica.db.syncDao().corrections().size)
            assertFalse(replica.db.syncDao().held(bag.id))
        }
    }

    @Test fun linkedStaleBackupSuppressesDeletedRecordAndRequiresSeparationForReplace() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        val saved = session()
        val settings = SettingsStore(context)
        val backup = Backup(a, settings)
        a.saveSession(saved)
        exchange(a, b)
        val stale = backup.export()
        a.deleteSession(saved.id)
        exchange(a, b)
        val preview = requireNotNull(backup.sharedPreview(stale))
        assertEquals(1, preview.deleted)
        backup.import(stale, sharedConfirmed = true, reviewStamp = preview.reviewStamp)
        exchange(a, b)
        assertNull(a.dao.session(saved.id))
        assertNull(b.dao.session(saved.id))
        assertTrue(b.dao.isDeleted("session", saved.id))
        val originalDataset = a.sync.localState().dataset
        assertTrue(runCatching {
            backup.import(stale, replace = true, replaceConfirmed = true, sharedConfirmed = true)
        }.isFailure)
        assertEquals(originalDataset, a.sync.localState().dataset)
        assertNull(a.dao.session(saved.id))
        backup.import(stale, replace = true, replaceConfirmed = true, sharedConfirmed = true,
            separateDataset = true)
        assertFalse(a.sync.localState().linked)
        assertNotEquals(originalDataset, a.sync.localState().dataset)
        assertEquals(saved, a.dao.session(saved.id))
        assertNull(b.dao.session(saved.id))
    }

    @Test fun boundedExchangeResumesFromDurablyReceivedFrontier() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        repeat(5) { a.saveSession(session(start = 1000000 + it * 4000000L)) }
        val first = a.sync.changesSince(emptyMap(), limit = 2)
        assertEquals(2, first.size)
        first.forEach { b.sync.receive(it) }
        // A lost ACK forces a resend. Existing receipts prevent replaying business effects.
        a.sync.changesSince(emptyMap(), limit = 2).forEach { b.sync.receive(it) }
        val second = a.sync.changesSince(b.sync.contiguous(b.sync.groups()), limit = 2)
        assertEquals(2, second.size)
        assertTrue(first.none { it in second })
        second.forEach { b.sync.receive(it) }
        val last = a.sync.changesSince(b.sync.contiguous(b.sync.groups()), limit = 2)
        assertEquals(1, last.size)
        b.sync.receive(last.single())
        assertTrue(a.sync.changesSince(b.sync.contiguous(b.sync.groups()), limit = 2).isEmpty())
        assertEquals(a.dao.allSessions(), b.dao.allSessions())
    }

    @Test fun concurrentPumpAllocationsCannotCreateSpendableStockAboveOutput() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        val saved = session()
        a.saveSession(saved)
        exchange(a, b)
        a.saveSession(saved, listOf(Allocation(75000, "Fridge", 4)))
        b.saveSession(saved, listOf(Allocation(75000, "Freezer", 4)))
        exchange(a, b)
        for (replica in listOf(a, b)) {
            assertEquals(saved, replica.dao.session(saved.id))
            assertEquals(2, replica.dao.allBags().size)
            assertTrue(replica.dao.allBags().all { replica.db.syncDao().held(it.id) })
            val conflict = replica.db.syncDao().allConflicts().single { it.kind == "ALLOCATION" }
            assertTrue(runCatching { replica.sync.keepBoth(conflict.id) }.isFailure)
        }
    }
}
