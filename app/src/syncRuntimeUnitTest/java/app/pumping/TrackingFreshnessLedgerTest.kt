package app.pumping

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.Settings
import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatus
import app.pumping.sync.preview.TrackingFreshnessLedger
import app.pumping.ui.compactSyncLabel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Freshness semantics of the owner brief "GUI-1 Revision and Validation" §2, on the persisted ledger. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class TrackingFreshnessLedgerTest {
    private lateinit var helper: SupportSQLiteOpenHelper
    private lateinit var db: SupportSQLiteDatabase
    private var now = 0L
    private lateinit var ledger: TrackingFreshnessLedger
    private val peer = "peer"
    private val dataset = "dataset"
    /** Local applied frontier, as the set of peer cuts it covers. */
    private val applied = mutableSetOf<String>()

    private fun minutes(value: Int) = value * 60_000L
    private val base = 1_800_000_000_000L

    @Before fun open() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null).callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) = TrackingFreshnessLedger.installTables(db)
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        db = helper.writableDatabase
        now = base
        ledger = TrackingFreshnessLedger({ db }, { now })
    }

    @After fun close() = helper.close()

    private fun state(at: Long, cut: String) = ledger.stage(peer, dataset, at, cut, cut)
    private fun advance() = runBlocking { ledger.advance(peer, dataset) { it in applied } }
    private fun shown(): Long? = ledger.load(peer, dataset).let { (m, c) -> listOfNotNull(m, c).maxOrNull() }

    @Test fun reconciliationWithoutChangedRecordsAdvancesMutualFreshness() {
        ledger.recordMutual(peer, dataset) // 7:30 exchange
        assertEquals(base, shown())
        now += minutes(5)
        ledger.recordMutual(peer, dataset) // 7:35: still equal, nothing transferred
        assertEquals(base + minutes(5), shown())
        val status = TrackingSyncStatus(enabled = true, pairing = SyncPairing.PAIRED, mutualAt = shown())
        assertTrue(compactSyncLabel(status, now + 10_000L, Settings())!!.startsWith("Last synced"))
    }

    @Test fun persistedFreshnessSurvivesRestartWithoutNetwork() {
        ledger.recordMutual(peer, dataset)
        now += minutes(90) // offline, then process restart: a new ledger over the same database
        val reopened = TrackingFreshnessLedger({ db }, { now })
        assertEquals(base to null, reopened.load(peer, dataset))
    }

    @Test fun asynchronousPeerStateShowsItsSnapshotTimeNotDownloadTime() {
        ledger.recordMutual(peer, dataset) // last simultaneous exchange
        now += minutes(8 * 60)
        val created = now - minutes(20) // peer wrote this state 20 minutes ago; downloaded now
        state(created, "A1")
        assertNull(advance()) // its changes are not applied yet
        assertEquals(base, shown())
        applied += "A1"
        assertEquals(created, advance())
        assertEquals(created, shown())
    }

    @Test fun repeatedStateWithUnchangedDataAdvancesCoverage() {
        applied += "A1"
        state(base, "A1"); advance()
        now += minutes(10)
        state(now - minutes(1), "A1") // the peer polled again with the same complete progress
        assertEquals(now - minutes(1), advance())
    }

    @Test fun missingOrUnappliedChangesNeverEstablishCoverage() {
        applied += "A1"
        state(base, "A1"); advance()
        now += minutes(5)
        state(now, "A2") // newer peer state references a change not applied here
        assertEquals(base, advance()) // still the older covered state
        assertEquals(base, shown())
    }

    @Test fun duplicateDelayedAndOutOfOrderStatesNeverRegress() {
        applied += setOf("A1", "A2")
        now += minutes(30)
        state(base + minutes(20), "A2"); advance()
        state(base + minutes(5), "A1"); advance()  // older message arriving later
        state(base + minutes(20), "A2"); advance() // duplicate
        assertEquals(base + minutes(20), shown())
    }

    @Test fun futureAndNonsensicalTimesAreRejected() {
        applied += "A1"
        assertFalse(state(now + minutes(3), "A1")) // peer clock ahead
        assertFalse(state(0, "A1"))
        assertNull(advance())
        assertNull(shown())
    }

    @Test fun localClockMovingBackwardsWithholdsThenRecovers() {
        ledger.recordMutual(peer, dataset)
        now -= minutes(60) // device clock corrected backwards
        assertNull(shown()) // a time in the future is not presented
        ledger.recordMutual(peer, dataset)
        assertEquals(now, shown())
    }

    @Test fun outstandingLocalChangesKeepTimeButNotSynced() {
        ledger.recordMutual(peer, dataset)
        val status = TrackingSyncStatus(enabled = true, pairing = SyncPairing.PAIRED, mutualAt = shown(), pending = 1)
        assertEquals(true, compactSyncLabel(status, now + 5_000L, Settings())!!.startsWith("Last synced"))
    }
}
