package app.pumping.scenario

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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

/**
 * Followup 18 CP3: a two-peer exercise over the full synthetic history (docs/gui/SYNTHETIC_SCENARIOS.md §5). Two
 * persisted replicas with separate synthetic identities share the CP1 baseline, diverge offline, exchange through the
 * real engine, are resolved on one device, and converge without reappearance, also after a restart. No transport.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class TwoPeerExerciseTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val folder = File(System.getProperty("java.io.tmpdir"), "two-peer-${System.nanoTime()}").apply { mkdirs() }
    private val opened = mutableListOf<PumpDatabase>()
    private var scope: CoroutineScope? = null

    @After fun close() {
        opened.forEach { it.close() }
        scope?.cancel()
        folder.deleteRecursively()
    }

    private fun replica(name: String) = Repository(ConflictScenarios.peer(context, File(folder, name)).also { opened += it })

    private suspend fun Repository.ownGroup(conflict: SyncConflict): String {
        val replica = sync.localState().replica
        val ids = JSONObject(conflict.data).getJSONArray("groups").let { a -> (0 until a.length()).map { a.getString(it) } }
        return ids.single { id -> sync.groups().any { it.id == id && it.origin.startsWith(replica) } }
    }

    @Test fun fullHistoryDivergesResolvesOnOneDeviceAndConverges() = runBlocking {
        val a = replica("a.db")
        val bFile = "b.db"
        var b = replica(bFile)
        assertNotEquals(a.sync.localState().replica, b.sync.localState().replica)
        val dataset = a.sync.localState().dataset
        a.sync.adoptDataset(dataset); b.sync.adoptDataset(dataset)
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val settings = SettingsStore(context, a.dao, PreferenceDataStoreFactory.create(scope = scope!!) { File(folder, "a.preferences_pb") })
        val anchor = LocalDate.of(2026, 12, 18)
        val zone = ZoneId.of("America/Chicago")
        val baseline = FullTrackingDataset.generate(a, settings, FullTrackingDataset.Options(anchor, zone))
        ConflictScenarios.exchange(a, b)
        assertSameRecords(recordProjection(a), recordProjection(b))
        assertTrue(a.db.syncDao().allConflicts().isEmpty() && b.db.syncDao().allConflicts().isEmpty())

        // Offline on both devices.
        val edited = requireNotNull(a.dao.session("fx1-s-d1-0"))
        a.saveSession(edited.copy(notes = "Synthetic: corrected on A"))
        b.saveSession(edited.copy(notes = "Synthetic: corrected on B"))
        val removed = requireNotNull(a.dao.session("fx1-s-d2-1"))
        a.saveSession(removed.copy(notes = "Synthetic: kept on A"))
        b.deleteSession(removed.id)
        val power = requireNotNull(a.dao.session("fx1-s-d5-4"))
        a.saveSession(power, phases = listOf(PhaseKind.PUMP to 600L, PhaseKind.REST to 300L, PhaseKind.PUMP to 900L)
            .mapIndexed { i, (k, s) -> SessionPhase("${power.id}-ph$i", power.id, i, k, s) })
        b.saveSession(power.copy(activeSeconds = 1200), phases = listOf(PhaseKind.PUMP to 600L, PhaseKind.REST to 600L, PhaseKind.PUMP to 600L)
            .mapIndexed { i, (k, s) -> SessionPhase("${power.id}-ph$i", power.id, i, k, s) })
        val bag = baseline.bags.getValue("H") // 50 mL, untouched in the baseline
        val start = anchor.atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
        a.saveFeeding(Feeding("fx3-feed-a", start, start + 900_000, 30_000, FeedingSource.BREAST_MILK, 30_000, created = start, updated = start),
            listOf(FeedingWithdrawalRequest("fx3-w-a", bag, 30_000)))
        b.saveFeeding(Feeding("fx3-feed-b", start + 3_600_000, start + 4_500_000, 30_000, FeedingSource.BREAST_MILK, 30_000,
            created = start, updated = start), listOf(FeedingWithdrawalRequest("fx3-w-b", bag, 30_000)))
        val dupStart = anchor.atTime(23, 30).atZone(zone).toInstant().toEpochMilli()
        a.saveSession(Session("fx3-pump-a", dupStart, dupStart + 1_200_000, 1200, 100_000, created = dupStart, updated = dupStart))
        b.saveSession(Session("fx3-pump-b", dupStart + 30_000, dupStart + 1_230_000, 1200, 101_000, created = dupStart, updated = dupStart))
        ConflictScenarios.exchange(a, b)

        val conflicts = a.db.syncDao().allConflicts()
        assertEquals(5, conflicts.size)
        assertEquals(conflicts.map { it.id }.toSet(), b.db.syncDao().allConflicts().map { it.id }.toSet())
        fun find(kind: String, marker: String) = conflicts.first { it.kind == kind && (it.data.contains(marker) || it.bags.contains(marker)) }
        val c1 = find("STRUCTURAL", "fx1-s-d1-0")
        val c2 = find("DELETE_EDIT", "fx1-s-d2-1")
        val c7 = conflicts.first { it.summary == "Competing power-pump routines" }
        val c8 = find("INVENTORY", bag)
        val c10 = conflicts.first { it.kind == "SEMANTIC" && it.data.contains("fx3-pump-a") }

        // Resolve everything on device A only.
        a.sync.selectVersion(c1.id, b.ownGroup(c1))
        a.sync.selectVersion(c2.id, a.ownGroup(c2))
        a.sync.selectVersion(c7.id, a.ownGroup(c7))
        a.correctWithdrawal(c8.id, requireNotNull(b.feeding.allWithdrawals().single { it.id == "fx3-w-b" }.movementId), 20_000)
        a.mergeDuplicateSessions(c10.id, "fx3-pump-a")
        assertTrue(a.db.syncDao().allConflicts().isEmpty()) // five reviews, five explicit resolutions
        repeat(3) { ConflictScenarios.exchange(a, b) } // repeated delivery: nothing reappears

        for (replica in listOf(a, b)) {
            assertEquals(emptyList<SyncConflict>(), replica.db.syncDao().allConflicts())
            assertEquals("Synthetic: corrected on B", replica.dao.session("fx1-s-d1-0")!!.notes)
            assertEquals("Synthetic: kept on A", replica.dao.session("fx1-s-d2-1")!!.notes)
            assertEquals(listOf(600L, 300L, 900L), replica.dao.phases(power.id).map { it.seconds })
            assertEquals(0L, replica.dao.remaining(bag))
            assertNull(replica.dao.session("fx3-pump-b"))
            assertEquals(60_000L, replica.feeding.allFeedings().filter { it.id.startsWith("fx3-feed") }.sumOf { it.total })
        }
        assertSameRecords(recordProjection(a), recordProjection(b))

        // Restart device B: same records, no review returns.
        opened.remove(b.db as PumpDatabase).also { b.db.close() }
        b = replica(bFile)
        ConflictScenarios.exchange(a, b)
        assertTrue(b.db.syncDao().allConflicts().isEmpty())
        assertSameRecords(recordProjection(a), recordProjection(b))
    }
}
