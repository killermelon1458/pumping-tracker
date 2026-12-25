package app.pumping.scenario

import app.pumping.*
import app.pumping.data.*
import app.pumping.sync.*
import app.pumping.ui.review.*
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Followup 22: what the owner did with the followup 19 files. All seven are imported one after the other into shared history
 * on one of two paired devices. No import or choice hides an unrelated record, every offered choice works or is refused with a
 * reason, and both devices end with the same records.
 */
abstract class FixtureSequence {
    private val stores = PairedStores()
    @After fun close() = stores.close()
    private val zone = ZoneId.of("America/Chicago")
    private val anchor = LocalDate.of(2026, 12, 23)

    /** The delivered files when PUMPING_DELIVERED_FIXTURES names their folder, otherwise the same states made again. */
    private suspend fun files(): List<Pair<String, String>> {
        System.getenv("PUMPING_DELIVERED_FIXTURES")?.let { dir ->
            return File(dir).listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }.map { it.name to it.readText() }
        }
        val full = stores.store()
        FullTrackingDataset.generate(full, stores.settings(full), FullTrackingDataset.Options(anchor, zone))
        return listOf("full" to stores.backup(full).export()) + ConflictScenarios.Set.entries.map { set ->
            val a = stores.store()
            ConflictScenarios.prepare(set, a, stores.store(), stores.settings(a), anchor, zone)
            set.id to stores.backup(a).export()
        }
    }

    /** [pick] chooses among the offered choices of each review; null leaves every review open. */
    private suspend fun sequence(share: Boolean, name: String, full: Boolean, pick: ((Int) -> Int)?): List<String> {
        val problems = mutableListOf<String>(); val refused = mutableListOf<String>()
        val a = stores.store(); val b = stores.store()
        a.saveSession(Session("own", 1_000_000, 2_200_000, 1200, 90_000)); b.saveSession(Session("peer", 90_000_000, 91_200_000, 1200, 80_000))
        if (share) stores.share(a, b) else stores.merge(a, b)
        val all = files().drop(if (full) 0 else 1)
        for ((file, text) in all) {
            val before = records(a)
            try { stores.backup(a).import(text, sharedConfirmed = true) } catch (e: Exception) { problems += "$name $file: import failed ${e.javaClass.simpleName} ${e.message}"; continue }
            stores.exchange(a, b)
            val after = records(a)
            val gone = before.filter { (k, v) -> after[k] != v }.keys
            if (gone.isNotEmpty()) problems += "$name $file: import hid or changed ${gone.size}: ${whereabouts(a, gone).toSortedMap().entries.take(12)}"
            if (records(b) != after) problems += "$name $file: devices differ"
            var steps = 0
            while (true) {
                val loaded = loadedReviews(a)
                val items = loaded.items
                if (steps == 0 && (pick != null || file == all.last().first)) for (item in items) for (action in offeredChoices(item, loaded)) try {
                    val answer = a.previewReview(item.id, action)
                    if (answer is ReviewPreview.Refused) refused += refusal(answer.reason, item.review, action)
                    if (answer is ReviewPreview.Failed) problems += "$name $file: failed '${item.title}' $action"
                }
                    catch (e: Exception) { problems += "$name $file: CRASH in preview '${item.title}' ${item.review.kind} $action ${e.javaClass.simpleName}: ${e.message}" }
                if (pick == null) break
                val state = records(a)
                val done = items.firstNotNullOfOrNull { item ->
                    val offered = offeredChoices(item, loaded)
                    val order = offered.indices.sortedBy { if (it == pick(offered.size)) -1 else it }
                    order.firstNotNullOfOrNull { i -> runCatching { a.previewReview(item.id, offered[i]) }.getOrNull()?.let { p -> (p as? ReviewPreview.Ready)?.let { Triple(item, offered[i], it.outcome) } } }
                } ?: break
                val (item, action, outcome) = done
                a.resolveReview(item.id, action, outcome)
                val now = records(a)
                val related = item.review.subjects.map { t -> "${t.substringBefore('/')}/${recordId(t)}" }.toSet()
                val lost = state.keys.filter { it !in now && it !in related && !it.startsWith("movements/") && !it.startsWith("session_phases/") && !it.startsWith("feeding_w") }
                if (lost.isNotEmpty()) problems += "$name $file: '${item.title}' $action removed $lost"
                assertTrue("$name $file does not settle", steps++ < 60)
            }
            // Milk stored twice is settled by correcting the pump, not by a choice.
            if (pick != null && reviews(a).any { it.kind != "ALLOCATION" }) problems += "$name $file: cannot settle ${loadedReviews(a).items.map { it.title + " " + it.review.kind }}"
            stores.exchange(a, b)
            if (records(b) != records(a)) problems += "$name $file: devices differ after resolving"
            if (reviews(b).map { it.id }.toSet() != reviews(a).map { it.id }.toSet()) problems += "$name $file: reviews differ"
        }
        // Refusals are for people: a stock correction that would still leave the bag short, or another item to settle first.
        val plain = listOf("The bag would still be short", "This version belongs with a record that another item", "The Stash bags linked to these pumps hold more", "These bags come from two different pumps")
        problems += refused.filter { r -> plain.none { r.startsWith(it) } }.map { "refused: $it" }
        return problems
    }

    protected fun run(share: Boolean, name: String, full: Boolean, pick: ((Int) -> Int)?) = runBlocking {
        assertEquals(emptyList<String>(), sequence(share, name, full, pick))
    }
}

// One class for each pair of runs, so they run beside each other.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class FixtureSequenceMergedOpenTest : FixtureSequence() {
    @Test fun mergedOpen() = run(false, "merge/open", true, null)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class FixtureSequenceSharedOpenTest : FixtureSequence() {
    @Test fun sharedOpen() = run(true, "share/open", true, null)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class FixtureSequenceFirstTest : FixtureSequence() {
    @Test fun mergedFirst() = run(false, "merge/first", false) { 0 }
    @Test fun sharedFirst() = run(true, "share/first", false) { 0 }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class FixtureSequenceLastTest : FixtureSequence() {
    @Test fun mergedLast() = run(false, "merge/last", false) { it - 1 }
    @Test fun sharedLast() = run(true, "share/last", false) { it - 1 }
}
