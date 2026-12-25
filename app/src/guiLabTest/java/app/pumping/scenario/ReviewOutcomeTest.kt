package app.pumping.scenario

import app.pumping.data.*
import app.pumping.sync.*
import app.pumping.ui.review.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the conflict page loads. */
internal suspend fun loadedReviews(r: Repository, s: Settings = Settings(displayUnit = "mL", stashInputUnit = "mL", clock24 = true)): LoadedReviews {
    val set = r.readReviews(); val text = ReviewText(s, set.records)
    return LoadedReviews(set, text, reviewItems(set, text))
}

/** Every choice the page offers for [item], including its forms with values a person could enter. */
internal fun offeredChoices(item: ReviewItem, loaded: LoadedReviews): List<ReviewAction> {
    val review = item.review; val records = Records(loaded.set.records)
    val offered = detailOf(item, loaded).options.map { it.action }
    val forms = when (review.kind) {
        ReviewKind.OVERDRAWN -> withdrawals(review).map {
            val taken = -it.getLong("delta")
            ReviewAction.CorrectWithdrawal(it.id(), review.data.getLong("balance") + taken, it.getString("bagId")) }
        ReviewKind.DUPLICATE_WITHDRAWAL -> withdrawals(review).take(1).map { ReviewAction.CorrectWithdrawal(it.id(), 10_000, it.getString("bagId")) }
        ReviewKind.BAG_NUMBER -> orderedSubjects(review).map { ReviewAction.EditBag(recordId(it), 77, records.row(it)!!.getString("notes")) }
        else -> emptyList()
    }
    return offered + forms
}

