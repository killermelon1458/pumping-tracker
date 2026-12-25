package app.pumping

import app.pumping.data.*
import app.pumping.sync.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Followup 22 A: importing ordinary backups while paired adds records and never hides, removes or changes unrelated ones. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class PairedImportTest {
    private val stores = PairedStores()
    @After fun close() = stores.close()

    private val hour = 3_600_000L
    private fun pump(id: String, day: Int, notes: String = "", profile: String? = null) =
        Session(id, 1_700_000_000_000L + day * 24 * hour, 1_700_000_000_000L + day * 24 * hour + 1_200_000, 1200, 100_000,
            notes = notes, created = 1, updated = 1, pumpProfileId = profile)
    private fun feed(id: String, day: Int) = Feeding(id, 1_700_000_000_000L + day * 24 * hour + 6 * hour, null, 90_000,
        FeedingSource.FORMULA, null, 90_000, null, created = 1, updated = 1)

    private suspend fun import(repo: Repository, text: String) = stores.backup(repo).import(text, sharedConfirmed = true)

    /** Two ordinary phones, one shared saved pump, paired; then two older backups imported on A. */
    private suspend fun scenario(share: Boolean, choice: Int?): List<String> {
        val a = stores.store(); val b = stores.store()
        a.savePumpProfile(PumpProfile("home", PumpType.STATIONARY, "Home pump"))
        for (d in 1..4) a.saveSession(pump("a$d", d, profile = "home"))
        val first = stores.backup(a).export()
        for (d in 5..7) a.saveSession(pump("a$d", d, profile = "home"))
        val second = stores.backup(a).export()
        // Ordinary later use: records edited, and removed from this phone by restoring a smaller history.
        val c = stores.store()
        c.savePumpProfile(PumpProfile("home", PumpType.STATIONARY, "Home pump"))
        c.saveSession(pump("a1", 1, profile = "home"))
        c.saveSession(pump("own", 20)); c.saveFeeding(feed("own-feed", 20))
        b.saveSession(pump("peer", 21)); b.saveFeeding(feed("peer-feed", 21))
        if (share) stores.share(c, b) else stores.merge(c, b)
        c.saveSession(pump("a1", 1, notes = "edited after the backup", profile = "home"))
        c.savePumpProfile(PumpProfile("home", PumpType.STATIONARY, "Home pump, renamed"))
        stores.exchange(c, b)
        val before = records(c)
        assertEquals(before, records(b))
        val log = mutableListOf<String>()
        var known = before.keys + (1..4).map { "sessions/a$it" }
        suspend fun check(step: String) {
            for ((name, r) in listOf("A" to c, "B" to b)) {
                val now = records(r)
                val where = whereabouts(r, known)
                val lost = before.filter { (k, v) -> now[k] != v }
                val missing = where.filterValues { it != "present" }
                if (lost.isNotEmpty() || missing.isNotEmpty()) log += "$step on $name: changed or gone ${lost.keys.sorted()}; not visible ${missing.toSortedMap()}"
            }
            println("PAIRED-IMPORT share=$share choice=$choice $step reviews=${reviews(c).size} A=${records(c).size} B=${records(b).size} ${whereabouts(c, known).toSortedMap()}")
        }
        import(c, first); stores.exchange(c, b); check("first import")
        known = known + records(a).keys
        import(c, second); stores.exchange(c, b); check("second import")
        if (choice != null) {
            var steps = 0
            while (true) {
                val next = reviews(c).firstOrNull { it.groups().isNotEmpty() } ?: break
                assertTrue(steps++ < 10)
                c.sync.selectVersion(next.id, next.groups()[choice.coerceAtMost(next.groups().size - 1)])
            }
            stores.exchange(c, b)
            val chosenOld = setOf("sessions/a1", "pump_profiles/home")
            for ((name, r) in listOf("A" to c, "B" to b)) {
                val now = records(r)
                val lost = before.filter { (k, v) -> if (k in chosenOld) k !in now else now[k] != v }.keys + (known - now.keys)
                if (lost.isNotEmpty()) log += "resolved on $name: lost ${lost.sorted()} ${whereabouts(r, known).filterValues { it != "present" }.toSortedMap()}"
                assertTrue(reviews(r).isEmpty())
            }
            assertEquals(records(c), records(b))
            val cut = c.sync.checkpointCandidate(); c.sync.compact(cut.digest); b.sync.compact(cut.digest)
            println("PAIRED-IMPORT share=$share choice=$choice compacted ${whereabouts(c, known).toSortedMap()}")
            assertEquals(records(c), records(b))
        }
        return log
    }

    @Test fun mergePairedImportHidesNothing() = runBlocking { assertEquals(emptyList<String>(), listOf(null, 0, 1).flatMap { scenario(false, it) }) }
    @Test fun sharedPairedImportHidesNothing() = runBlocking { assertEquals(emptyList<String>(), listOf(null, 0, 1).flatMap { scenario(true, it) }) }

    /**
     * Two phones restored from one history, changed separately, then paired by Merge. The baseline that is not chosen for one
     * pump also carried a feed and stock use the other phone never had.
     */
    @Test fun choosingAVersionKeepsWhatOnlyTheOtherBaselineHad() = runBlocking {
        val first = stores.store()
        first.saveSession(pump("shared", 1), listOf(Allocation(60_000, "Fridge", 4)))
        val text = stores.backup(first).export()
        for (choice in 0..1) {
            val a = stores.store(); val b = stores.store()
            for (r in listOf(a, b)) stores.backup(r).import(text)
            val bag = a.dao.allBags().single()
            a.saveSession(pump("shared", 1, notes = "edited on A"))
            b.saveFeeding(Feeding("b-feed", bag.stored + hour, null, 20_000, FeedingSource.BREAST_MILK, 20_000, null, null, created = 1, updated = 1),
                listOf(FeedingWithdrawalRequest("b-use", bag.id, 20_000)))
            b.saveSession(pump("shared", 1, notes = "edited on B"))
            stores.merge(a, b)
            val review = reviews(a).single()
            a.sync.selectVersion(review.id, review.groups()[choice])
            stores.exchange(a, b)
            for (r in listOf(a, b)) {
                assertTrue(reviews(r).isEmpty())
                assertNotNull("choice $choice", r.feeding.feeding("b-feed"))
                assertEquals(40_000L, r.dao.remaining(bag.id))
                assertEquals("shared", r.dao.allBags().single().sourceSession)
            }
            assertEquals(records(a), records(b))
        }
    }
}
