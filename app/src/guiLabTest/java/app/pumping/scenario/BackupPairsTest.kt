package app.pumping.scenario

import android.os.Build
import app.pumping.*
import app.pumping.data.*
import app.pumping.sync.*
import app.pumping.ui.*
import app.pumping.ui.review.*
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The owner's steps in docs/gui/OWNER_BACKUP_PAIRS.md on two stores: what each import page promises, the counts and reviews
 * after each step, and that no record disappears. PUMPING_PAIR_DIR writes the files; PUMPING_DELIVERED_PAIRS checks the
 * delivered ones instead of new ones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class BackupPairsTest {
    private val stores = PairedStores()
    @After fun close() = stores.close()
    private val pairs = BackupPairs(stores, LocalDate.of(2026, 12, 24), ZoneId.of("America/Chicago"))
    private val delivered = System.getenv("PUMPING_DELIVERED_PAIRS")?.let(::File)

    private fun file(name: String, made: String): String {
        System.getenv("PUMPING_PAIR_DIR")?.let { if (Build.VERSION.SDK_INT == 35) File(it).apply { mkdirs() }.resolve("$name.json").writeText(made) }
        return delivered?.resolve("$name.json")?.readText() ?: made
    }
    private suspend fun separate() = pairs.separate().let { BackupPairs.Separate(file("pair1-phone-a", it.phoneA), file("pair1-phone-b", it.phoneB), file("pair1-old-phone", it.oldPhone)) }
    private suspend fun shared() = pairs.shared().let { BackupPairs.Shared(file("pair2-phone-a", it.phoneA), file("pair2-phone-b", it.phoneB)) }

    /** Pumps, feeds, bags, saved pumps, formulas. */
    private suspend fun Repository.counts() = listOf(dao.allSessions().size, feeding.allFeedings().size, dao.allBags().size, dao.allPumpProfiles().size, feeding.allFormulas().size)
    private suspend fun Repository.titles() = loadedReviews(this).items.map { it.review.kind to it.title.substringBefore(" · started") }

    /** Imports as the screen does. Everything that was here is still here, unchanged, and the numbers were promised before. */
    private suspend fun Repository.add(text: String, replace: Boolean = false): ImportEffect {
        val before = records(this); val backup = stores.backup(this)
        val preview = backup.preview(text)
        assertEquals("a preview stores nothing", before, records(this))
        val promised = requireNotNull(if (replace) preview.replace else preview.merge)
        val done = backup.importMeasured(text, replace, preferences = false, approved = true, restoreDeleted = false, stamp = preview.stamp)
        assertEquals(promised, done)
        if (!replace) records(this).let { now -> before.forEach { (k, v) -> assertEquals(k, v, now[k]) } }
        return done
    }

    private fun same(a: Repository, b: Repository) = assertEquals(records(a), records(b))

    /** Takes the first choice of every review: this device's version, or keep both. */
    private suspend fun settle(a: Repository) {
        var steps = 0
        while (true) {
            val loaded = loadedReviews(a); val item = loaded.items.firstOrNull() ?: return
            val kept = records(a).keys; val action = detailOf(item, loaded).options.first().action
            a.resolveReview(item.id, action, (a.previewReview(item.id, action) as ReviewPreview.Ready).outcome)
            assertTrue("${item.title} removed a record", records(a).keys.containsAll(kept)); assertTrue(steps++ < 20)
        }
    }

    private fun ids(text: String): Set<String> = JSONObject(text).let { root -> listOf("sessions", "feedings", "bags", "pump_profiles", "formula_profiles")
        .mapNotNull { root.optJSONArray(it) }.flatMap { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }.toSet() }

    private val pair1Reviews = listOf(ReviewKind.BAG_NUMBER to "Two bags numbered #1", ReviewKind.BAG_NUMBER to "Two bags numbered #2",
        ReviewKind.DUPLICATE_RECORDS to "Two similar feeds", ReviewKind.DUPLICATE_RECORDS to "Two similar pumps")

    @Test fun pairsShareNoIdsAndHoldNoReviews() = runBlocking {
        val one = separate(); val two = shared()
        val first = ids(one.phoneA) + ids(one.phoneB) + ids(one.oldPhone); val second = ids(two.phoneA) + ids(two.phoneB)
        assertTrue(first.size > 150 && second.size > 100); assertEquals(emptySet<String>(), first intersect second)
        assertEquals("separate histories", emptySet<String>(), ids(one.phoneA) intersect ids(one.phoneB))
        for (text in listOf(one.phoneA, one.phoneB, one.oldPhone, two.phoneA, two.phoneB)) stores.store().let { it.add(text, replace = true); assertEquals(0, reviews(it).size) }
    }

    @Test fun pair1OnTwoPhones() = runBlocking {
        val f = separate(); val a = stores.store(); val b = stores.store()
        // Each phone already has a record of its own.
        a.saveSession(Session("own-a", 1_000_000, 2_200_000, 1200, 90_000)); b.saveSession(Session("own-b", 90_000_000, 91_200_000, 1200, 80_000))
        a.add(f.phoneA); assertEquals(listOf(80, 34, 4, 2, 1), a.counts()); assertEquals(0, reviews(a).size)
        b.add(f.phoneB); assertEquals(listOf(24, 61, 2, 1, 1), b.counts()); assertEquals(0, reviews(b).size)
        val both = records(a) + records(b)
        stores.merge(a, b); same(a, b); assertEquals(both, records(a))
        assertEquals(listOf(104, 95, 6, 3, 2), a.counts()); assertEquals(pair1Reviews, a.titles()); assertEquals(pair1Reviews, b.titles())
        settle(a); stores.exchange(a, b); same(a, b); assertEquals(0, reviews(b).size); assertEquals(both.keys, records(b).keys)
        // The old phone's backup, while paired.
        val done = a.add(f.oldPhone)
        assertEquals(ImportCounts(added = 1, here = 47, differs = 1, deleted = 1), done.counts[ImportItem.PUMP]); assertEquals(ImportCounts(added = 2, here = 20, deleted = 1), done.counts[ImportItem.FEED])
        assertEquals(ImportCounts(here = 3), done.counts[ImportItem.BAG]); assertEquals(ImportCounts(here = 1, differs = 1), done.counts[ImportItem.SAVED_PUMP]); assertEquals(2, done.reviews)
        stores.exchange(a, b); same(a, b); assertEquals(listOf(105, 97, 6, 3, 2), b.counts())
        assertEquals(listOf(ReviewKind.BACKUP to "Pump", ReviewKind.BACKUP to "Saved pump · Hand pump"), b.titles()); assertEquals(b.titles(), a.titles())
        // Decided on the other phone.
        settle(b); stores.exchange(a, b); same(a, b); assertEquals(0, reviews(a).size)
        // The same file again asks nothing, and does not say that it will.
        val again = a.add(f.oldPhone); assertEquals(0, again.added); assertEquals(0, again.reviews); assertEquals(2, again.settled); assertEquals(0, again.sum(ImportCounts::differs))
        mergeLines(again, true, "Phone B").joinToString(" ").let { assertTrue(it, "you already decided about them" in it && "you choose later" !in it) }
        // Two more unrelated files on top: everything from before survives on both phones.
        val survivors = records(a); val more = shared(); a.add(more.phoneA); a.add(more.phoneB); stores.exchange(a, b); same(a, b)
        survivors.forEach { (k, v) -> assertEquals(k, v, records(b)[k]) }
    }

    @Test fun pair2WhilePaired() = runBlocking {
        val f = shared(); val a = stores.store(); val b = stores.store()
        a.add(f.phoneA, replace = true); assertEquals(listOf(47, 46, 3, 2, 1), a.counts())
        stores.share(a, b); same(a, b); assertEquals(0, reviews(b).size)
        val done = a.add(f.phoneB)
        assertEquals(ImportCounts(added = 5, here = 41, differs = 1), done.counts[ImportItem.PUMP]); assertEquals(ImportCounts(added = 4, here = 40, differs = 1), done.counts[ImportItem.FEED])
        assertEquals(ImportCounts(here = 3), done.counts[ImportItem.BAG]); assertEquals(ImportCounts(here = 1, differs = 1), done.counts[ImportItem.SAVED_PUMP])
        stores.exchange(a, b); same(a, b); assertEquals(listOf(52, 50, 3, 2, 1), b.counts())
        val expected = listOf(ReviewKind.BACKUP to "Feed", ReviewKind.BACKUP to "Pump", ReviewKind.BACKUP to "Saved pump · Wearable", ReviewKind.DUPLICATE_RECORDS to "Two similar pumps")
        assertEquals(expected, a.titles()); assertEquals(expected, b.titles())
        settle(a); stores.exchange(a, b); same(a, b); assertEquals(0, reviews(b).size); assertEquals(listOf(52, 50, 3, 2, 1), b.counts())
    }

    /**
     * Each phone imports its own file first and both join with Merge. Until 1.6.42-gui this hid 22 of 52 pumps until the
     * saved pump was decided (PT-0053).
     */
    @Test fun pair2ImportedOnEachPhoneBeforePairing() = runBlocking {
        val f = shared(); val a = stores.store(); val b = stores.store()
        a.add(f.phoneA, replace = true); b.add(f.phoneB, replace = true); val all = records(a).keys + records(b).keys
        stores.merge(a, b); same(a, b); assertEquals(5, loadedReviews(a).items.size)
        // The one feed that is out was deleted on phone B and kept on phone A: a deletion waits for its decision, as before.
        assertEquals(listOf(52, 49, 3, 2, 1), a.counts()); assertEquals(1, (all - records(b).keys).size)
        assertEquals(listOf(ReviewKind.EDIT_OR_DELETE to "Feed", ReviewKind.EDITS to "Feed", ReviewKind.EDITS to "Pump", ReviewKind.EDITS to "Saved pump · Wearable", ReviewKind.DUPLICATE_RECORDS to "Two similar pumps"), a.titles())
        val loaded = loadedReviews(a); val text = detailOf(loaded.items.single { "Wearable" in it.title }, loaded).waiting
        assertEquals("Until you decide, the rest of the app shows the saved pump from the other device. Nothing is chosen yet, and pumps logged with it are not affected.", text)
        settle(a); stores.exchange(a, b); same(a, b); assertEquals(all, records(b).keys); assertEquals(listOf(52, 50, 3, 2, 1), b.counts())
    }

    @Test fun onePhone() = runBlocking {
        val f = separate(); val a = stores.store()
        a.add(f.phoneA, replace = true); assertEquals(listOf(79, 34, 4, 2, 1), a.counts())
        assertEquals(4, a.add(f.phoneB).reviews); assertEquals(listOf(102, 95, 6, 3, 2), a.counts()); assertEquals(pair1Reviews, a.titles())
        settle(a); assertEquals(0, reviews(a).size); assertEquals(listOf(102, 95, 6, 3, 2), a.counts())
        // Without a paired phone, a file that differs is refused as a whole, with the reason.
        val refused = stores.backup(a).preview(f.oldPhone); assertNull(refused.merge)
        assertEquals(listOf("1 pump and 1 saved pump here differ from the backup's copy."), refusalLines(refused.refused!!))
        val two = shared(); a.add(two.phoneA, replace = true)
        assertEquals(listOf("1 pump, 1 feed and 1 saved pump here differ from the backup's copy.", "1 record here was deleted in the backup."), refusalLines(stores.backup(a).preview(two.phoneB).refused!!))
        assertEquals(listOf(47, 46, 3, 2, 1), a.counts())
    }
}