/**
 * Conflict review against the engine (followup 21): every review of every scenario says what it is about, never shows an
 * empty version, offers only choices that work, and stores exactly the outcome it stated.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class ReviewOutcomeTest {
    private val stores = ReviewStores()
    private val s = Settings(displayUnit = "mL", stashInputUnit = "mL", clock24 = true)
    @After fun close() = stores.close()

    private suspend fun items(r: Repository) = loadedReviews(r, s).let { it to it.items }

    private fun every(set: ConflictScenarios.Set) = every(set.name) { stores.scenario(set).first }

    private fun every(name: String, make: suspend () -> Repository) = runBlocking {
        val a = make()
        val before = snapshot(a)
        val (loaded, items) = items(a)
        assertEquals(loaded.set.reviews.size, items.sumOf { 1 + it.linked.size })
        var checked = 0
        for (item in items) {
            assertTrue(item.title.isNotBlank() && item.context.isNotBlank() && item.reason.isNotBlank())
            assertFalse("raw text: ${item.title} ${item.reason}", Regex("sessions|feedings|\\{|null|Synchronized record").containsMatchIn(item.title + item.context + item.reason))
            val d = detailOf(item, loaded)
            d.comparisons.forEach { c ->
                assertTrue(c.title, c.present.any { it })
                assertTrue("A version has no content: ${c.title}", c.different.isNotEmpty() || c.same.isNotEmpty())
                (c.different + c.same).forEach { row -> assertFalse(row.label, row.label.startsWith("Other detail")) }
            }
            val actions = offeredChoices(item, loaded)
            if (item.review.kind != ReviewKind.ALLOCATION) assertTrue(item.title, actions.isNotEmpty())
            for (action in actions) {
                // A fresh copy of the scenario for each choice; IDs differ between copies, so find the same place again.
                val copy = make()
                val (l, list) = items(copy)
                val same = list.single { it.title == item.title && it.context == item.context && it.review.kind == item.review.kind }
                val index = actions.indexOf(action)
                val act = offeredChoices(same, l)[index]
                val p = copy.previewReview(same.id, act)
                assertTrue("${item.title}: $act $p", p is ReviewPreview.Ready)
                val outcome = (p as ReviewPreview.Ready).outcome
                val words = l.text.outcome(outcome, same.review, act, l.set.linked)
                assertTrue(words.sections.any { it.heading == "Kept" || it.heading == "Removed" })
                // Marked whenever a record leaves the store, or the only copy of one held by the review is given up.
                val removed = outcome.changed.any { it.table in SHOWN && it in outcome.before && it !in outcome.after }
                val givenUp = same.review.versions.any { v -> v.rows.any { (k, r) -> k.table in SHOWN && r.value != null && k !in outcome.after } }
                assertEquals("${item.title}: $act", removed || givenUp, words.removes)
                copy.resolveReview(same.id, act, outcome)
                val actual = copy.readReviews()
                assertEquals("${item.title}: $act", content(outcome.after, outcome.before), content(actual.records, outcome.before))
                assertEquals("open reviews after $act", outcome.reviewsAfter.map { it.id }.toSet(), actual.reviews.map { it.conflict.id }.toSet())
                assertTrue(actual.reviews.none { it.conflict.id == same.id })
                checked++
            }
        }
        assertEquals("previewing and reading changes nothing", before, snapshot(a))
        println("REVIEW-OUTCOMES $name: ${items.size} items, $checked choices applied")
    }

    /** Stored values. A row the choice itself creates gets a new ID and time on every run, so only its content counts. */
    private fun content(m: Map<String, SyncRow>, known: Map<String, SyncRow> = m) = m.filterValues { it.value != null }.map { (k, v) ->
        val o = JSONObject(v.value!!)
        listOf("created", "updated", "revision").forEach(o::remove)
        if (k !in known) { o.remove("id"); o.remove("time") }
        (if (k in known) k else k.table + "/new") + " " + o.keys().asSequence().sorted().map { "$it=${o.get(it)}" }.joinToString()
    }.sorted()
    private suspend fun snapshot(r: Repository) = r.readReviews().let { set -> content(set.records) to set.reviews.map { it.conflict.id }.toSet() }

    @Test fun records() = every(ConflictScenarios.Set.RECORDS)
    @Test fun routine() = every(ConflictScenarios.Set.ROUTINE)
    @Test fun stash() = every(ConflictScenarios.Set.STASH)
    @Test fun duplicates() = every(ConflictScenarios.Set.DUPLICATES)
    @Test fun resolution() = every(ConflictScenarios.Set.RESOLUTION)
    @Test fun identical() = every(ConflictScenarios.Set.PT0032)

    /** The files of followup 19 are ordinary backups of these states: restored with Replace, as the owner does. */
    @Test fun restoredFiles() {
        for (set in listOf(ConflictScenarios.Set.RECORDS, ConflictScenarios.Set.STASH, ConflictScenarios.Set.RESOLUTION)) every("${set.name} restored") {
            val source = stores.scenario(set).first
            val text = Backup(source, stores.settings(source)).export()
            stores.store("restored-${System.nanoTime()}").also { Backup(it, stores.settings(it)).import(text, applyLegacySettings = true, replace = true, replaceConfirmed = true) }
        }
    }

    @Test fun backupVersions() = every("backup versions") { stores.backupReview(false) }
    @Test fun backupRestoresDeleted() = every("backup restores deleted") { stores.backupReview(true) }

    /** A choice confirmed after the records changed stores nothing and asks again. */
    @Test fun staleOutcomeIsRefused() = runBlocking {
        val a = stores.scenario(ConflictScenarios.Set.RECORDS).first
        val (l, list) = items(a)
        val item = list.first { it.review.kind == ReviewKind.EDIT_OR_DELETE }
        val action = detailOf(item, l).options.first().action
        val shown = (a.previewReview(item.id, action) as ReviewPreview.Ready).outcome
        val other = list.first { it.review.kind == ReviewKind.EDITS && it.review.subjects.single().startsWith("sessions/") }
        val otherAction = detailOf(other, l).options.first().action
        a.resolveReview(other.id, otherAction, (a.previewReview(other.id, otherAction) as ReviewPreview.Ready).outcome)
        val before = snapshot(a)
        val result = runCatching { a.resolveReview(item.id, action, shown) }
        assertTrue("$result", result.exceptionOrNull() is ReviewChanged)
        assertEquals(before, snapshot(a))
        // A review that is already settled cannot be settled again.
        assertTrue(a.previewReview(other.id, otherAction) is ReviewPreview.Refused)
    }

    @Test fun theChoiceSurvivesARestart() = runBlocking {
        val a = stores.store("restart"); val b = stores.store("restart-peer")
        ConflictScenarios.prepare(ConflictScenarios.Set.RECORDS, a, b, stores.settings(a), java.time.LocalDate.of(2026, 12, 18), java.time.ZoneId.of("UTC"))
        val (l, list) = items(a)
        val item = list.first { it.review.kind == ReviewKind.EDIT_OR_DELETE }
        val action = detailOf(item, l).options.single { it.deletes }.action
        a.resolveReview(item.id, action, (a.previewReview(item.id, action) as ReviewPreview.Ready).outcome)
        val before = snapshot(a)
        a.db.close()
        val again = stores.store("restart")
        assertEquals(before, snapshot(again))
        assertNull(again.dao.session("fx2-c2-pump"))
        assertTrue(again.readReviews().reviews.none { it.conflict.id == item.id })
    }

    @Test fun refusalsExplainTheWorkingRoute() = runBlocking {
        val a = stores.scenario(ConflictScenarios.Set.STASH).first
        val (l, list) = items(a)
        for (kind in listOf(ReviewKind.OVERDRAWN, ReviewKind.ALLOCATION)) {
            val item = list.single { it.review.kind == kind }
            assertTrue(item.held)
            assertTrue(a.previewReview(item.id, ReviewAction.KeepBoth) is ReviewPreview.Refused)
            assertTrue(missingChoice(item.review, Records(l.set.records))!!.startsWith("Keep both is not possible"))
        }
    }

    @Test fun namesAreUsedOnlyWhenKnown() = runBlocking {
        val set = stores.scenario(ConflictScenarios.Set.RECORDS).first.readReviews()
        val review = set.reviews.first { it.versions.isNotEmpty() }
        assertEquals(listOf("This device", "Other device"), ReviewText(s, set.records).origins(ordered(review)))
        assertEquals(listOf("This device", "Partner phone"), ReviewText(s, set.records, "Partner phone").origins(ordered(review)))
    }
}

private val SHOWN = listOf("sessions", "feedings", "bags", "devices", "formula_profiles")
private val String.table get() = substringBefore('/')
