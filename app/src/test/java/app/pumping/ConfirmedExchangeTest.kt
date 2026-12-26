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

/** Followup 22 C: "both devices hold the same received changes" does not depend on what still waits for the owner's decision. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class ConfirmedExchangeTest {
    private val stores = PairedStores()
    @After fun close() = stores.close()
    private fun pump(id: String, day: Int, notes: String = "", profile: String? = null) =
        Session(id, day * 86_400_000L, day * 86_400_000L + 1_200_000, 1200, 100_000, notes = notes, created = 1, updated = 1, pumpProfileId = profile)

    private suspend fun paired(): Pair<Repository, Repository> {
        val a = stores.store(); val b = stores.store()
        a.saveSession(pump("p", 1)); stores.merge(a, b)
        return a to b
    }
    /** What the runtime requires before it stamps mutual verification, and before it accepts peer coverage. */
    private suspend fun confirmed(a: Repository, b: Repository): Boolean {
        val pa = a.sync.progress(); val pb = b.sync.progress()
        val mutual = pa.complete && pa == pb
        assertEquals("coverage agrees with mutual", mutual, a.sync.covers(pb) && b.sync.covers(pa))
        return mutual
    }

    @Test fun anOpenReviewDoesNotStopConfirmation() = runBlocking {
        val (a, b) = paired()
        assertTrue(confirmed(a, b))
        a.saveSession(pump("p", 1, notes = "on A")); b.saveSession(pump("p", 1, notes = "on B"))
        assertFalse(confirmed(a, b))
        a.sync.groups().forEach { b.sync.receive(it) }
        assertFalse("one way only", confirmed(a, b))
        stores.exchange(a, b)
        assertEquals(1, reviews(a).size)
        assertTrue("open review", confirmed(a, b))
        b.saveSession(pump("q", 3))
        assertFalse("a change not sent yet", confirmed(a, b))
        stores.exchange(a, b)
        assertTrue(confirmed(a, b))
    }

    /** A record whose parent is under review waits, received and held alike on both devices. */
    @Test fun aHeldDependentDoesNotStopConfirmation() = runBlocking {
        val a = stores.store(); a.saveSession(pump("parent", 2), listOf(Allocation(10_000, "Fridge", 4)))
        val b = stores.store(); stores.backup(b).import(stores.backup(a).export())
        a.saveSession(pump("parent", 2, "on A")); b.saveSession(pump("parent", 2, "on B"))
        val dataset = java.util.UUID.randomUUID().toString()
        for (r in listOf(a, b)) r.sync.adoptReviewedMerge(dataset, r.sync.joinManifest().stamp)
        a.saveSession(a.dao.session("parent")!!, listOf(Allocation(20_000, "Freezer", 180))); stores.exchange(a, b)
        // Until followup 24 a pump logged with an undecided saved pump waited like this too; now it is shown (PT-0053).
        for (r in listOf(a, b)) assertEquals("pending-dependency", a.sync.groups().last { it.payload.contains("Freezer") }.let { r.db.syncDao().receipt(it.id)!!.outcome })
        assertTrue(confirmed(a, b))
    }

    /** A change that is known to exist but has not arrived is a partial exchange, even when both devices lack it. */
    @Test fun aMissingChangeStopsConfirmation() = runBlocking {
        val (a, b) = paired()
        val c = stores.store(); c.sync.adoptDataset(a.sync.localState().dataset)
        c.saveSession(pump("first", 4)); c.saveSession(pump("second", 5))
        val second = c.sync.groups().last { it.payload.contains("second") }
        for (r in listOf(a, b)) r.sync.receive(second)
        assertFalse(confirmed(a, b))
        for (r in listOf(a, b)) r.sync.receive(c.sync.groups().single { it.payload.contains("first") })
        assertTrue(confirmed(a, b))
    }

    /** A change that was stored and not looked at yet, for example when the app stopped in between, is not received yet. */
    @Test fun aChangeNotLookedAtYetStopsConfirmation() = runBlocking {
        val (a, b) = paired()
        a.saveSession(pump("late", 6)); val late = a.sync.groups().last()
        b.db.syncDao().group(late)
        assertFalse(b.sync.progress().complete)
        b.sync.audit() // what the next start of the app does
        assertTrue(confirmed(a, b))
    }
}
