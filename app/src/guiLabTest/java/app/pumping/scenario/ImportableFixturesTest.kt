package app.pumping.scenario

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.pumping.PumpingApp
import app.pumping.data.*
import app.pumping.sync.SyncConflict
import app.pumping.sync.SyncRow
import app.pumping.sync.correctWithdrawal
import app.pumping.sync.mergeDuplicateFeedings
import app.pumping.sync.mergeDuplicateSessions
import app.pumping.sync.stableJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Followup 19: ordinary native backups of the invented followup 18 data (docs/gui/OWNER_TEST_FIXTURES.md). Files come
 * from the application's own exporter and are checked through its own importer, using Replace as the owner would.
 *
 * Set PUMPING_FIXTURE_DIR to also write them (PUMPING_FIXTURE_ANCHOR: day 0, by default yesterday). Bag and movement
 * IDs are random by design, so a regenerated file has the same records but different bytes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class ImportableFixturesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val folder = File(System.getProperty("java.io.tmpdir"), "importable-${System.nanoTime()}").apply { mkdirs() }
    private val opened = mutableListOf<PumpDatabase>()
    private val scopes = mutableListOf<CoroutineScope>()
    private val zone = ZoneId.of("America/Chicago")
    private val anchor = System.getenv("PUMPING_FIXTURE_ANCHOR")?.let(LocalDate::parse) ?: LocalDate.now(zone).minusDays(1)

    @After fun close() {
        opened.forEach { it.close() }
        scopes.forEach { it.cancel() }
        folder.deleteRecursively()
    }

    private class Store(val repo: Repository, val settings: SettingsStore, val file: File)

    private fun store(): Store {
        val n = opened.size
        val file = File(folder, "$n.db")
        val repo = Repository(ConflictScenarios.peer(context, file).also { opened += it })
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { scopes += it }
        return Store(repo, SettingsStore(context, repo.dao, PreferenceDataStoreFactory.create(scope = scope) { File(folder, "$n.preferences_pb") }), file)
    }

    private suspend fun reviews(repo: Repository) = repo.db.syncDao().allConflicts()

    /** What the owner does: Replace, with "Restore supported preferences" on. */
    private suspend fun replace(text: String): Store =
        store().also { Backup(it.repo, it.settings).import(text, applyLegacySettings = true, replace = true, replaceConfirmed = true) }

    private suspend fun write(name: String, text: String, source: Repository) {
        val target = System.getenv("PUMPING_FIXTURE_DIR")?.let(::File) ?: return
        if (Build.VERSION.SDK_INT != 35) return // one writer
        target.mkdirs()
        File(target, "$name.json").writeText(text)
        val remaining = source.dao.allBags().associate { "#${it.number} ${it.location}" + (it.sourceSession?.let { s -> " from $s" } ?: "") to source.dao.remaining(it.id) / 1000 }
        File(target, "$name.expected.txt").writeText(buildString {
            appendLine("anchor $anchor zone $zone")
            appendLine("sessions ${source.dao.allSessions().size} feedings ${source.feeding.allFeedings().size} bags ${source.dao.allBags().size} " +
                "movements ${source.dao.allMovements().size} withdrawals ${source.feeding.allWithdrawals().size} phases ${source.dao.allPhases().size} " +
                "pumps ${source.dao.allPumpProfiles().size} formulas ${source.feeding.allFormulas().size} deletions ${source.dao.deletions().size}")
            appendLine("pumped mL ${source.dao.allSessions().sumOf { it.volume } / 1000}; fed mL ${source.feeding.allFeedings().sumOf { it.total } / 1000}")
            appendLine("bags mL $remaining")
            reviews(source).forEach { appendLine("review ${it.kind} | ${it.summary} | ${it.data}") }
        })
    }

    private suspend fun conflictSource(set: ConflictScenarios.Set): Pair<Store, List<ConflictScenarios.Expected>> {
        val a = store()
        val expected = ConflictScenarios.prepare(set, a.repo, store().repo, a.settings, anchor, zone)
        if (set == ConflictScenarios.Set.STASH) {
            // The delivered file 4 was made before PT-0045 was fixed, so its allocation review was corrected first, as a
            // user would: the pump really measured 190 mL, which covers both devices' bags.
            val c9 = requireNotNull(a.repo.dao.session("fx2-c9-pump"))
            a.repo.saveSession(c9.copy(volume = FullTrackingDataset.ml(190)))
        }
        return a to expected.filterNot { set == ConflictScenarios.Set.STASH && it.code == "C9" }
    }

    @Test fun fullHistoryRestoresRecordsAndSupportedPreferences() = runBlocking {
        val source = store()
        val result = FullTrackingDataset.generate(source.repo, source.settings, FullTrackingDataset.Options(anchor, zone))
        val text = Backup(source.repo, source.settings).export()
        val target = replace(text)
        assertSameRecords(recordProjection(source.repo), recordProjection(target.repo))
        assertEquals(result.totalPumped, target.repo.dao.allSessions().sumOf { it.volume })
        assertTrue(reviews(target.repo).isEmpty())
        val s = target.settings.settings.first()
        assertEquals(listOf("mL", "mL", "mL", "mL"), listOf(s.displayUnit, s.pumpingInputUnit, s.feedingInputUnit, s.stashInputUnit))
        assertTrue(s.deep); assertEquals("30", s.savingsPerLiter)
        assertEquals(listOf(4, 180, 365), listOf(s.fridgeDays, s.freezerDays, s.deepDays))
        assertEquals("Demo baby", s.child)
        assertFalse("24-hour time is not part of a backup", s.clock24)
        write("pumping-fixture-full-six-weeks", text, source.repo)
    }

    @Test fun conflictBackupsRestoreTheSameReviews() = runBlocking {
        for (set in ConflictScenarios.Set.entries) {
            val (source, expected) = conflictSource(set)
            val text = Backup(source.repo, source.settings).export()
            val target = replace(text)
            val restored = reviews(target.repo)
            // The restored rows also carry each complete alternative, so only identity and meaning are compared.
            fun identity(all: List<SyncConflict>) = all.map { listOf(it.id, it.kind, it.summary) }.toSet()
            assertEquals(set.id, identity(reviews(source.repo)), identity(restored))
            assertSameRecords(recordProjection(source.repo), recordProjection(target.repo))
            for (e in expected) assertTrue("${set.id} ${e.code}: ${restored.map { it.kind to it.summary }}",
                restored.any { it.kind == e.kind && it.summary.contains(e.summary) && (it.data.contains(e.marker) || it.bags.contains(e.marker) || e.code == "C14") })
            // Restoring with Replace is still one operation, so one overdrawn bag holds every imported bag, not only itself (PT-0046).
            if (set == ConflictScenarios.Set.STASH) {
                assertEquals(1, source.repo.dao.allBags().count { source.repo.db.syncDao().held(it.id) })
                assertTrue(target.repo.dao.allBags().all { target.repo.db.syncDao().held(it.id) })
            }
            assertFalse("a restored dataset is not linked to any device", target.repo.sync.localState().linked)
            write("pumping-fixture-${set.id}", text, source.repo)
        }
    }

    /** PT-0046 does not happen when the same file is merged while paired: each imported record is a change of its own. */
    @Test fun aPairedImportHoldsOnlyTheBagInQuestion() = runBlocking {
        val (source, _) = conflictSource(ConflictScenarios.Set.STASH)
        val text = Backup(source.repo, source.settings).export()
        val target = store(); target.repo.sync.adoptDataset("paired")
        Backup(target.repo, target.settings).import(text, sharedConfirmed = true)
        fun held(repo: Repository) = runBlocking { repo.dao.allBags().filter { repo.db.syncDao().held(it.id) }.map { it.id } }
        assertEquals(6, target.repo.dao.allBags().size); assertEquals(held(source.repo), held(target.repo)); assertEquals(1, held(target.repo).size)
    }

    private suspend fun resolve(repo: Repository, c: SyncConflict, choice: Int) {
        val data = JSONObject(c.data)
        when {
            c.kind in listOf("STRUCTURAL", "DELETE_EDIT", "RESOLUTION") ->
                repo.sync.selectVersion(c.id, data.getJSONArray("groups").getString(choice))
            c.summary.contains("duplicate pumps") -> repo.mergeDuplicateSessions(c.id, data.getJSONArray("ids").getString(choice))
            c.summary.contains("duplicate feeds") -> repo.mergeDuplicateFeedings(c.id, data.getJSONArray("ids").getString(choice))
            c.kind == "INVENTORY" -> {
                assertTrue(runCatching { repo.sync.keepBoth(c.id) }.isFailure)
                val w = repo.feeding.allWithdrawals().single { it.id == "fx2-c8-w-b" }
                repo.correctWithdrawal(c.id, requireNotNull(w.movementId), 40_000)
            }
            c.summary.contains("numerical label") -> {
                val row = SyncRow.from(data.getJSONArray("rows").getJSONObject(choice))
                val next = repo.dao.allBags().maxOf { it.number } + 1
                repo.sync.manual(c.id, listOf(row.copy(value = stableJson(JSONObject(row.value!!).put("number", next)))))
            }
            else -> repo.sync.keepBoth(c.id)
        }
    }

    /** Every restored review can be resolved with the real handlers, either way, and stays resolved after a restart. */
    @Test fun restoredReviewsResolveAndStayResolved() = runBlocking {
        for (set in ConflictScenarios.Set.entries) for (choice in 0..1) {
            val (source, _) = conflictSource(set)
            val target = replace(Backup(source.repo, source.settings).export())
            var steps = 0
            while (true) {
                val next = reviews(target.repo).firstOrNull() ?: break
                assertTrue("${set.id} does not settle", steps++ < 20)
                resolve(target.repo, next, choice)
                assertTrue("${set.id}: ${next.summary} returned", reviews(target.repo).none { it.id == next.id })
            }
            val index = opened.indexOf(target.repo.db)
            opened[index].close()
            val reopened = Repository(ConflictScenarios.peer(context, target.file).also { opened[index] = it })
            reopened.sync.groups()
            assertTrue(set.id, reviews(reopened).isEmpty())
            replace(Backup(reopened, store().settings).export()).let { assertTrue(set.id, reviews(it.repo).isEmpty()) }
        }
    }

    /** The files delivered to the owner, when PUMPING_DELIVERED_FIXTURES names their folder; otherwise skipped. */
    @Test fun deliveredFilesImportWithTheirDocumentedCounts() = runBlocking {
        val dir = System.getenv("PUMPING_DELIVERED_FIXTURES")
        org.junit.Assume.assumeTrue(dir != null)
        // Pumps, feeds, bags, open reviews.
        val expected = mapOf("1-full-history" to listOf(92, 129, 11, 0), "2-conflict-records" to listOf(6, 1, 0, 7),
            "3-conflict-routine" to listOf(1, 0, 0, 1), "4-conflict-stash" to listOf(1, 2, 6, 4), "5-duplicates" to listOf(2, 2, 1, 2),
            "6-resolutions" to listOf(1, 0, 0, 3), "7-false-pt0032" to listOf(0, 0, 0, 1))
        for ((name, counts) in expected) {
            val target = replace(File(dir, "$name.json").readText()).repo
            assertEquals(name, counts, listOf(target.dao.allSessions().size, target.feeding.allFeedings().size,
                target.dao.allBags().size, reviews(target).size))
        }
    }

    /** PT-0045: the whole Stash set, with its allocation review open, comes back with the same reviews and records. */
    @Test fun openAllocationReviewIsRestorable() = runBlocking {
        val a = store()
        ConflictScenarios.prepare(ConflictScenarios.Set.STASH, a.repo, store().repo, a.settings, anchor, zone)
        assertTrue(reviews(a.repo).any { it.kind == "ALLOCATION" })
        val target = replace(Backup(a.repo, a.settings).export())
        assertSameRecords(recordProjection(a.repo), recordProjection(target.repo))
        assertEquals(reviews(a.repo).map { it.id }.toSet(), reviews(target.repo).map { it.id }.toSet())
    }

    /**
     * Importing the same backup on two devices gives equal records but no common history. Joining them with Merge makes
     * two concurrent baselines, so an edit on one device only is reported as competing with the untouched record.
     */
    @Test fun independentImportsHaveNoCommonHistory() = runBlocking {
        val source = store()
        FullTrackingDataset.generate(source.repo, source.settings, FullTrackingDataset.Options(anchor, zone))
        val text = Backup(source.repo, source.settings).export()
        val a = replace(text).repo
        val b = replace(text).repo
        val edited = requireNotNull(a.dao.session("fx1-s-d0-0"))
        a.saveSession(edited.copy(notes = "Edited on A only"))
        for (replica in listOf(a, b)) replica.sync.adoptReviewedMerge("fx3-merged", replica.sync.joinManifest().stamp)
        ConflictScenarios.exchange(a, b)
        val found = reviews(a)
        assertEquals("one-sided edit", 1, found.count { it.data.contains("Edited on A only") })
        // The two unchanged power-pump routines are the PT-0032 false reviews.
        assertEquals(2, found.count { it.summary == "Competing power-pump routines" })
        assertEquals(3, found.size)
    }

    /** One import, shared with Replace, is a real common baseline: only edits made on both devices compete. */
    @Test fun oneImportSharedWithReplaceIsACommonBaseline() = runBlocking {
        val source = store()
        FullTrackingDataset.generate(source.repo, source.settings, FullTrackingDataset.Options(anchor, zone))
        val a = replace(Backup(source.repo, source.settings).export()).repo
        val b = store().repo
        val fromA = a.sync.joinManifest()
        val fromB = b.sync.joinManifest()
        val checkpoint = a.sync.startReviewedReplacement("fx3-shared", fromA)
        b.sync.installReviewedReplacement(checkpoint, "fx3-shared", fromB, fromA)
        assertSameRecords(recordProjection(a), recordProjection(b))
        assertTrue(reviews(a).isEmpty() && reviews(b).isEmpty())

        // The owner guide's offline edits (OWNER_TEST_FIXTURES.md §4), A then B.
        val ml = FullTrackingDataset::ml
        suspend fun pump(repo: Repository, id: String) = requireNotNull(repo.dao.session(id))
        a.saveSession(pump(a, "fx1-s-d0-0").copy(volume = ml(85)))
        b.saveSession(pump(b, "fx1-s-d0-0").copy(volume = ml(90)))
        a.saveSession(pump(a, "fx1-s-d0-1").copy(notes = "Edited on A"))
        b.deleteSession("fx1-s-d0-1")
        val feed = requireNotNull(a.feeding.feeding("fx1-f-d0-3"))
        a.saveFeeding(feed.copy(total = ml(100)))
        b.saveFeeding(feed.copy(total = ml(120)))
        val bag = a.dao.allBags().single { it.number == 10 }.id
        val noon = anchor.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        a.useBag(bag, ml(40), "Donation", noon, "")
        b.useBag(bag, ml(40), "Other", noon, "")
        val late = anchor.atTime(22, 0).atZone(zone).toInstant().toEpochMilli()
        for (replica in listOf(a, b)) replica.saveSession(Session(start = late, end = late + 1_200_000, activeSeconds = 1200, volume = ml(100)))
        val linked = pump(a, "fx1-s-d1-1") // 150 mL, of which 140 mL is already stored
        a.saveSession(linked, listOf(Allocation(ml(10), "Fridge", 4)))
        b.saveSession(linked, listOf(Allocation(ml(10), "Freezer", 180)))
        a.saveSession(pump(a, "fx1-s-d0-2").copy(notes = "Edited on A only"))
        exchangeOperations(a, b)
        val expected = listOf("ALLOCATION Linked bags exceed measured pump output", "DELETE_EDIT Competing changes need review",
            "INVENTORY Bag #10 inventory needs reconciliation", "SEMANTIC Bags share a numerical label",
            "SEMANTIC Possible duplicate pumps · Pump times overlap", "STRUCTURAL Competing changes need review", "STRUCTURAL Competing changes need review")
        for (replica in listOf(a, b)) {
            assertEquals(expected, reviews(replica).map { "${it.kind} ${it.summary}" }.sorted())
            assertTrue(reviews(replica).none { it.data.contains("fx1-s-d0-2") })
            assertEquals("Edited on A only", pump(replica, "fx1-s-d0-2").notes)
        }
        val review = reviews(a).single { it.data.contains("fx1-s-d0-0") }
        a.sync.selectVersion(review.id, JSONObject(review.data).getJSONArray("groups").getString(0))
        exchangeOperations(a, b)
        for (replica in listOf(a, b)) assertEquals(6, reviews(replica).size)
        assertSameRecords(recordProjection(a), recordProjection(b))
    }

    /** Checkpoints are installed, never delivered as operations. */
    private suspend fun exchangeOperations(a: Repository, b: Repository) = repeat(2) {
        a.sync.groups().filter { it.kind != "checkpoint" }.forEach { b.sync.receive(it) }
        b.sync.groups().filter { it.kind != "checkpoint" }.forEach { a.sync.receive(it) }
    }
}
