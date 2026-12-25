package app.pumping.scenario

import app.pumping.data.*
import app.pumping.sync.*
import app.pumping.ui.review.*
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a person reads before choosing, for every review kind (followup 23 CP2). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReviewWordsTest {
    private val stores = ReviewStores(); private val zone = TimeZone.getDefault()
    @Before fun utc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    @After fun close() { stores.close(); TimeZone.setDefault(zone) }

    private fun loaded(r: Repository) = runBlocking { val set = r.readReviews(); val text = ReviewText(Settings(displayUnit = "mL", stashInputUnit = "mL", clock24 = true), set.records); LoadedReviews(set, text, reviewItems(set, text)) }
    private fun about(l: LoadedReviews, id: String) = l.items.single { id in it.review.conflict.data }.let { it to detailOf(it, l) }

    @Test fun backupReviewsSayWhereTheyComeFromAndNameTheChoice() {
        val l = loaded(runBlocking { stores.backupItems() }); assertEquals(3, l.items.size)
        val (item, d) = about(l, "wearable")
        assertEquals("Saved pump · Wearable", item.title); assertEquals("From an imported backup. Its copy of this saved pump differs from yours.", item.reason)
        assertEquals("Your copy stays in use until you choose. The import changed nothing about it.", d.waiting)
        assertEquals(listOf("Keep Wearable hidden from your list", "Show Wearable in your list, as in the backup"), d.options.map { it.label })
        assertEquals(listOf("In your list"), d.comparisons.single().different.map { it.label })
        assertEquals(listOf("No, hidden (archived)", "Yes"), d.comparisons.single().different.single().values)
        assertEquals(listOf("Keep Gentle hidden from your list", "Show Gentle in your list, as in the backup"), about(l, "gentle").second.options.map { it.label })
        val pump = l.items.single { it.title == "Pump · started 23 Dec 2026 · 04:26" }; val p = detailOf(pump, l)
        assertEquals(listOf("Keep 140 mL", "Use 130 mL from the backup"), p.options.map { it.label })
    }

    /** No kind leaves a time unexplained, uses the word active, or offers two choices that read the same. */
    @Test fun everyKindNamesItsTimesAndItsChoices() {
        val time = Regex("""\d{1,2} \w{3} \d{4}|\d{1,2}:\d{2}""")
        val stores = ConflictScenarios.Set.entries.map { set -> runBlocking { stores.scenario(set).first } } + runBlocking { listOf(stores.backupReview(true), stores.backupReview(false), stores.backupItems()) }
        val kinds = mutableSetOf<ReviewKind>()
        for (l in stores.map(::loaded)) for (item in l.items) {
            kinds += item.review.kind; val d = detailOf(item, l)
            for (text in listOf(item.title, item.context)) if (time.containsMatchIn(text)) assertTrue(text, Regex("started|taken|stored").containsMatchIn(text))
            assertFalse(d.options.any { Regex("(?i)\\bactive\\b|keep it archived").containsMatchIn(it.label) })
            assertEquals(d.options.map { it.label }, d.options.map { it.label }.distinct())
            assertTrue(item.reason.isNotBlank() && item.reason.endsWith("."))
        }
        assertTrue("missing ${ReviewKind.entries - kinds}", (ReviewKind.entries - kinds).isEmpty())
    }
}
