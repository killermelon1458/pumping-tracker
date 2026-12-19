package app.pumping.scenario

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.PumpingApp
import app.pumping.data.*
import app.pumping.domain.validateInventoryLedger
import app.pumping.domain.validateSession
import app.pumping.domain.validateSessionPhases
import app.pumping.sync.SemanticConflicts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Followup 18 CP1: the full tracking dataset (docs/gui/SYNTHETIC_SCENARIOS.md §3). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class FullTrackingDatasetTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val opened = mutableListOf<PumpDatabase>()
    private val scopes = mutableListOf<CoroutineScope>()
    private val folder = File(System.getProperty("java.io.tmpdir"), "fixture-test-${System.nanoTime()}").apply { mkdirs() }
    private val zone = ZoneId.of("America/Los_Angeles")
    private val anchor = LocalDate.of(2026, 11, 8) // the day after a daylight-saving change

    @After fun close() {
        opened.forEach { it.close() }
        scopes.forEach { it.cancel() }
        folder.deleteRecursively()
    }

    private fun store(): Pair<Repository, SettingsStore> {
        val db = Room.inMemoryDatabaseBuilder(context, PumpDatabase::class.java).allowMainThreadQueries().build().also { opened += it }
        val repo = Repository(db)
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { scopes += it }
        val file = File(folder, "settings-${opened.size}.preferences_pb")
        return repo to SettingsStore(context, repo.dao, PreferenceDataStoreFactory.create(scope = scope) { file })
    }

    private suspend fun generated(unit: String = "mL"): Triple<Repository, SettingsStore, FullTrackingDataset.Result> {
        val (repo, settings) = store()
        return Triple(repo, settings, FullTrackingDataset.generate(repo, settings, FullTrackingDataset.Options(anchor, zone, unit)))
    }

    /** Content comparison independent of the repository's random bag and movement IDs (bags by number). */
    private suspend fun projection(repo: Repository): List<String> {
        val bags = repo.dao.allBags()
        val number = bags.associate { it.id to it.number }
        return buildList {
            repo.dao.allSessions().sortedBy { it.id }.forEach { add(it.toString()) }
            repo.dao.allPhases().sortedBy { it.id }.forEach { add(it.toString()) }
            repo.dao.allPumpProfiles().sortedBy { it.id }.forEach { add(it.toString()) }
            repo.feeding.allFormulas().sortedBy { it.id }.forEach { add(it.copy(updated = 0).toString()) } // archiving stamps the clock
            repo.feeding.allFeedings().sortedBy { it.id }.forEach { add(it.copy(created = 0, updated = 0).toString()) }
            bags.forEach { add(it.copy(id = "#${it.number}", originId = "").toString()) }
            repo.dao.allMovements().map { "move #${number[it.bagId]} ${it.time} ${it.kind} ${it.delta} ${it.notes} ${it.oldLocation} ${it.newLocation}" }
                .sorted().forEach(::add)
            repo.feeding.allWithdrawals().map { "withdrawal ${it.id} ${it.feedingId} #${it.bagNumber} ${it.amount} ${it.time}" }
                .sorted().forEach(::add)
            repo.dao.deletions().filter { it.kind in listOf("session", "feeding") }.map { "deleted ${it.kind} ${it.id}" }.sorted().forEach(::add)
            add(repo.db.syncDao().currentJourney().toString())
        }
    }

    private fun assertSame(expected: List<String>, actual: List<String>) {
        val missing = expected - actual.toSet()
        val extra = actual - expected.toSet()
        assertTrue("missing: ${missing.take(3)}\nextra: ${extra.take(3)}", missing.isEmpty() && extra.isEmpty())
        assertEquals(expected.size, actual.size)
    }

    @Test fun deterministicForTheSameAnchor() = runBlocking {
        val (a, _, ra) = generated()
        val (b, _, rb) = generated()
        assertEquals(ra.sessions, rb.sessions)
        assertEquals(ra.feedings, rb.feedings)
        assertSame(projection(a), projection(b))
    }

    @Test fun recordsAreValidLinkedAndRaiseNoReview() = runBlocking {
        val (repo, _, result) = generated()
        val sessions = repo.dao.allSessions()
        val phases = repo.dao.allPhases()
        assertEquals(result.sessions.toSet(), sessions.map { it.id }.toSet())
        sessions.forEach { s -> validateSession(s); validateSessionPhases(s, phases.filter { it.sessionId == s.id }) }
        repo.feeding.allFeedings().forEach(::validateFeeding)
        val movements = repo.dao.allMovements()
        repo.dao.allBags().forEach { bag -> validateInventoryLedger(bag, movements.filter { it.bagId == bag.id }) }
        assertEquals(result.totalPumped, sessions.sumOf { it.volume })
        // A deliberately clean baseline: no semantic candidates and no stored review.
        assertEquals(emptyList<Any>(), SemanticConflicts.detect(repo))
        assertTrue(repo.db.syncDao().allConflicts().isEmpty())
    }

    @Test fun coversEveryTrackingFeatureInTheMatrix() = runBlocking {
        val (repo, settings, result) = generated()
        val sessions = repo.dao.allSessions().associateBy { it.id }
        val s = settings.settings.first()
        assertEquals("mL", s.displayUnit); assertEquals("mL", s.pumpingInputUnit); assertTrue(s.clock24); assertTrue(s.deep)
        assertEquals("Demo baby", s.child); assertTrue(s.goalEnd.isNotEmpty()); assertEquals("30", s.savingsPerLiter)

        val pumps = repo.dao.allPumpProfiles()
        assertEquals(PumpType.entries.toSet(), pumps.map { it.type }.toSet())
        val oldPump = pumps.single { it.archived }
        assertTrue(sessions.values.any { it.pumpProfileId == oldPump.id })
        assertTrue(sessions.values.any { it.pumpProfileId == null })
        val oldFormula = repo.feeding.allFormulas().single { it.archived }
        assertTrue(repo.feeding.allFeedings().any { it.formulaProfileId == oldFormula.id })

        val day = { t: Long -> Instant.ofEpochMilli(t).atZone(zone).toLocalDate() }
        assertTrue(sessions.values.any { it.left != null && it.right != null })
        assertTrue(sessions.values.any { it.volume == 0L })
        assertTrue(sessions.values.any { !it.elapsedKnown })
        assertTrue(sessions.values.any { it.mode == "TIMER" })
        assertTrue(sessions.values.any { day(it.start) != day(it.end) })
        assertEquals(BreastfeedingStatus.entries.toSet(), sessions.values.map { it.breastfedBefore }.toSet())
        assertEquals(PowerPumpStatus.entries.toSet(), sessions.values.map { it.powerStatus }.toSet())
        val routines = repo.dao.allPhases().groupBy { it.sessionId }
        assertEquals(mapOf("fx1-s-d3-3" to 5, "fx1-s-d5-4" to 3), routines.mapValues { it.value.size })
        assertTrue(sessions.values.any { it.powerStatus == PowerPumpStatus.POWER && it.id !in routines })
        // Empty days: no pump and no feed.
        listOf(4, 7, 13, 27).map { anchor.minusDays(it.toLong()) }.forEach { empty ->
            assertTrue(sessions.values.none { day(it.start) == empty })
            assertTrue(repo.feeding.allFeedings().none { day(it.start) == empty })
        }

        val bags = result.bags.mapValues { (_, id) -> requireNotNull(repo.dao.bag(id)) }
        val left = result.bags.mapValues { (_, id) -> repo.dao.remaining(id) }
        val ml = FullTrackingDataset::ml
        assertEquals(mapOf("A" to ml(20), "B" to ml(30), "D" to ml(50), "E" to ml(10), "F" to ml(50), "G" to 0L, "H" to ml(50)),
            left.filterKeys { !it.startsWith("R") })
        assertEquals(setOf("Fridge", "Freezer", "Deep Freezer"), bags.values.map { it.location }.toSet())
        assertEquals("Fridge", bags.getValue("B").location) // transferred from the freezer
        assertEquals("fx1-s-d1-1", bags.getValue("A").sourceSession)
        assertEquals("fx1-s-d1-1", bags.getValue("B").sourceSession)
        assertNull(bags.getValue("F").sourceSession)
        assertTrue(bags.getValue("G").expires < Instant.now().toEpochMilli())
        assertEquals(setOf("ADD", "TRANSFER", "Feeding", "Donation", "Other", "Discard"),
            repo.dao.allMovements().map { it.kind }.toSet())
        assertEquals(4, repo.feeding.allWithdrawals().size)
        assertEquals(2, repo.feeding.allWithdrawals().count { it.feedingId == "fx1-f-d1-4" })

        val feeds = repo.feeding.allFeedings()
        assertEquals(FeedingSource.entries.toSet(), feeds.map { it.source }.toSet())
        assertTrue(feeds.any { it.breastfeeding && it.total == 0L && it.breastfeedingVolume == null })
        assertTrue(feeds.any { it.breastfeeding && it.breastfeedingVolume != null })
        assertTrue(feeds.any { it.breastfeeding && it.total > 0 })
        assertTrue(feeds.any { it.end == null })
        assertTrue(feeds.any { it.source == FeedingSource.FORMULA && it.formulaProfileId == null && it.formulaName.isNotEmpty() })

        assertTrue(repo.dao.isDeleted("session", result.deletedSession))
        assertTrue(repo.dao.isDeleted("feeding", result.deletedFeeding))
        assertNull(repo.dao.session(result.deletedSession))
        assertNull(repo.feeding.feeding(result.deletedFeeding))
    }

    @Test fun ouncePresetChangesOnlyDisplaySettings() = runBlocking {
        val (ml, _, _) = generated("mL")
        val (oz, settings, _) = generated("oz")
        assertEquals("oz", settings.settings.first().displayUnit)
        assertSame(projection(ml), projection(oz))
    }

    @Test fun nativeBackupRoundTripKeepsEveryRecordAndLink() = runBlocking {
        val (repo, settings, _) = generated()
        val text = Backup(repo, settings).export()
        val (target, targetSettings) = store()
        Backup(target, targetSettings).import(text)
        assertSame(projection(repo), projection(target))
    }
}
