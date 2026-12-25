package app.pumping

import app.pumping.data.*
import app.pumping.sync.*
import app.pumping.ui.*
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The import screen's numbers and sentences, over the real importers (followup 23 CP1). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImportFlowTest {
    private val stores = PairedStores()
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    @After fun close() { scope.cancel(); stores.close() }

    private fun pump(id: String, ml: Int, notes: String = "") = Session(id, 1_800_000_000_000 + id.hashCode() % 1000 * 86_400_000L, 1_800_000_900_000 + id.hashCode() % 1000 * 86_400_000L, 900, ml * 1000L,
        notes = notes, created = 1, updated = 1)
    private fun feed(id: String, ml: Int) = Feeding(id = id, start = 1_800_100_000_000 + id.hashCode() % 1000 * 86_400_000L, total = ml * 1000L, created = 1, updated = 1)
    private fun flow(r: Repository) = ImportFlow(r, stores.settings(r), scope)
    private suspend fun ImportFlow.settle(): ImportStep? = withTimeout(20_000) { while (step is ImportStep.Busy) delay(5); step }
    private suspend fun ImportFlow.ready(text: String): ImportStep.Ready { open { text }; return settle().let { it as? ImportStep.Ready ?: error("$it") } }
    private suspend fun ImportFlow.done() = settle().let { it as? ImportStep.Done ?: error("$it") }
    private suspend fun export(r: Repository) = stores.backup(r).export()
    private fun everything(r: Repository) = SyncRows.snapshot(r.db)
    private suspend fun prefs(r: Repository) = r.dao.legacyPreferences().first()
    private suspend fun journal(r: Repository) = r.sync.groups().map { it.digest }.toSet()
    private suspend fun items(r: Repository) = mapOf(ImportItem.PUMP to r.dao.allSessions().size, ImportItem.FEED to r.feeding.allFeedings().size, ImportItem.BAG to r.dao.allBags().size)

    /** A phone with pumps, feeds, a saved pump, a formula and a linked bag. */
    private suspend fun phone(prefix: String, r: Repository = stores.store()): Repository {
        r.savePumpProfile(PumpProfile(id = "$prefix-home", nickname = "$prefix home"))
        r.saveFormula(FormulaProfile(id = "$prefix-formula", name = "$prefix formula"))
        r.saveSession(pump("$prefix-1", 100), listOf(Allocation(60_000, "Fridge", 4)))
        r.saveSession(pump("$prefix-2", 110).copy(pumpProfileId = "$prefix-home")); r.saveSession(pump("$prefix-3", 120))
        r.saveFeeding(feed("$prefix-f1", 80)); return r
    }

    /** The preview is worked out by importing and undoing it: it must leave no trace, and be what importing then does. */
    private suspend fun check(r: Repository, f: ImportFlow, step: ImportStep.Ready, before: Map<String, SyncRow>, restore: Boolean = false): ImportStep.Done {
        assertEquals("a preview stores nothing", before, everything(r))
        val preview = step.file.preview; val expected = if (restore) preview.restore!! else preview.merge!!
        f.merge(approved = true, preferences = false, restoreDeleted = restore); val done = f.done()
        assertEquals("the result is what was shown", expected, done.effect)
        val after = everything(r)
        for (item in ImportItem.entries) assertEquals(item.name, done.effect.counts[item]!!.added, after.values.count { it.table == item.table } - before.values.count { it.table == item.table })
        assertEquals(done.effect.reviews, r.db.syncDao().allConflicts().size)
        for ((token, row) in before) if (row.table in ImportItem.entries.map { it.table }) assertEquals("unchanged $token", row, after[token])
        return done
    }

    @Test fun unpairedMergeAddsEverythingAndSaysSo() = runBlocking {
        val r = phone("a"); val text = export(phone("b")); val before = everything(r); val groups = journal(r); val f = flow(r)
        val ready = f.ready(text)
        assertEquals("a preview writes no history", groups, journal(r))
        assertFalse(ready.file.preview.shared); assertNull(ready.file.preview.refused)
        val lines = mergeLines(ready.file.preview.merge!!, false, "Partner phone")
        assertEquals(listOf("Adds 3 pumps, 1 feed, 1 bag, 1 saved pump and 1 formula.", "Your existing records stay exactly as they are.",
            "Opens 1 review: two bags have the same number."), lines)
        val done = check(r, f, ready, before)
        assertEquals("7 records added", doneTitle(done))
        // The same file again: nothing new, and the screen says that.
        f.close(); assertNull(f.step)
        val again = f.ready(text).file.preview.merge!!
        assertEquals(0, again.added); assertEquals("Adds nothing: every record in this backup is already here.", mergeLines(again, false, "x").first())
        assertEquals("3 already here", again.counts[ImportItem.PUMP]!!.words())
    }

    @Test fun unpairedMergeThatCannotFitIsRefusedWithTheRecordsNamed() = runBlocking {
        val r = phone("a"); val other = stores.store(); stores.backup(other).import(export(r))
        other.saveSession(pump("a-1", 135)); other.savePumpProfile(PumpProfile(id = "other", nickname = "Wearable")); other.deleteSession("a-3")
        r.savePumpProfile(PumpProfile(id = "mine", nickname = "wearable"))
        val before = everything(r); val f = flow(r); val ready = f.ready(export(other))
        assertNull(ready.file.preview.merge)
        assertEquals(listOf("1 pump here differs from the backup's copy.", "Another saved pump or formula here is already called “Wearable”.", "1 record here was deleted in the backup."),
            refusalLines(ready.file.preview.refused!!))
        assertEquals(before, everything(r))
        assertNotNull("replacing is still possible", ready.file.preview.replace)
        f.merge(true, false, false); assertTrue("even if asked, nothing is stored", f.settle() is ImportStep.Failed); assertEquals(before, everything(r))
    }

    @Test fun replaceNeedsTheSafetyBackupAndGivesWhatWasShown() = runBlocking {
        val r = phone("a"); val other = phone("b"); other.saveFeeding(feed("b-f2", 70)); val before = everything(r); val f = flow(r)
        val ready = f.ready(export(other))
        f.replace(); assertSame("no safety backup yet", ready, f.step); assertEquals(before, everything(r))
        f.safetyCancelled(); assertEquals("Nothing was changed. Replacing needs a safety backup first.", (f.step as ImportStep.Ready).notice)
        f.saveSafety(false) { error("disk full") }
        assertTrue((f.settle() as ImportStep.Ready).notice!!.startsWith("The safety backup could not be saved. Nothing was changed.")); assertEquals(before, everything(r))
        var safety = ""
        f.saveSafety(false) { safety = it }; assertTrue((f.settle() as ImportStep.Ready).safetySaved); assertEquals(before, everything(r))
        f.keepRecords(); f.replace(); assertTrue(f.step is ImportStep.Ready); assertEquals(before, everything(r))
        f.saveSafety(false) { safety = it }; f.settle(); f.replace(); val done = f.done()
        assertEquals(ready.file.preview.replace, done.effect)
        assertEquals("Feeds: 1 now, 2 afterwards", replaceLines(done.effect)[1])
        assertEquals(mapOf(ImportItem.PUMP to 3, ImportItem.FEED to 2, ImportItem.BAG to 1), items(r)); assertNull(r.dao.session("a-1"))
        // The safety backup undoes it, as the confirmation says.
        f.close(); f.ready(safety); f.saveSafety(false) {}; f.settle(); f.replace(); f.done()
        assertNotNull(r.dao.session("a-1")); assertNull(r.dao.session("b-1")); assertEquals(1, r.feeding.allFeedings().size)
    }

    @Test fun pairedMergeCountsEveryKindOfRecordAndMatchesTheResult() = runBlocking {
        for (share in listOf(false, true)) for (restore in listOf(false, true)) {
            val a = phone("a"); val b = stores.store()
            if (share) stores.share(a, b) else stores.merge(a, b)
            val old = stores.store(); stores.backup(old).import(export(a)); old.saveSession(pump("late", 90)); val text = export(old)
            // After the backup was made: one edited, one deleted.
            a.saveSession(a.dao.session("a-1")!!.copy(volume = 140_000)); a.deleteSession("a-3"); stores.exchange(a, b)
            val before = everything(a); val f = flow(a); val ready = f.ready(text); val merge = ready.file.preview.merge!!
            assertTrue(ready.file.preview.shared); assertNull(ready.file.preview.replace)
            assertEquals("1 new · 1 already here · 1 to review · 1 deleted here before", merge.counts[ImportItem.PUMP]!!.words())
            assertEquals(1, merge.reviews); assertEquals(2, ready.file.preview.restore!!.reviews)
            assertEquals(listOf("Adds 1 pump.", "Your existing records stay exactly as they are.",
                "1 record differs from your copy. Your copy stays in use, and you choose later in Conflict review.", "1 record you deleted stays deleted.",
                "Partner phone receives the same additions and reviews."), mergeLines(merge, true, "Partner phone"))
            f.merge(approved = false, preferences = false, restoreDeleted = restore)
            assertTrue("not without approval", f.settle() is ImportStep.Failed); assertEquals(before, everything(a))
            f.close(); val again = f.ready(text)
            check(a, f, again, before, restore); assertNull("still deleted until decided", a.dao.session("a-3"))
            stores.exchange(a, b)
            assertEquals("both devices", items(a), items(b))
            assertEquals("both devices", a.db.syncDao().allConflicts().map { it.id }.toSet(), b.db.syncDao().allConflicts().map { it.id }.toSet())
        }
    }

    @Test fun recordsThatChangeWhileTheScreenIsOpenGiveNewNumbersInsteadOfAnImport() = runBlocking {
        val a = phone("a"); val b = stores.store(); stores.merge(a, b); val text = export(phone("c")); val f = flow(a); f.ready(text)
        a.saveSession(pump("meanwhile", 50)); val before = everything(a)
        f.merge(true, false, false); val again = f.settle() as ImportStep.Ready
        assertEquals("Your records changed in the meantime. Nothing was imported yet. These are the new numbers.", again.notice); assertEquals(before, everything(a))
        check(a, f, again, before); Unit
    }

    private fun iphone(vararg pumps: Pair<String, String>, bag: Int? = null, brokenBag: Boolean = false): String {
        val records = JSONArray(pumps.map { (id, time) -> JSONObject().put("id", id).put("duration", 20).put("time", "${time}:00.000000").put("startTime", JSONObject.NULL).put("left", 2).put("right", 1)
            .put("notes", "").put("stashAmount", 0).put("stashBagId", JSONObject.NULL).put("stashBagIds", JSONObject.NULL).put("isMarked", 0) })
        fun stash(id: String, n: Int, type: String) = JSONObject().put("id", id).put("bagId", n).put("volume", 3).put("date", "2026-11-01T08:00:00.000000").put("expiryDate", "2027-02-01T08:00:00.000000")
            .put("type", type).put("location", "freezer").put("notes", "").put("purpose", JSONObject.NULL).put("brickId", JSONObject.NULL)
        val stash = JSONArray(listOfNotNull(bag?.let { stash("s-$it", it, "Added") }, if (brokenBag) stash("s-x", 90, "Used") else null))
        return LegacyFormat.encode(JSONObject().put("app", "breastmilk").put("version", "1.0").put("export_date", "2026-11-02T08:00:00.000000")
            .put("data", JSONObject().put("pump_records", records).put("stash_records", stash)).put("settings", JSONObject().put("volume_unit", "oz")))
    }

    @Test fun iPhoneBackupsMergeReplaceAndAskForTheTimeZone() = runBlocking {
        val r = phone("a"); val text = iphone("i1" to "2026-11-01T08:00", "i2" to "2026-11-01T12:00", bag = 40, brokenBag = true)
        val before = everything(r); val f = flow(r); f.ready(text)
        f.useZone(ZoneId.of("America/Denver")); val ready = f.settle() as ImportStep.Ready
        assertEquals("America/Denver", ready.file.zone); assertTrue(ready.file.iphone); assertEquals(1, ready.file.unclearStash)
        assertEquals("Adds 2 pumps and 1 bag.", mergeLines(ready.file.preview.merge!!, false, "").first())
        assertEquals(0, ready.file.preview.replace!!.after[ImportItem.FEED])
        check(r, f, ready, before)
        assertEquals(java.time.Instant.parse("2026-11-01T15:00:00Z").toEpochMilli(), r.dao.session("i1")!!.end)
        // A different bag with the same number cannot be merged, and the screen names the number.
        f.close(); val clash = f.ready(iphone(bag = 1))
        assertEquals(listOf("Another bag here already has the number #1."), refusalLines(clash.file.preview.refused!!))
    }

    @Test fun pairedIPhoneImport() = runBlocking {
        val a = phone("a"); val b = stores.store(); stores.merge(a, b); val f = flow(a); val before = everything(a)
        val ready = f.ready(iphone("i1" to "2026-11-01T08:00", "i2" to "2026-11-01T12:00", bag = 40))
        assertNull(ready.file.preview.replace); assertEquals(3, ready.file.preview.merge!!.added)
        check(a, f, ready, before); stores.exchange(a, b); assertNotNull(b.dao.session("i2"))
        a.deleteSession("i2"); f.close()
        val again = f.ready(iphone("i1" to "2026-11-01T08:00", "i2" to "2026-11-01T12:00", bag = 40)).file.preview
        assertEquals("1 already here · 1 deleted here before", again.merge!!.counts[ImportItem.PUMP]!!.words()); assertNull(again.restore)
    }

    @Test fun preferencesChangeOnlyWhenChosen() = runBlocking {
        for (paired in listOf(false, true)) for (apply in listOf(false, true)) {
            val r = phone("a"); if (paired) stores.merge(r, stores.store()); val settings = stores.settings(r); val f = ImportFlow(r, settings, scope)
            val root = JSONObject(export(phone("b"))); val key = root.getJSONObject("preferences_snapshot").put("displayUnit", "mL").put("unit", "mL"); assertNotNull(key)
            val ready = f.ready(root.toString()); assertTrue(ready.file.preferences); assertNull(prefs(r))
            f.merge(true, apply, false); f.done()
            assertEquals("paired=$paired", apply, prefs(r) != null)
        }
    }

    @Test fun filesThatCannotBeReadChangeNothingAndSayWhy() = runBlocking {
        val r = phone("a"); val before = everything(r); val f = flow(r)
        val newer = JSONObject(export(r)).put("version", 8).toString()
        val broken = JSONObject(export(phone("b"))).apply { getJSONArray("sessions").getJSONObject(0).put("volume", -5) }.toString()
        for ((text, words) in listOf("" to null, "hello there" to null, "{" to null, "{\"format\":\"Other\"}" to "This is not a Pumping backup.",
            newer to "This backup was made by a newer version of the app. Update the app first.", broken to null)) {
            f.open { text }; val step = f.settle(); assertTrue("$text: $step", step is ImportStep.Failed)
            if (words != null) assertEquals(words, (step as ImportStep.Failed).reason)
            assertEquals(before, everything(r)); f.close(); assertNull(f.step)
        }
        f.open { throw java.io.FileNotFoundException("/data/secret/path") }; assertNull("no technical text", (f.settle() as ImportStep.Failed).reason)
    }
}
