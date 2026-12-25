package app.pumping

import androidx.datastore.preferences.core.*
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import app.pumping.sync.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class TrackingStoreUpgradeTest {
    @Test fun normalStoreReappearsAndOneTimeRecoveryKeepsRelationshipsAndBalances() = runBlocking {
        val app: PumpingApp = ApplicationProvider.getApplicationContext()
        val old = Room.databaseBuilder(app, PumpDatabase::class.java, "pumping.db").build()
        val source = File(app.noBackupFilesDir, "sync-interface/tracking.db")
        source.parentFile!!.mkdirs()
        val shadow = Room.databaseBuilder(app, PumpDatabase::class.java, source.absolutePath).build()
        val original = Session(start = 1000, end = 61000, activeSeconds = 60, volume = 88721, notes = "primary fixture")
        val addition = Session(start = 200000, end = 260000, activeSeconds = 60, volume = 61000, notes = "alternate fixture")
        val target = Repository(old)
        val former = Repository(shadow)
        target.saveSession(original)
        former.saveSession(original.copy(notes = "competing fixture"))
        former.saveSession(addition)
        former.addBag(Allocation(100000, "Fridge", 4), 210000)
        val bag = former.dao.allBags().single()
        val feeding = Feeding(start = 250000, total = 30000)
        former.saveFeeding(feeding, listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 40000)))
        val reference = former.feeding.allWithdrawals().single()
        old.close()
        shadow.close()

        val recovered = app.repository
        assertEquals(original, recovered.dao.session(original.id))
        assertEquals(addition, recovered.dao.session(addition.id))
        assertEquals(feeding, recovered.feeding.feeding(feeding.id))
        assertEquals(reference, recovered.feeding.allWithdrawals().single())
        assertEquals(60000L, recovered.dao.remaining(bag.id))
        assertTrue(recovered.db.syncDao().allConflicts().any { it.kind == "STRUCTURAL" })
        assertNotNull(recovered.db.syncDao().importEvent(interfaceRecoveryEventId(recovered)))
        assertTrue(source.exists())
        val previous = Room.databaseBuilder(app, PumpDatabase::class.java, source.absolutePath).build()
        try { recoverTrackingStore(recovered, Repository(previous)) } finally { previous.close() }
        assertEquals(2, recovered.dao.allSessions().size)
        assertEquals(reference, recovered.feeding.allWithdrawals().single())
        recovered.db.close()
    }

    @Test fun independentDevicesRecoverWithDifferentDurableImportIdentities() = runBlocking {
        val app: PumpingApp = ApplicationProvider.getApplicationContext()
        val stores = List(4) { Room.inMemoryDatabaseBuilder(app, PumpDatabase::class.java).build() }
        try {
            val (left, right, leftFormer, rightFormer) = stores.map { Repository(it) }
            val first = Session(start = 1000, end = 61000, activeSeconds = 60, volume = 88721)
            val second = Session(start = 200000, end = 260000, activeSeconds = 60, volume = 38721)
            leftFormer.saveSession(first)
            rightFormer.saveSession(second)
            recoverTrackingStore(left, leftFormer)
            recoverTrackingStore(right, rightFormer)
            val leftId = interfaceRecoveryEventId(left)
            val rightId = interfaceRecoveryEventId(right)
            assertNotEquals(leftId, rightId)
            assertEquals(leftId, left.sync.groups().first().id)
            val recovered = left.sync.groups().map { it.id }
            assertTrue(left.sync.groups().all { it.importEvent == leftId })
            assertEquals(rightId, right.sync.groups().first().id)
            val rightRecovered = right.sync.groups().map { it.id }
            recoverTrackingStore(left, leftFormer)
            recoverTrackingStore(right, rightFormer)
            assertEquals(recovered, left.sync.groups().map { it.id })
            assertEquals(rightRecovered, right.sync.groups().map { it.id })
            left.sync.adoptReviewedMerge("upgrade-test-dataset", left.sync.joinManifest().stamp)
            right.sync.adoptReviewedMerge("upgrade-test-dataset", right.sync.joinManifest().stamp)
            val leftGroups = left.sync.groups()
            val rightGroups = right.sync.groups()
            rightGroups.forEach { left.sync.receive(it) }
            leftGroups.forEach { right.sync.receive(it) }
            assertEquals(setOf(first, second), left.dao.allSessions().toSet())
            assertEquals(setOf(first, second), right.dao.allSessions().toSet())
            assertEquals(left.sync.progress(), right.sync.progress())
        } finally {
            stores.forEach { it.close() }
        }
    }

    @Test fun replacingActiveHistoryDoesNotReimportRetiredTrackingStore() = runBlocking {
        val app: PumpingApp = ApplicationProvider.getApplicationContext()
        val stores = List(3) { Room.inMemoryDatabaseBuilder(app, PumpDatabase::class.java).build() }
        try {
            val (recipient, source, retired) = stores.map { Repository(it) }
            val discarded = Session(start = 1000, end = 61000, activeSeconds = 60, volume = 88721)
            val retained = Session(start = 200000, end = 260000, activeSeconds = 60, volume = 38721)
            retired.saveSession(discarded)
            source.saveSession(retained)
            recoverTrackingStore(recipient, retired)
            val reviewedSource = source.sync.joinManifest()
            val reviewedRecipient = recipient.sync.joinManifest()
            val checkpoint = source.sync.startReviewedReplacement("replacement", reviewedSource)
            recipient.sync.installReviewedReplacement(checkpoint, "replacement", reviewedRecipient, reviewedSource)
            assertNull(recipient.db.syncDao().importEvent(interfaceRecoveryEventId(recipient)))
            assertTrue(trackingStoreRecoveryComplete(recipient))
            recoverTrackingStore(recipient, retired)
            assertEquals(listOf(retained), recipient.dao.allSessions())
        } finally {
            stores.forEach { it.close() }
        }
    }

    @Test fun existingPreferencesWinAndExecutionStateDoesNotMigrate() {
        val display = stringPreferencesKey("displayUnit")
        val feeding = stringPreferencesKey("feedingInputUnit")
        val timer = stringPreferencesKey("timerId")
        val current = preferencesOf(display to "mL")
        val old = preferencesOf(display to "oz", feeding to "oz", timer to "stale-timer")
        val recovered = mergeTrackingPreferences(current, old)
        assertEquals("mL", recovered[display])
        assertEquals("oz", recovered[feeding])
        assertNull(recovered[timer])
    }
}
