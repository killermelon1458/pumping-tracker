package app.pumping.scenario

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.PumpingApp
import app.pumping.data.*
import app.pumping.sync.SyncConflict
import app.pumping.sync.correctWithdrawal
import app.pumping.sync.mergeDuplicateSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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

/** Followup 18 CP2: every conflict set yields the engine's real reviews, resolvable with the real handlers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class ConflictScenariosTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val folder = File(System.getProperty("java.io.tmpdir"), "conflict-test-${System.nanoTime()}").apply { mkdirs() }
    private val opened = mutableListOf<PumpDatabase>()
    private val scopes = mutableListOf<CoroutineScope>()
    private val anchor = LocalDate.of(2026, 12, 18)
    private val zone = ZoneId.of("America/Chicago")

    @After fun close() {
        opened.forEach { it.close() }
        scopes.forEach { it.cancel() }
        folder.deleteRecursively()
    }

    private class Run(val a: Repository, val b: Repository, val expected: List<ConflictScenarios.Expected>, val bFile: File)

    private suspend fun run(set: ConflictScenarios.Set): Run {
        val n = opened.size
        val hosted = File(folder, "${set.id}-$n-a.db")
        val peer = File(folder, "${set.id}-$n-b.db")
        val a = Repository(ConflictScenarios.peer(context, hosted).also { opened += it })
        val b = Repository(ConflictScenarios.peer(context, peer).also { opened += it })
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { scopes += it }
        val settings = SettingsStore(context, a.dao, PreferenceDataStoreFactory.create(scope = scope) { File(folder, "${set.id}-$n.preferences_pb") })
        return Run(a, b, ConflictScenarios.prepare(set, a, b, settings, anchor, zone), peer)
    }

    private fun SyncConflict.contains(marker: String) = data.contains(marker) || bags.contains(marker) || id == marker

    private suspend fun matched(r: Run): Map<ConflictScenarios.Expected, SyncConflict> {
        val conflicts = r.a.db.syncDao().allConflicts()
        return r.expected.associateWith { e ->
            conflicts.firstOrNull { it.kind == e.kind && it.summary.contains(e.summary) && it.contains(e.marker) }
                ?: error("${e.code} missing: wanted ${e.kind} '${e.summary}' with ${e.marker}; got ${conflicts.map { it.kind + ":" + it.summary }}")
        }
    }

    @Test fun everySetProducesItsReviewsOnBothReplicas() = runBlocking {
        for (set in ConflictScenarios.Set.entries) {
            val r = run(set)
            val found = matched(r)
            assertEquals(set.name, r.expected.size, found.size)
            // Both devices see the same reviews (the hosted replica is the one shown).
            assertEquals(set.name, r.a.db.syncDao().allConflicts().map { it.id }.toSet(), r.b.db.syncDao().allConflicts().map { it.id }.toSet())
        }
    }

    @Test fun recordControlsRaiseNothing() = runBlocking {
        val r = run(ConflictScenarios.Set.RECORDS)
        val conflicts = r.a.db.syncDao().allConflicts()
        assertEquals(7, conflicts.size)
        for (control in listOf("fx2-r1-pump", "fx2-r2-pump-a", "fx2-r2-pump-b")) assertTrue(control, conflicts.none { it.contains(control) })
        assertEquals("Synthetic: the same edit on both devices", r.a.dao.session("fx2-r1-pump")!!.notes)
        assertNotNull(r.a.dao.session("fx2-r2-pump-a")); assertNotNull(r.a.dao.session("fx2-r2-pump-b"))
    }

    @Test fun choosingAVersionConvergesAndPersistsAcrossRestart() = runBlocking {
        val r = run(ConflictScenarios.Set.RECORDS)
        val c1 = matched(r).entries.single { it.key.code == "C1" }.value
        val groups = JSONObject(c1.data).getJSONArray("groups")
        val versionB = (0 until groups.length()).map { groups.getString(it) }
            .single { id -> r.b.sync.groups().any { it.id == id && it.payload.contains("device B") } }
        r.a.sync.selectVersion(c1.id, versionB)
        ConflictScenarios.exchange(r.a, r.b)
        for (replica in listOf(r.a, r.b)) {
            assertEquals("Synthetic: corrected on device B", replica.dao.session("fx2-c1-pump")!!.notes)
            assertTrue(replica.db.syncDao().allConflicts().none { it.id == c1.id })
        }
        // Restart: reopen replica B from its file; the decision and the other reviews persist.
        opened.last().close()
        val reopened = Repository(ConflictScenarios.peer(context, r.bFile).also { opened += it })
        assertEquals("Synthetic: corrected on device B", reopened.dao.session("fx2-c1-pump")!!.notes)
        assertEquals(6, reopened.db.syncDao().allConflicts().size)
    }

    @Test fun deleteEditKeepsTheEditWhenChosen() = runBlocking {
        val r = run(ConflictScenarios.Set.RECORDS)
        val c2 = matched(r).entries.single { it.key.code == "C2" }.value
        assertNotNull(r.a.dao.session("fx2-c2-pump")) // both intentions preserved until a choice
        val edit = r.a.sync.groups().single { it.payload.contains("edited on device A") }
        r.a.sync.selectVersion(c2.id, edit.id)
        ConflictScenarios.exchange(r.a, r.b)
        assertEquals("Synthetic: edited on device A", r.b.dao.session("fx2-c2-pump")!!.notes)
    }

    @Test fun stashReviewsHoldBagsAndRefuseKeepBoth() = runBlocking {
        val r = run(ConflictScenarios.Set.STASH)
        val found = matched(r)
        for (code in listOf("C8", "C9")) {
            val conflict = found.entries.first { it.key.code == code }.value
            assertTrue(code, runCatching { r.a.sync.keepBoth(conflict.id) }.isFailure)
        }
        val c8 = found.entries.first { it.key.code == "C8" }.key.marker
        assertTrue(r.a.db.syncDao().held(c8))
        // Feeding intake is preserved even though the bag is overdrawn.
        assertEquals(150_000L, r.a.feeding.allFeedings().filter { it.id.startsWith("fx2-c8-feed") }.sumOf { it.total })
    }

    @Test fun correctingTheOverdrawnAllocationReleasesTheBag() = runBlocking {
        val r = run(ConflictScenarios.Set.STASH)
        val found = matched(r)
        val (expected, conflict) = found.entries.first { it.key.code == "C8" }
        val bag = expected.marker
        val withdrawal = r.a.feeding.allWithdrawals().single { it.id == "fx2-c8-w-b" }
        // Device B's feed really took only 40 mL from this bag: 80 + 40 = 120 mL, the bag's content.
        r.a.correctWithdrawal(conflict.id, requireNotNull(withdrawal.movementId), 40_000)
        ConflictScenarios.exchange(r.a, r.b)
        for (replica in listOf(r.a, r.b)) {
            assertEquals(0L, replica.dao.remaining(bag))
            assertTrue(replica.db.syncDao().allConflicts().none { it.kind == "INVENTORY" })
            assertEquals(150_000L, replica.feeding.allFeedings().filter { it.id.startsWith("fx2-c8-feed") }.sumOf { it.total })
        }
    }

    @Test fun duplicatesMergeOrKeepBoth() = runBlocking {
        val r = run(ConflictScenarios.Set.DUPLICATES)
        val found = matched(r)
        val pumps = found.entries.first { it.key.code == "C10" }.value
        r.a.mergeDuplicateSessions(pumps.id, "fx2-c10-pump-a")
        val feeds = found.entries.first { it.key.code == "C11" }.value
        r.a.sync.keepBoth(feeds.id)
        ConflictScenarios.exchange(r.a, r.b)
        for (replica in listOf(r.a, r.b)) {
            assertNull(replica.dao.session("fx2-c10-pump-b"))
            assertEquals(1, replica.dao.allBags().size) // the linked bag follows the surviving record
            assertEquals(2, replica.feeding.allFeedings().size)
            assertTrue(replica.db.syncDao().allConflicts().isEmpty())
        }
    }

    @Test fun routineAndKnownDefectAreRoutineReviews() = runBlocking {
        for (set in listOf(ConflictScenarios.Set.ROUTINE, ConflictScenarios.Set.PT0032)) {
            val r = run(set)
            assertTrue(set.name, r.a.db.syncDao().allConflicts().any { it.summary == "Competing power-pump routines" })
        }
        // PT-0032: both competing baselines are identical, so the review is false.
        val r = run(ConflictScenarios.Set.PT0032)
        val baselines = r.a.sync.groups().filter { it.payload.contains("fx2-r3-power-ph") }
        assertEquals(1, baselines.map { it.payload }.toSet().size)
        assertTrue(baselines.size >= 2)
    }

    @Test fun preparationIsResettable() = runBlocking {
        val first = run(ConflictScenarios.Set.RESOLUTION)
        val again = run(ConflictScenarios.Set.RESOLUTION) // fresh files, as Reset gives
        assertEquals(first.a.db.syncDao().allConflicts().map { it.kind to it.summary }, again.a.db.syncDao().allConflicts().map { it.kind to it.summary })
    }
}
