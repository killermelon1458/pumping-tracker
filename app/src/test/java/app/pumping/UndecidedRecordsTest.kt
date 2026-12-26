package app.pumping

import app.pumping.data.*
import app.pumping.domain.*
import app.pumping.sync.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Followup 24, PT-0053: two phones pair by Merge and hold different versions of a saved pump, formula, pump or feed. Until
 * someone decides, one version is shown and nothing that uses it disappears.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class UndecidedRecordsTest {
    private val stores = PairedStores()
    @After fun close() = stores.close()

    private val day = 86_400_000L
    private fun saved(notes: String, archived: Boolean = false, id: String = "p") = PumpProfile(id, nickname = "Hand $id", notes = notes, archived = archived)
    private fun formula(notes: String, updated: Long) = FormulaProfile("f", "Formula", notes = notes, created = 1, updated = updated)
    private fun pump(id: String, d: Int, profile: String? = "p", notes: String = "") =
        Session(id, d * day, d * day + 1_200_000, 1200, 100_000, notes = notes, created = 1, updated = 1, pumpProfileId = profile)
    private fun feed(id: String, d: Int, notes: String = "", profile: String? = "f") =
        Feeding(id, d * day + 7_200_000, null, 60_000, FeedingSource.FORMULA, null, 60_000, profile, notes = notes, created = 1, updated = 1)

    /** Two histories that differ in the saved pump and the formula, each with records of its own that use them. */
    private suspend fun phones(): Pair<Repository, Repository> {
        val a = stores.store(); val b = stores.store()
        a.savePumpProfile(saved("from A", archived = false)); b.savePumpProfile(saved("from B"))
        a.saveFormula(formula("from A", 5)); b.saveFormula(formula("from B", 9))
        for (d in 1..3) { a.saveSession(pump("a$d", d), listOf(Allocation(40_000, "Fridge", 4))); a.saveFeeding(feed("fa$d", d)) }
        for (d in 11..14) { b.saveSession(pump("b$d", d)); b.saveFeeding(feed("fb$d", d)) }
        return a to b
    }
    private suspend fun Repository.counts() = listOf(dao.allSessions().size, feeding.allFeedings().size, dao.allBags().size)
    private suspend fun Repository.about(table: String) = reviews(this).filter { it.kind != "SEMANTIC" }.single { "\"table\":\"$table\"" in it.data }
    private suspend fun Repository.choose(c: SyncConflict, content: String) = sync.selectVersion(c.id, c.groups().single { g -> content in db.syncDao().group(g)!!.payload })
    private suspend fun same(a: Repository, b: Repository) {
        assertEquals(records(a), records(b)); assertEquals(reviews(a).map { it.id }.toSet(), reviews(b).map { it.id }.toSet())
    }
    private suspend fun settled(r: Repository) {
        assertTrue(reviews(r).none { it.kind != "SEMANTIC" }); assertFalse(r.db.syncDao().hasUnappliedGroups(r.sync.localState().dataset))
    }

    @Test fun anUndecidedSavedPumpOrFormulaHidesNothing() = runBlocking {
        for (choice in listOf("from A", "from B")) {
            val (a, b) = phones(); val before = records(a) + records(b)
            stores.merge(a, b); same(a, b)
            for (r in listOf(a, b)) {
                assertEquals(listOf(7, 7, 3), r.counts()); assertEquals(before.keys, records(r).keys)
                assertEquals("every record that is not disputed is as it was", before.filterKeys { "profiles" !in it }, records(r).filterKeys { "profiles" !in it })
                assertEquals("the later version", "from B", r.feeding.formula("f")!!.notes)
                assertEquals(2, reviews(r).size)
            }
            val history = a.sync.groups().map { it.id }
            a.sync.audit(); assertEquals("showing a version is not a decision", history, a.sync.groups().map { it.id })
            for (table in listOf("pump_profiles", "formula_profiles")) a.choose(a.about(table), choice)
            stores.exchange(a, b); same(a, b); settled(a); settled(b)
            assertEquals(choice, b.dao.pumpProfile("p")!!.notes); assertEquals(choice, b.feeding.formula("f")!!.notes)
            assertEquals(before.keys, records(b).keys)
        }
    }

    @Test fun arrivalOrderAndRestartDoNotChangeWhatIsShown() = runBlocking {
        val file = File(System.getProperty("java.io.tmpdir"), "restart-${System.nanoTime()}.db")
        val (a, b) = phones(); val c = stores.store(file)
        val set = java.util.UUID.randomUUID().toString()
        for (r in listOf(a, b, c)) r.sync.adoptReviewedMerge(set, r.sync.joinManifest().stamp)
        val changes = a.sync.groups() + b.sync.groups()
        changes.forEach { if (c.db.syncDao().receipt(it.id) == null) c.sync.receive(it) }
        changes.reversed().forEach { g -> for (r in listOf(a, b)) if (r.db.syncDao().receipt(g.id) == null) r.sync.receive(g) }
        same(a, b); assertEquals(records(a), records(c)); val shown = records(c)
        c.db.close(); val again = stores.store(file)
        again.sync.audit(); assertEquals(shown, records(again)); assertEquals(2, reviews(again).size); file.delete(); Unit
    }

    @Test fun anActiveVersionIsShownBeforeAnArchivedOne() = runBlocking {
        for (first in listOf(true, false)) {
            val a = stores.store(); val b = stores.store()
            a.savePumpProfile(saved("x", archived = first)); b.savePumpProfile(saved("y", archived = !first))
            stores.merge(a, b); same(a, b)
            assertFalse(a.dao.pumpProfile("p")!!.archived)
            a.saveSession(pump("new", 3)); stores.exchange(a, b); same(a, b); assertNotNull(b.dao.session("new"))
        }
    }

    @Test fun severalDisputesAreIndependent() = runBlocking {
        val a = stores.store(); val b = stores.store()
        for (n in 1..4) for ((r, who) in listOf(a to "A", b to "B")) {
            r.savePumpProfile(saved(who, id = "p$n")); r.saveSession(pump("$who$n", n + if (who == "A") 0 else 20, "p$n"))
        }
        stores.merge(a, b); same(a, b); assertEquals(4, reviews(a).size)
        val open = reviews(a).toMutableList()
        while (open.isNotEmpty()) {
            assertEquals(8, a.dao.allSessions().size)
            a.sync.selectVersion(open.first().id, open.first().groups().first()); stores.exchange(a, b); same(a, b)
            open.removeAt(0); assertEquals(open.map { it.id }.toSet(), reviews(b).map { it.id }.toSet())
        }
        settled(b)
    }

    @Test fun recordsThatUseItCanBeEditedAndItCannot() = runBlocking {
        val (a, b) = phones(); stores.merge(a, b)
        a.saveSession(b.dao.session("b11")!!.copy(notes = "edited on A")); b.saveFeeding(feed("fa1", 1, "edited on B")); b.deleteSession("a3", deleteLinkedBags = false)
        a.useBag(a.dao.allBags().first { it.sourceSession == "a1" }.id, 10_000, "Discard", 20 * day, "")
        stores.exchange(a, b); same(a, b)
        assertEquals("edited on A", b.dao.session("b11")!!.notes); assertEquals("edited on B", a.feeding.feeding("fa1")!!.notes); assertNull(a.dao.session("a3"))
        assertEquals(2, reviews(a).size); val edited = records(a)
        for (change in listOf<suspend () -> Unit>({ a.savePumpProfile(saved("else")) }, { a.archivePumpProfile("p", true) }, { a.archiveFormula("f", true) }, { a.deleteFormula("f") }))
            assertTrue("an undecided record cannot be changed", runCatching { change() }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(edited, records(a))
        for (table in listOf("pump_profiles", "formula_profiles")) b.choose(b.about(table), "from A")
        stores.exchange(a, b); same(a, b); settled(a)
        assertEquals("the edits stay", edited.filterKeys { "profiles" !in it }, records(a).filterKeys { "profiles" !in it })
    }

    /** One phone deleted the formula before pairing. The feeds of the other stay; deciding for the deletion unlinks them. */
    @Test fun aDeletedFormulaDoesNotHideFeeds() = runBlocking {
        for (delete in listOf(true, false)) {
            val a = stores.store(); val b = stores.store()
            for (r in listOf(a, b)) r.saveFormula(formula("same", 5))
            a.deleteFormula("f"); b.saveFeeding(feed("used", 2))
            stores.merge(a, b); same(a, b)
            for (r in listOf(a, b)) { assertNotNull(r.feeding.feeding("used")); assertEquals("DELETE_EDIT", reviews(r).single().kind) }
            val c = reviews(a).single(); val gone = c.groups().single { g -> "deletions" in a.db.syncDao().group(g)!!.payload }
            a.sync.selectVersion(c.id, if (delete) gone else c.groups().single { it != gone })
            stores.exchange(a, b); same(a, b); settled(b)
            assertEquals(if (delete) null else "f", b.feeding.feeding("used")!!.formulaProfileId); assertEquals(delete, b.feeding.formula("f") == null)
        }
    }

    /** The same rule for a disputed pump or feed that nothing in the stash depends on. It counts once. */
    @Test fun aDisputedPumpOrFeedIsShownOnce() = runBlocking {
        for (pick in 0..1) {
            val a = stores.store(); val b = stores.store()
            for ((r, who) in listOf(a to "A", b to "B")) {
                r.savePumpProfile(saved(who)); r.saveSession(pump("x", 1, notes = who)); r.saveFeeding(feed("y", 1, who, null))
            }
            stores.merge(a, b); same(a, b)
            assertEquals(listOf(1, 1, 0), a.counts()); assertEquals("no duplicate is announced", 3, reviews(a).size)
            assertTrue(runCatching { a.saveSession(pump("x", 1, notes = "C")) }.isFailure)
            for (table in listOf("sessions", "feedings", "pump_profiles")) a.about(table).let { a.sync.selectVersion(it.id, it.groups()[pick]) }
            stores.exchange(a, b); same(a, b); settled(b); assertEquals(listOf(1, 1, 0), b.counts())
        }
    }

    /** A disputed pump with bags: unchanged. Its stock is never shown as available while the pump is undecided. */
    @Test fun disputedStockStaysOut() = runBlocking {
        val a = stores.store(); a.saveSession(pump("x", 1, null), listOf(Allocation(60_000, "Fridge", 4)))
        val b = stores.store(); stores.backup(b).import(stores.backup(a).export())
        a.saveSession(pump("x", 1, null, "A")); b.saveSession(pump("x", 1, null, "B"))
        stores.merge(a, b); same(a, b)
        assertEquals(listOf(0, 0, 0), a.counts())
        a.sync.selectVersion(reviews(a).single().id, reviews(a).single().groups().first())
        stores.exchange(a, b); same(a, b); settled(b); assertEquals(listOf(1, 0, 1), b.counts())
    }

    @Test fun exportAndImportWhileOpen() = runBlocking {
        val (a, b) = phones(); stores.merge(a, b)
        val shown = records(a); val text = stores.backup(a).export()
        // On another phone, and there each choice still works.
        for (choice in listOf("from A", "from B")) {
            val c = stores.store(); stores.backup(c).import(text)
            assertEquals(shown, records(c)); assertEquals(2, reviews(c).size)
            for (table in listOf("pump_profiles", "formula_profiles")) c.about(table).let { r ->
                val restored = org.json.JSONObject(r.data).getJSONObject("restoredAlternatives")
                c.sync.selectVersion(r.id, r.groups().single { choice in restored.getJSONArray(it).toString() })
            }
            assertEquals(choice, c.dao.pumpProfile("p")!!.notes); assertEquals(shown.keys, records(c).keys); assertEquals(0, reviews(c).size)
        }
        // Back into the pair: adds nothing, asks nothing, and does not decide.
        stores.backup(a).import(text, sharedConfirmed = true); stores.exchange(a, b); same(a, b)
        assertEquals(shown, records(b)); assertEquals(2, reviews(b).size)
        // A third version of the undecided saved pump does not settle it either, and new records that use it arrive.
        val other = stores.store(); other.savePumpProfile(saved("from C")); other.saveSession(pump("c1", 30))
        stores.backup(a).import(stores.backup(other).export(), sharedConfirmed = true); stores.exchange(a, b); same(a, b)
        assertNotNull(b.dao.session("c1")); assertEquals(shown, records(b) - "sessions/c1"); assertEquals(2, reviews(b).size)
    }

    @Test fun compactionAfterDecidingAndNotBefore() = runBlocking {
        val (a, b) = phones(); stores.merge(a, b)
        assertTrue(runCatching { a.sync.checkpointCandidate() }.isFailure)
        for (table in listOf("pump_profiles", "formula_profiles")) b.choose(b.about(table), "from A")
        stores.exchange(a, b); val now = records(a); val point = a.sync.checkpointCandidate()
        for (r in listOf(a, b)) { assertEquals(point.digest, r.sync.checkpointCandidate().digest); r.sync.compact(point.digest); assertEquals(now, records(r)); assertEquals(0, reviews(r).size) }
    }

    /** Both phones decide differently before they synchronize again. */
    @Test fun competingDecisionsHideNothingEither() = runBlocking {
        val (a, b) = phones(); stores.merge(a, b)
        a.choose(a.about("pump_profiles"), "from A"); b.choose(b.about("pump_profiles"), "from B")
        stores.exchange(a, b); same(a, b); assertEquals(listOf(7, 7, 3), a.counts())
        var steps = 0
        while (true) { val c = reviews(a).firstOrNull() ?: break; a.sync.selectVersion(c.id, c.groups().last()); assertTrue(steps++ < 6) }
        stores.exchange(a, b); same(a, b); settled(b); assertEquals(listOf(7, 7, 3), b.counts())
    }

    /** Unpairing while it is open keeps what is shown and the review. */
    @Test fun unpairingWhileOpenKeepsEverything() = runBlocking {
        val (a, b) = phones(); stores.merge(a, b); val shown = records(a)
        a.sync.separateDataset(preserveReviews = true)
        assertEquals(shown, records(a)); assertEquals(2, reviews(a).size)
        a.about("pump_profiles").let { a.sync.selectVersion(it.id, it.groups().first()) }
        assertEquals(shown.keys, records(a).keys); assertEquals(1, reviews(a).size)
    }

    @Test fun replacePairingIsUnchanged() = runBlocking {
        val (a, b) = phones(); val source = records(a); stores.share(a, b)
        assertEquals(source, records(b)); assertEquals(0, reviews(b).size)
        b.savePumpProfile(saved("edited")); stores.exchange(a, b); assertEquals("edited", a.dao.pumpProfile("p")!!.notes); assertEquals(0, reviews(a).size)
    }
}
