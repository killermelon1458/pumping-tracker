package app.pumping

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.data.*
import app.pumping.sync.interfaceRecoveryEventId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Run only on dedicated synthetic installations through TrackingQualificationRunner. */
class TrackingUpgradeDeviceTest {
    private val regular = Session(id = "upgrade-v14-primary-pump", start = 1_600_000_000_000,
        end = 1_600_000_060_000, activeSeconds = 60, volume = 88721, notes = "Upgrade regular-store witness")
    private val temporary = Session(id = "upgrade-v14-temporary-pump", start = 1_600_086_400_000,
        end = 1_600_086_460_000, activeSeconds = 60, volume = 59147, notes = "Upgrade alternate-store witness")
    private val feeding = Feeding(id = "upgrade-v14-feeding", start = 1_600_086_500_000, total = 31021)

    @Test fun exerciseOpenedStore() = runBlocking {
        val registry = InstrumentationRegistry.getInstrumentation()
        val app = registry.targetContext.applicationContext as PumpingApp
        val args = InstrumentationRegistry.getArguments()
        val stage = args.getString("upgradeStage")
        // Upgrade fixture only, run explicitly by stage. It is bound to the .debug identity whenever it runs.
        assumeTrue(stage in listOf("before", "after"))
        check(app.packageName.endsWith(".debug"))
        val witness = java.io.File(app.noBackupFilesDir, "v14-upgrade-witness")
        if (stage == "before") {
            @Suppress("DEPRECATION")
            val installed = app.packageManager.getPackageInfo(app.packageName, 0).versionCode
            assertTrue(installed in 39..40)
            val primary = if (installed == 40) {
                val old = Room.databaseBuilder(app, PumpDatabase::class.java, "pumping.db").build()
                try {
                    val repo = Repository(old)
                    if (repo.dao.session(regular.id) == null) repo.saveSession(regular)
                    requireNotNull(repo.dao.session(regular.id))
                } finally { old.close() }
            } else {
                if (app.repository.dao.session(regular.id) == null) app.repository.saveSession(regular)
                requireNotNull(app.repository.dao.session(regular.id))
            }
            val alternate = if (installed == 40) {
                if (app.repository.dao.session(temporary.id) == null) app.repository.saveSession(temporary)
                requireNotNull(app.repository.dao.session(temporary.id))
            } else primary
            val bag = app.repository.dao.allBags().singleOrNull { it.stored == feeding.start } ?: run {
                app.repository.addBag(Allocation(100004, "Fridge", 4), feeding.start)
                app.repository.dao.allBags().single { it.stored == feeding.start }
            }
            if (app.repository.feeding.feeding(feeding.id) == null) {
                app.repository.saveFeeding(feeding, listOf(FeedingWithdrawalRequest(
                    id = "upgrade-v14-withdrawal", bagId = bag.id, amount = 40103,
                )))
            }
            val savedFeeding = requireNotNull(app.repository.feeding.feeding(feeding.id))
            app.settings.string(if (installed == 40) "stashInputUnit" else "displayUnit", "mL")
            val expectedUnit = if (installed == 40) {
                val storeScope = CoroutineScope(Dispatchers.IO)
                try {
                    val canonical = PreferenceDataStoreFactory.create(scope = storeScope) {
                        app.preferencesDataStoreFile("pumping_settings")
                    }.data.first()
                    canonical[stringPreferencesKey("stashInputUnit")] ?: "mL"
                } finally { storeScope.cancel() }
            } else "mL"
            val movement = app.repository.feeding.allWithdrawals().single { it.id == "upgrade-v14-withdrawal" }.movementId
            witness.writeText(listOf(installed, bag.id, movement, primary.created, primary.updated,
                alternate.created, alternate.updated, savedFeeding.created, savedFeeding.updated, expectedUnit).joinToString("\n"))
        } else {
            val values = witness.readLines()
            val (installed, bagId, movementId) = values
            assertEquals(regular.copy(created = values[3].toLong(), updated = values[4].toLong()),
                app.repository.dao.session(regular.id))
            if (installed == "40") {
                assertEquals(temporary.copy(created = values[5].toLong(), updated = values[6].toLong()),
                    app.repository.dao.session(temporary.id))
                assertNotNull(app.repository.db.syncDao().importEvent(interfaceRecoveryEventId(app.repository)))
            }
            assertEquals(feeding.copy(created = values[7].toLong(), updated = values[8].toLong()),
                app.repository.feeding.feeding(feeding.id))
            val withdrawal = app.repository.feeding.allWithdrawals().single { it.id == "upgrade-v14-withdrawal" }
            assertEquals(feeding.id, withdrawal.feedingId)
            assertEquals(bagId, withdrawal.bagId)
            assertEquals(movementId, withdrawal.movementId)
            assertEquals(59901L, app.repository.dao.remaining(bagId))
            val preferences = app.settings.settings.first()
            assertEquals(values[9], if (installed == "40") preferences.stashInputUnit else preferences.displayUnit)
        }
    }
}
