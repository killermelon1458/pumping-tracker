package app.pumping

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import app.pumping.domain.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class UnitSettingsTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private lateinit var db: PumpDatabase
    private lateinit var file: File
    private lateinit var job: Job
    private lateinit var preferences: androidx.datastore.core.DataStore<Preferences>
    private lateinit var store: SettingsStore

    private fun open() {
        job = SupervisorJob()
        preferences =
            PreferenceDataStoreFactory.create(
                scope = CoroutineScope(job + Dispatchers.IO),
                produceFile = { file },
            )
        store = SettingsStore(context, db.dao(), preferences)
    }

    @Before
    fun setup() {
        db =
            Room.inMemoryDatabaseBuilder(context, PumpDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        file = File(context.cacheDir, "units-${UUID.randomUUID()}.preferences_pb")
        open()
    }

    @After
    fun close() = runBlocking {
        job.cancelAndJoin()
        db.close()
        file.delete()
        Unit
    }

    @Test
    fun oldPreferenceInitializesBothAndIndependentChangesPersist() = runBlocking {
        preferences.edit { it[stringPreferencesKey("unit")] = "mL" }
        assertEquals("mL", store.settings.first().pumpingInputUnit)
        assertEquals("mL", store.settings.first().displayUnit)
        store.string("inputUnit", "oz")
        assertEquals("mL", store.settings.first().displayUnit)
        job.cancelAndJoin()
        open()
        assertEquals("oz", store.settings.first().pumpingInputUnit)
        assertEquals("mL", store.settings.first().displayUnit)
        store.string("displayUnit", "oz")
        assertEquals("oz", store.settings.first().pumpingInputUnit)
        store.string("inputUnit", "mL")
        assertEquals("oz", store.settings.first().displayUnit)
    }

    @Test
    fun oldImportedPreferenceAcknowledgementIsPreserved() = runBlocking {
        db.dao().putLegacyPreferences(LegacyPreferences(token = "old", json = "{\"unit\":\"oz\"}"))
        preferences.edit {
            it[stringPreferencesKey("unit")] = "mL"
            it[stringPreferencesKey("legacy-ack-unit")] = "old"
        }
        assertEquals("mL", store.settings.first().pumpingInputUnit)
        assertEquals("mL", store.settings.first().displayUnit)
    }

    @Test
    fun independentChoicesOverrideOnlyTheirImportedSetting() = runBlocking {
        db.dao().putLegacyPreferences(LegacyPreferences(token = "new", json = "{\"unit\":\"mL\"}"))
        store.string("inputUnit", "oz")
        assertEquals("oz", store.settings.first().pumpingInputUnit)
        assertEquals("mL", store.settings.first().displayUnit)
        store.string("displayUnit", "oz")
        assertEquals("oz", store.settings.first().pumpingInputUnit)
        job.cancelAndJoin()
        open()
        assertEquals("oz", store.settings.first().pumpingInputUnit)
        assertEquals("oz", store.settings.first().displayUnit)
    }

    @Test
    fun canonicalQuantitiesRoundTripWithoutDrift() {
        val values =
            listOf(0L, 1L, 2L, 29574L, 100000L, Volume.MAX) +
                List(1000) { kotlin.random.Random(it).nextLong(Volume.MAX) }
        for (quantity in values) {
            var text = Volume.format(quantity, "oz", 5)
            repeat(10) {
                text = Volume.convertInput(text, "oz", "mL")
                assertEquals(quantity, Volume.parse(text, "mL"))
                text = Volume.convertInput(text, "mL", "oz")
                assertEquals(quantity, Volume.parse(text, "oz"))
            }
        }
        assertEquals("", Volume.convertInput("", "oz", "mL"))
    }

    @Test
    fun savedDataAndNativeBackupRetainIndependentSettings() = runBlocking {
        val repo = Repository(db)
        val quantity = Volume.parse("100", "mL")
        val session = Session(start = 1000, end = 61000, activeSeconds = 60, volume = quantity)
        repo.saveSession(session, listOf(Allocation(quantity, "Fridge", 4)))
        store.string("inputUnit", "mL")
        store.string("displayUnit", "oz")
        assertEquals(
            "3.38",
            Volume.format(db.dao().session(session.id)!!.volume, store.settings.first().displayUnit),
        )
        val exported = Backup(repo, store).export()
        val prefs = JSONObject(exported).getJSONObject("preferences_snapshot")
        assertEquals("mL", prefs.getString("inputUnit"))
        assertEquals("oz", prefs.getString("displayUnit"))
        store.string("inputUnit", "oz")
        store.string("displayUnit", "mL")
        Backup(repo, store).import(exported, applyLegacySettings = true)
        assertEquals("mL", store.settings.first().pumpingInputUnit)
        assertEquals("oz", store.settings.first().displayUnit)
        assertEquals(quantity, db.dao().allBags().single().initial)
        assertEquals(quantity, db.dao().session(session.id)!!.volume)
    }

    @Test
    fun enteringOuncesAndDisplayingMillilitersUsesUSConversion() {
        assertEquals("29.57", Volume.format(Volume.parse("1", "oz"), "mL"))
        assertEquals("1", Volume.format(Volume.parse("29.57353", "mL"), "oz"))
    }

    private suspend fun assertUnits(pump: String, feed: String, stash: String, display: String) {
        val actual = store.settings.first()
        assertEquals(pump, actual.pumpingInputUnit)
        assertEquals(feed, actual.feedingInputUnit)
        assertEquals(stash, actual.stashInputUnit)
        assertEquals(display, actual.displayUnit)
    }

    @Test fun cleanDefaultsAndThreeIndependentChoicesSurviveRestart() = runBlocking {
        assertUnits("oz", "oz", "oz", "oz")
        store.string("pumpingInputUnit", "mL")
        assertUnits("mL", "oz", "oz", "oz")
        store.string("stashInputUnit", "mL")
        assertUnits("mL", "oz", "mL", "oz")
        store.string("displayUnit", "mL")
        assertUnits("mL", "oz", "mL", "mL")
        store.string("feedingInputUnit", "mL")
        store.string("pumpingInputUnit", "oz")
        job.cancelAndJoin(); open()
        assertUnits("oz", "mL", "mL", "mL")
    }

    @Test fun migrationFillsOnlyMissingKeysAndNeverReseedsOnRestart() = runBlocking {
        preferences.edit {
            it[stringPreferencesKey("inputUnit")] = "mL"
            it[stringPreferencesKey("feedingInputUnit")] = "oz"
            it[stringPreferencesKey("displayUnit")] = "oz"
        }
        assertUnits("mL", "oz", "mL", "oz")
        preferences.edit { it[stringPreferencesKey("inputUnit")] = "oz" }
        job.cancelAndJoin(); open()
        assertUnits("mL", "oz", "mL", "oz")
        val readers = List(8) { async { store.settings.first() } }.awaitAll()
        assertTrue(readers.all { it.pumpingInputUnit == "mL" && it.feedingInputUnit == "oz" })
    }

    @Test fun oldGlobalOverlayAcknowledgementCannotUndoWorkflowChanges() = runBlocking {
        db.dao().putLegacyPreferences(LegacyPreferences(token="accepted", json="{\"inputUnit\":\"oz\",\"displayUnit\":\"oz\"}"))
        preferences.edit {
            it[stringPreferencesKey("inputUnit")] = "mL"
            it[stringPreferencesKey("legacy-ack-inputUnit")] = "accepted"
        }
        assertUnits("mL", "mL", "mL", "oz")
        store.string("feedingInputUnit", "oz")
        job.cancelAndJoin(); open()
        assertUnits("mL", "oz", "mL", "oz")
    }

    @Test fun unacknowledgedIOSOverlayMigratesThenIndependentChoicesWin() = runBlocking {
        db.dao().putLegacyPreferences(LegacyPreferences(token="ios", json="{\"unit\":\"mL\"}"))
        assertUnits("mL", "mL", "mL", "mL")
        store.string("feedingInputUnit", "oz")
        store.string("displayUnit", "oz")
        job.cancelAndJoin(); open()
        assertUnits("mL", "oz", "mL", "oz")
    }

    @Test fun nativeV6RoundTripRestoresIndependentPreferencesOnlyWhenRequested() = runBlocking {
        val backup = Backup(Repository(db), store)
        store.string("pumpingInputUnit", "mL"); store.string("stashInputUnit", "mL")
        val text = backup.export()
        val root = JSONObject(text)
        assertEquals(6, root.getInt("version"))
        assertEquals("oz", root.getJSONObject("preferences_snapshot").getString("feedingInputUnit"))
        store.string("pumpingInputUnit", "oz"); store.string("feedingInputUnit", "mL")
        backup.import(text)
        assertUnits("oz", "mL", "mL", "oz")
        backup.import(text, applyLegacySettings=true)
        assertUnits("mL", "oz", "mL", "oz")
        job.cancelAndJoin(); open()
        assertUnits("mL", "oz", "mL", "oz")
        assertEquals(8, db.openHelper.readableDatabase.version)
    }

    @Test fun olderBackupGlobalAndPartialPreferencesRestoreWithoutResettingOtherChoices() = runBlocking {
        val backup = Backup(Repository(db), store)
        val root = JSONObject(backup.export())
        root.put("preferences_snapshot", JSONObject().put("inputUnit", "mL").put("displayUnit", "oz"))
        backup.import(root.toString(), applyLegacySettings=true)
        assertUnits("mL", "mL", "mL", "oz")
        root.put("preferences_snapshot", JSONObject().put("feedingInputUnit", "oz"))
        backup.import(root.toString(), applyLegacySettings=true)
        assertUnits("mL", "oz", "mL", "oz")
        root.put("preferences_snapshot", JSONObject().put("unit", "oz").put("stashInputUnit", "mL"))
        backup.import(root.toString(), applyLegacySettings=true)
        assertUnits("oz", "oz", "mL", "oz")
    }

    @Test fun invalidUnitImportAndWriteLeavePreferencesAndRecordsUntouched() = runBlocking {
        val repo = Repository(db)
        val record = Session(start=1000,end=61000,activeSeconds=60,volume=100000)
        repo.saveSession(record, emptyList())
        val backup = Backup(repo, store)
        val root = JSONObject(backup.export())
        root.getJSONObject("preferences_snapshot").put("feedingInputUnit", "liters")
        assertTrue(runCatching { backup.import(root.toString(),applyLegacySettings=true) }.isFailure)
        assertTrue(runCatching { store.string("stashInputUnit", "liters") }.isFailure)
        assertUnits("oz", "oz", "oz", "oz")
        assertEquals(record, repo.dao.session(record.id))
    }
}
