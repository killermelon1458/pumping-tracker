package app.pumping

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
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

    private val routineKinds = listOf(PhaseKind.PUMP, PhaseKind.REST, PhaseKind.PUMP)

    private fun routine(id: String, durations: List<Long> = listOf(300L, 120L, 180L)): Pair<Session, List<SessionPhase>> {
        val start = 10_000_000L
        val record = Session(id = id, start = start, end = start + 1_000 * durations.sum(),
            activeSeconds = durations[0] + durations[2], volume = 95_000, powerStatus = PowerPumpStatus.POWER,
            created = start, updated = start)
        val phases = routineKinds.mapIndexed { position, kind ->
            SessionPhase("$id-phase-$position", id, position, kind, durations[position])
        }
        return record to phases
    }

    private suspend fun mergeAfterSeparation(a: Repository, b: Repository) {
        for (replica in listOf(a, b)) replica.sync.separateDataset(preserveReviews = true)
        val dataset = UUID.randomUUID().toString()
        for (replica in listOf(a, b)) {
            replica.sync.adoptReviewedMerge(dataset, replica.sync.joinManifest().stamp)
        }
        exchange(a, b)
    }

    @Test fun identicalPowerSessionBaselinesHaveDistinctProvenanceAndTriggerStructuralReview() = runBlocking {
        val left = Repository(database())
        val rightName = "routine-reopen-${UUID.randomUUID()}.db"
        val right = Repository(database(rightName))
        val (record, phases) = routine("shared-power-session")
        val ordinary = session("shared-ordinary-session", start = 25_000_000)
        pair(left, right)
        left.saveSession(record, phases = phases)
        left.saveSession(ordinary)
        exchange(left, right)
        assertEquals(phases, right.dao.phases(record.id))
        assertTrue(right.db.syncDao().allConflicts().isEmpty())

        mergeAfterSeparation(left, right)
        val review = left.db.syncDao().allConflicts().single()
        assertEquals("Competing power-pump routines", review.summary)
        assertEquals(review, right.db.syncDao().allConflicts().single())
        val baselines = left.sync.groups().filter { it.payload.contains("shared-power-session-phase") }
        assertEquals(2, baselines.size)
        assertEquals(2, baselines.map { it.origin }.toSet().size)
        assertEquals(1, baselines.map { it.payload }.toSet().size)
        assertNull(left.dao.session(record.id))
        assertEquals(ordinary, left.dao.session(ordinary.id))
        right.db.close()
        val reopened = Repository(database(rightName))
        assertEquals(review, reopened.db.syncDao().allConflicts().single())
        assertNull(reopened.dao.session(record.id))

        left.sync.selectVersion(review.id, baselines.last().id)
        exchange(left, reopened)
        for (replica in listOf(left, reopened)) {
            assertEquals(record, replica.dao.session(record.id))
            assertEquals(phases, replica.dao.phases(record.id))
            assertTrue(replica.db.syncDao().allConflicts().isEmpty())
        }
        mergeAfterSeparation(left, reopened)
        assertEquals("Competing power-pump routines", left.db.syncDao().allConflicts().single().summary)
    }

    @Test fun genuineRoutineDifferencesAndIndependentlyCreatedIdentitiesRemainDistinct() = runBlocking {
        val left = Repository(database())
        val right = Repository(database())
        val (record, original) = routine("same-power-id")
        pair(left, right)
        left.saveSession(record, phases = original)
        exchange(left, right)
        left.sync.separateDataset(preserveReviews = true)
        right.sync.separateDataset(preserveReviews = true)
        val (other, reordered) = routine(record.id, listOf(180L, 120L, 300L))
        right.saveSession(other, phases = reordered)
        val dataset = UUID.randomUUID().toString()
        for (replica in listOf(left, right)) replica.sync.adoptReviewedMerge(dataset, replica.sync.joinManifest().stamp)
        exchange(left, right)
        assertTrue(left.db.syncDao().allConflicts().any { it.summary == "Competing power-pump routines" })
        assertEquals(2, left.sync.groups().filter { it.payload.contains("same-power-id-phase") }.map { it.payload }.toSet().size)

        val first = Repository(database())
        val second = Repository(database())
        for ((index, replica) in listOf(first, second).withIndex()) {
            val (independent, phases) = routine("independent-$index")
            replica.saveSession(independent, phases = phases)
        }
        for (replica in listOf(first, second)) replica.sync.adoptReviewedMerge("fresh-routines", replica.sync.joinManifest().stamp)
        exchange(first, second)
        assertEquals(2, first.dao.allSessions().size)
        assertEquals(6, first.dao.allPhases().size)
        assertTrue(first.db.syncDao().allConflicts().all { it.kind == "SEMANTIC" })
        assertTrue(first.db.syncDao().allConflicts().isNotEmpty())
    }

    @Test fun initialMergeApprovalIsSymmetricAndVolatileToRecordEdits() = runBlocking {
        val left = Repository(database())
        val right = Repository(database())
        val first = session()
        val second = session(start = 4_000_000)
        left.saveSession(first)
        right.saveSession(second)
        val lm = left.sync.joinManifest()
        val rm = right.sync.joinManifest()
        assertEquals(lm, JoinManifest.read(lm.json()))
        val approval = mergeApprovalStamp("paired-devices", lm, rm)
        assertEquals(approval, mergeApprovalStamp("paired-devices", rm, lm))
        assertNotEquals(approval, mergeApprovalStamp("other-relationship", lm, rm))
        assertEquals(JoinCounts(1, 1, 0, 0, 0), lm.compare(rm))
        left.saveSession(first.copy(notes = "Edited after the review"))
        assertNotEquals(approval, mergeApprovalStamp("paired-devices", left.sync.joinManifest(), rm))
        assertTrue(runCatching { left.sync.adoptReviewedMerge("new-dataset", lm.stamp) }.isFailure)
        assertFalse(left.sync.localState().linked)
        assertEquals("Edited after the review", left.dao.allSessions().single().notes)

        left.sync.adoptReviewedMerge("new-dataset", left.sync.joinManifest().stamp)
        right.sync.adoptReviewedMerge("new-dataset", rm.stamp)
        exchange(left, right)
        assertEquals(setOf(first.id, second.id), left.dao.allSessions().map(Session::id).toSet())
        assertEquals(left.dao.allSessions(), right.dao.allSessions())
    }

    @Test fun replacementPreservesSourceLedgerAndRejectsAStaleRecipientReview() = runBlocking {
        val source = Repository(database())
        val recipient = Repository(database())
        val initial = session(start = 1_000_000)
        val removed = session(start = 5_000_000)
        val localOnly = session(start = 9_000_000)
        source.saveSession(initial)
        source.saveSession(removed)
        source.deleteSession(removed.id)
        source.addBag(Allocation(90_000, "Fridge", 4), 2_000_000)
        val bag = source.dao.allBags().single()
        val feeding = Feeding(start = 4_000_000, total = 29_000)
        source.saveFeeding(feeding, listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 32_000)))
        val withdrawal = source.feeding.allWithdrawals().single()
        recipient.saveSession(localOnly)
        val reviewedSource = source.sync.joinManifest()
        val stale = recipient.sync.joinManifest()
        recipient.saveSession(localOnly.copy(notes = "Unsent edit after approval"))
        val reviewedRecipient = recipient.sync.joinManifest()
        val replacement = source.sync.startReviewedReplacement("replacement", reviewedSource)

        assertTrue(runCatching {
            recipient.sync.installReviewedReplacement(replacement, "replacement", stale, reviewedSource)
        }.isFailure)
        assertFalse(recipient.sync.localState().linked)
        assertEquals("Unsent edit after approval", recipient.dao.session(localOnly.id)?.notes)
        assertTrue(runCatching {
            recipient.sync.installReviewedReplacement(replacement.copy(payload = "{}"), "replacement",
                reviewedRecipient, reviewedSource)
        }.isFailure)
        recipient.sync.installReviewedReplacement(replacement, "replacement", reviewedRecipient, reviewedSource)
        assertEquals(source.sync.progress(), recipient.sync.progress())
        assertEquals(listOf(initial), source.dao.allSessions())
        assertEquals(listOf(initial), recipient.dao.allSessions())
        assertEquals(listOf(withdrawal), recipient.feeding.allWithdrawals())
        assertEquals(58_000L, recipient.dao.remaining(bag.id))
        assertEquals(setOf(removed.id), recipient.dao.deletions().map { it.id }.toSet())
        assertEquals(listOf("checkpoint"), recipient.sync.groups().map { it.kind })
    }

    @Test fun largeJoinReviewIsBoundedAndStillBindsEveryReviewedRow() {
        val replica = SyncLocal(replica = "reviewer", epoch = "initial", dataset = "review")
        val rows = List(900) { index ->
            SyncRow("sessions", SyncRows.key("sessions", "session-$index"),
                org.json.JSONObject().put("id", "session-$index").put("note", "synthetic".repeat(32)).toString())
        }
        val manifest = JoinManifest.from(replica, rows)
        assertEquals(manifest, JoinManifest.read(manifest.json()))
        assertTrue(manifest.json().toString().encodeToByteArray().size < 1024)
        assertTrue(manifest.matches(rows))
        assertFalse(manifest.matches(rows.dropLast(1)))
        assertNotEquals(manifest.stamp, JoinManifest.from(replica, rows.dropLast(1)).stamp)
    }

    @Test fun initialMergeKeepsUnrelatedRecordsAndReviewsAnOldDeletedCopy() = runBlocking {
        val first = Repository(database())
        val second = Repository(database())
        val deleted = session()
        val independent = session(start = 8_000_000)
        first.saveSession(deleted)
        first.deleteSession(deleted.id)
        second.saveSession(deleted)
        second.saveSession(independent)
        first.sync.adoptReviewedMerge("merged", first.sync.joinManifest().stamp)
        second.sync.adoptReviewedMerge("merged", second.sync.joinManifest().stamp)
        exchange(first, second)
        for (repo in listOf(first, second)) {
            assertEquals(independent, repo.dao.session(independent.id))
            assertNull(repo.dao.session(deleted.id))
            assertTrue(repo.db.syncDao().allConflicts().any { it.kind == "DELETE_EDIT" })
        }
    }

    @Test fun initialMergeCanJoinAnEmptyHistoryWithoutCopyingAnythingBeforeApproval() = runBlocking {
        val populated = Repository(database())
        val empty = Repository(database())
        val record = session()
        populated.saveSession(record)
        val local = empty.sync.joinManifest()
        val remote = populated.sync.joinManifest()
        assertEquals(JoinCounts(0, 1, 0, 0, 0), local.compare(remote))
        assertNull(empty.dao.session(record.id))
        assertFalse(empty.sync.localState().linked)

        populated.sync.adoptReviewedMerge("empty-join", remote.stamp)
        empty.sync.adoptReviewedMerge("empty-join", local.stamp)
        exchange(populated, empty)
        assertEquals(listOf(record), empty.dao.allSessions())
        assertEquals(populated.sync.progress(), empty.sync.progress())
    }

    @Test fun peerStateCoverageRequiresTheCompleteAuthenticatedCutAndExactDigests() = runBlocking {
        val left = Repository(database())
        val right = Repository(database())
        pair(left, right)
        left.saveSession(session())
        left.saveSession(session(start = 4_000_000))
        val cutoff = left.sync.progress()
        val operations = left.sync.groups()
        right.sync.receive(operations.last())
        assertFalse(right.sync.covers(cutoff))
        right.sync.receive(operations.first())
        assertTrue(right.sync.covers(cutoff))
        assertFalse(right.sync.covers(cutoff.copy(tips = emptyMap())))
        assertFalse(right.sync.covers(cutoff.copy(complete = false)))
        assertFalse(right.sync.covers(cutoff.copy(dataset = "unrelated")))
        right.saveSession(session(start = 8_000_000))
        assertTrue(right.sync.covers(cutoff))
    }

    @Test fun compactedReplicaRecoversDeletionAndInventoryAcrossRestart() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        val staleName = "sync-stale-${UUID.randomUUID()}.db"
        val staleDb = database(staleName)
        val stale = Repository(staleDb)
        pair(a, b)
        stale.sync.adoptDataset(a.sync.localState().dataset)
        val deleted = session().copy(notes = "Synthetic deleted content")
        a.saveSession(deleted)
        a.addBag(Allocation(100000, "Fridge", 4), 1000)
        val bag = a.dao.allBags().single()
        a.saveFeeding(Feeding(start = 200000, total = 30000),
            listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 40000)))
        val old = a.sync.groups()
        stale.sync.receive(old.first())
        a.deleteSession(deleted.id)
        exchange(a, b)
        val candidate = a.sync.checkpointCandidate()
        assertEquals(candidate, b.sync.checkpointCandidate())
        assertTrue(runCatching { a.sync.compact("wrong-digest") }.isFailure)
        assertEquals(candidate, a.sync.compact(candidate.digest))
        assertEquals(candidate, b.sync.compact(candidate.digest))
        assertEquals(listOf(candidate), a.sync.groups())
        assertEquals(candidate, a.sync.retainedCheckpoint())
        assertFalse(candidate.payload.contains("Synthetic deleted content"))
        assertTrue(runCatching { a.sync.changesSince(emptyMap(), 4) }.isFailure)
        staleDb.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER reject_checkpoint BEFORE INSERT ON sync_groups
            WHEN NEW.kind = 'checkpoint' BEGIN SELECT RAISE(ABORT, 'synthetic crash'); END
        """.trimIndent())
        assertTrue(runCatching { stale.sync.recoverCheckpoint(candidate) }.isFailure)
        assertEquals(old.first(), stale.sync.groups().single())
        assertEquals(deleted, stale.dao.session(deleted.id))
        staleDb.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_checkpoint")
        stale.sync.recoverCheckpoint(candidate)
        staleDb.close()
        val recovered = Repository(database(staleName))
        assertNull(recovered.dao.session(deleted.id))
        assertTrue(recovered.dao.isDeleted("session", deleted.id))
        assertEquals(60000L, recovered.dao.remaining(bag.id))
        old.forEach { assertEquals("applied", a.sync.receive(it).outcome) }
        assertTrue(runCatching { recovered.sync.receive(old.last()) }.isFailure)
        assertEquals(60000L, recovered.dao.remaining(bag.id))
        a.useBag(bag.id, 10000, "Feeding", 800000, "")
        val cursor = recovered.sync.contiguous(recovered.sync.groups())
        val tail = a.sync.changesSince(cursor, 1).single()
        repeat(2) { recovered.sync.receive(tail) }
        assertEquals(50000L, recovered.dao.remaining(bag.id))
        assertEquals(a.dao.allMovements().toSet(), recovered.dao.allMovements().toSet())
        assertEquals(a.feeding.allFeedings(), recovered.feeding.allFeedings())
        assertTrue(recovered.sync.missing().values.all { it.isEmpty() })
    }

    @Test fun recoveryRetainsUnsentWorkAndRequiresExactCurrentAcknowledgement() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        a.saveSession(session("shared"))
        val candidate = a.sync.checkpointCandidate()
        val unsent = session("unsent", 8000000)
        b.saveSession(unsent)
        b.sync.receive(a.sync.groups().single())
        assertTrue(runCatching { b.sync.recoverCheckpoint(candidate) }.isFailure)
        assertEquals(unsent, b.dao.session(unsent.id))
        a.saveSession(session("new", 12000000))
        assertTrue(runCatching { a.sync.compact(candidate.digest) }.isFailure)
        assertEquals(2, a.dao.allSessions().size)
    }

    @Test fun recoveryAppliesADurablyBufferedTailWithoutRepeatingInventory() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        a.addBag(Allocation(100000, "Fridge", 4), 1000)
        val bag = a.dao.allBags().single()
        val checkpoint = a.sync.checkpointCandidate()
        a.sync.compact(checkpoint.digest)
        a.useBag(bag.id, 20000, "Feeding", 300000, "")
        val withdrawal = a.sync.groups().single { it.kind != "checkpoint" }
        assertEquals("pending-dependency", b.sync.receive(withdrawal).outcome)
        assertNull(b.dao.bag(bag.id))
        b.sync.recoverCheckpoint(checkpoint)
        assertEquals(80000L, b.dao.remaining(bag.id))
        assertEquals("applied", b.sync.receive(withdrawal).outcome)
        assertEquals(2, b.dao.allMovements().size)
    }

    @Test fun recoveringACoveredWriterCounterNeverReusesItsOldSequence() = runBlocking {
        val a = Repository(database())
        val previousInstance = Repository(database())
        pair(a, previousInstance)
        val oldIdentity = a.sync.localState()
        a.saveSession(session())
        val first = a.sync.groups().single()
        previousInstance.sync.receive(first)
        previousInstance.db.syncDao().local(oldIdentity.copy(sequence = first.sequence))
        a.saveSession(session(start = 9000000))
        val cut = a.sync.checkpointCandidate()
        a.sync.compact(cut.digest)
        previousInstance.sync.recoverCheckpoint(cut)
        assertEquals(2L, previousInstance.sync.localState().sequence)
        previousInstance.saveSession(session(start = 18000000))
        val next = previousInstance.sync.groups().single { it.kind != "checkpoint" }
        assertEquals(3L, next.sequence)
        // A stale instance can resume its writer, but two concurrently active instances
        // of the same replica cannot accept each other's newly authored operations.
        assertTrue(runCatching { a.sync.receive(next) }.isFailure)
        assertEquals(2, a.dao.allSessions().size)
        val independentPeer = Repository(database())
        independentPeer.sync.adoptDataset(oldIdentity.dataset)
        independentPeer.sync.recoverCheckpoint(cut)
        assertEquals("applied", independentPeer.sync.receive(next).outcome)
        assertEquals(independentPeer.dao.allSessions().toSet(), previousInstance.dao.allSessions().toSet())
    }

    @Test fun linkedRestoreAfterCompactionRequiresResolution() = runBlocking {
        val source = Repository(database())
        val peer = Repository(database())
        val settings = SettingsStore(context)
        pair(source, peer)
        val saved = session()
        source.saveSession(saved, listOf(Allocation(60000, "Fridge", 4)))
        val bag = source.dao.allBags().single()
        source.useBag(bag.id, 10000, "Feeding", saved.end + 1000, "")
        val oldBackup = Backup(source, settings).export()
        source.deleteSession(saved.id, deleteLinkedBags = true)
        exchange(source, peer)
        val cut = source.sync.checkpointCandidate()
        source.sync.compact(cut.digest)
        peer.sync.compact(cut.digest)

        Backup(source, settings).import(oldBackup, sharedConfirmed = true)
        assertNull(source.dao.session(saved.id))
        assertTrue(source.db.syncDao().allConflicts().isEmpty())
        val event = newId()
        Backup(source, settings).import(oldBackup, sharedConfirmed = true, restoreDeleted = true, importEventId = event)
        source.sync.changesSince(org.json.JSONObject(cut.context).let { clock ->
            clock.keys().asSequence().associateWith(clock::getLong)
        }, 64).forEach { peer.sync.receive(it) }
        assertNull(peer.dao.session(saved.id))
        assertNull(peer.dao.bag(bag.id))
        val conflict = peer.db.syncDao().allConflicts().single { it.kind == "DELETE_EDIT" }
        peer.sync.selectVersion(conflict.id, "${conflict.id}:accept-backup")
        source.sync.receive(peer.sync.groups().last { it.kind == "resolution" })
        assertEquals(saved, source.dao.session(saved.id))
        assertEquals(saved, peer.dao.session(saved.id))
        assertFalse(source.dao.isDeleted("session", saved.id))
        assertEquals(saved.id, peer.dao.bag(bag.id)?.sourceSession)
        assertEquals(50000L, peer.dao.remaining(bag.id))
        assertEquals(source.dao.allMovements().toSet(), peer.dao.allMovements().toSet())
        assertEquals(2, peer.dao.allMovements().size)
        assertTrue(source.db.syncDao().allConflicts().isEmpty())
    }

    @Test fun compactedBackupMergeDoesNotOverwriteCurrentVersion() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        val saved = session()
        a.saveSession(saved)
        val backup = Backup(a, SettingsStore(context))
        val old = backup.export()
        val changed = saved.copy(notes = "Synthetic newer note")
        a.saveSession(changed)
        exchange(a, b)
        val cut = a.sync.checkpointCandidate()
        a.sync.compact(cut.digest)
        b.sync.compact(cut.digest)
        repeat(2) { backup.import(old, sharedConfirmed = true) }
        assertEquals(changed, a.dao.session(saved.id))
        val review = a.db.syncDao().allConflicts().single()
        assertEquals("STRUCTURAL", review.kind)
        a.sync.selectVersion(review.id, "${review.id}:retain-current")
        val clock = org.json.JSONObject(cut.context)
        a.sync.changesSince(clock.keys().asSequence().associateWith(clock::getLong), 64)
            .forEach { b.sync.receive(it) }
        assertEquals(changed, b.dao.session(saved.id))
        assertTrue(b.db.syncDao().allConflicts().isEmpty())
    }

    @Test fun longPersistedHistorySupportsBoundedBatchesAndCompaction() = runBlocking {
        val repo = Repository(database())
        val original = session("long-history-first")
        repo.saveSession(original)
        val template = requireNotNull(SyncRows.read(repo.db, "sessions").single().value)
        val local = repo.sync.localState()
        val origin = "${local.replica}/${local.epoch}"
        // Populate a synthetic history in a single disk transaction, then exercise real replay.
        repo.db.withTransaction {
            for (sequence in 2L..2500L) {
                val id = "synthetic-history-$sequence"
                val clock = stableJson(org.json.JSONObject().put(origin, sequence - 1))
                val offset = sequence * 7200000L
                val content = org.json.JSONObject(template).put("id", id)
                    .put("start", original.start + offset).put("end", original.end + offset)
                val row = SyncRow("sessions", SyncRows.key("sessions", id), stableJson(content))
                val payload = stableJson(org.json.JSONArray(listOf(row.json())))
                repo.db.syncDao().group(SyncGroup(id, local.dataset, origin, sequence, clock, payload, id))
            }
            repo.db.syncDao().local(local.copy(sequence = 2500))
        }
        repo.sync.audit()
        assertEquals(2500, repo.dao.allSessions().size)
        assertTrue(repo.db.syncDao().allConflicts().isEmpty())
        assertEquals((2401L..2464L).toList(), repo.sync.changesSince(mapOf(origin to 2400L), 64).map { it.sequence })
        assertTrue(repo.sync.missing().values.all { it.isEmpty() })
        val candidate = repo.sync.checkpointCandidate()
        repo.sync.compact(candidate.digest)
        repo.saveSession(session(start = 7200000L))
        assertEquals(2501, repo.dao.allSessions().size)
        assertEquals(2501L, repo.sync.changesSince(mapOf(origin to 2500L), 1).single().sequence)
    }

    @Test fun sparseHistoryGapsDoNotNeedToExpandEverySequence() = runBlocking {
        val repo = Repository(database())
        val local = repo.sync.localState()
        repo.db.syncDao().group(SyncGroup("synthetic-high", local.dataset, "synthetic-origin",
            10_000_000_000L, "{}", "[]", "synthetic-digest"))
        assertEquals(listOf(1L..9_999_999_999L), repo.sync.missingRanges()["synthetic-origin"])
        assertTrue(runCatching { repo.sync.missing() }.isFailure)
    }

    @Test fun progressRequiresAppliedPrefixesAndAnchorsRetainedCheckpoints() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        repeat(3) { a.saveSession(session(start = 1000000 + it * 4000000L)) }
        val groups = a.sync.groups()
        assertEquals("pending-dependency", b.sync.receive(groups.last()).outcome)
        assertFalse(b.sync.progress().complete)
        assertTrue(b.sync.progress().through.isEmpty())

        groups.dropLast(1).forEach { b.sync.receive(it) }
        val tip = groups.last()
        assertEquals(mapOf(tip.origin to tip.digest), b.sync.progress().tips)
        assertEquals(a.sync.progress(), b.sync.progress())
        val cut = a.sync.checkpointCandidate()
        a.sync.compact(cut.digest)
        assertNotEquals(a.sync.progress(), b.sync.progress())
        b.sync.compact(cut.digest)
        assertEquals(a.sync.progress(), b.sync.progress())
        assertEquals(cut.digest, b.sync.progress().checkpoint)
        assertTrue(b.sync.progress().complete)
    }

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
        backup.import(text, importEventId = event, sharedConfirmed = true)
        val written = target.sync.groups()
        backup.import(text, importEventId = event, sharedConfirmed = true)
        assertEquals("a replay adds nothing", written, target.sync.groups())
        exchange(target, peer)
        assertEquals(saved, peer.dao.session(saved.id))
        assertEquals(event, peer.db.syncDao().imports().single().id)
        assertTrue(written.any { it.importEvent == event })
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

    @Test fun compactedCoupledAllocationsRemainHeldUntilOneCorrectionConverges() = runBlocking {
        val a = Repository(database())
        val b = Repository(database())
        pair(a, b)
        a.addBag(Allocation(100000, "Fridge", 4), 1000)
        a.addBag(Allocation(80000, "Freezer", 4), 2000)
        val (primary, secondary) = a.dao.allBags().sortedBy { it.number }
        a.saveFeeding(Feeding(start = 200000, total = 90000), listOf(
            FeedingWithdrawalRequest(bagId = primary.id, amount = 75000),
            FeedingWithdrawalRequest(bagId = secondary.id, amount = 15000),
        ))
        exchange(a, b)
        val cut = a.sync.checkpointCandidate()
        a.sync.compact(cut.digest)
        b.sync.compact(cut.digest)
        a.useBag(primary.id, 20000, "Feeding", 500000, "")
        b.useBag(primary.id, 20000, "Feeding", 1000000, "")
        val aClaim = a.sync.groups().single { it.kind != "checkpoint" }
        val bClaim = b.sync.groups().single { it.kind != "checkpoint" }
        repeat(2) {
            a.sync.receive(bClaim)
            b.sync.receive(aClaim)
        }
        val hold = a.db.syncDao().allConflicts().single { it.kind == "INVENTORY" }
        assertEquals(hold, b.db.syncDao().allConflicts().single { it.kind == "INVENTORY" })
        assertTrue(a.db.syncDao().held(secondary.id))
        assertTrue(b.db.syncDao().held(secondary.id))
        val claim = a.dao.allMovements().single { it.time == 1000000L }
        a.correctWithdrawal(hold.id, claim.id, 5000)
        val resolution = a.sync.groups().single { it.kind == "resolution" }
        repeat(2) { b.sync.receive(resolution) }
        for (replica in listOf(a, b)) {
            assertEquals(0L, replica.dao.remaining(primary.id))
            assertEquals(65000L, replica.dao.remaining(secondary.id))
            assertFalse(replica.db.syncDao().held(secondary.id))
            assertEquals(1, replica.db.syncDao().corrections().size)
            assertEquals(90000L, replica.feeding.allFeedings().single().total)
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
