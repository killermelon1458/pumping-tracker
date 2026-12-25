package app.pumping

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.PumpDatabase
import app.pumping.data.Repository
import app.pumping.data.Settings
import app.pumping.data.Session
import app.pumping.data.newId
import app.pumping.observability.ObservationEvent
import app.pumping.sync.installSyncTriggers
import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatus
import app.pumping.sync.preview.observeRecordActivity
import app.pumping.sync.preview.syncClock
import app.pumping.ui.compactSyncLabel
import app.pumping.sync.preview.FreshnessCheck
import app.pumping.sync.preview.RelayDisposition
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.preview.TrackingCheckpointTransfer
import app.pumping.sync.preview.TrackingFreshnessLedger
import app.pumping.sync.preview.TrackingMergeReview
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.RouteKind
import java.time.Duration
import java.util.concurrent.Callable
import javax.crypto.KeyGenerator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import us.voidpoint.arqs.e2ee.ApplicationContext
import us.voidpoint.arqs.e2ee.E2ee
import us.voidpoint.arqs.e2ee.JcaAesGcmKeyProtector
import us.voidpoint.arqs.e2ee.RelationshipId
import us.voidpoint.arqs.e2ee.android.SupportSqliteStores
import us.voidpoint.arqs.e2ee.android.TransactionRunner

/**
 * PT-0025: the compact pill's activity indicator follows record movement only. Polls, progress exchanges,
 * receipts and no-change reconciliation leave it idle, while freshness still advances.
 * Two paired synthetic replicas (pinned real E2EE, in-memory Room) exchange through an in-process route.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class SyncActivityIndicatorTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val databases = mutableListOf<PumpDatabase>()
    private lateinit var a: SecurePreview
    private lateinit var b: SecurePreview
    private lateinit var aRepo: Repository
    private lateinit var relationship: RelationshipId
    private var start = 1_000_000L

    private fun replica(lab: Boolean = true): Pair<SecurePreview, Repository> {
        val db = Room.inMemoryDatabaseBuilder(context, PumpDatabase::class.java).allowMainThreadQueries()
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) = installSyncTriggers(db)
            }).build()
        databases += db
        val sql = db.openHelper.writableDatabase
        listOf(
            "CREATE TABLE preview_inbox (peer TEXT NOT NULL, message TEXT NOT NULL, payload BLOB NOT NULL, PRIMARY KEY(peer,message))",
            "CREATE TABLE preview_outbox (peer TEXT NOT NULL, operation TEXT NOT NULL, wire BLOB NOT NULL, PRIMARY KEY(peer,operation))",
            "CREATE TABLE preview_confirmed (peer TEXT NOT NULL, operation TEXT NOT NULL, PRIMARY KEY(peer,operation))",
            "CREATE TABLE preview_submissions (id TEXT PRIMARY KEY NOT NULL, packet TEXT NOT NULL, wire BLOB NOT NULL)",
            "CREATE TABLE preview_relay_custody (id TEXT PRIMARY KEY NOT NULL, queued_at INTEGER NOT NULL)",
            "CREATE TABLE preview_peer_route (peer TEXT PRIMARY KEY NOT NULL, hints TEXT NOT NULL)",
        ).forEach(sql::execSQL)
        if (!lab) {
            TrackingMergeReview.installTables(sql)
            TrackingCheckpointTransfer.installTables(sql)
            TrackingFreshnessLedger.installTables(sql)
            sql.execSQL("CREATE TABLE tracking_device_name (id INTEGER PRIMARY KEY, name TEXT, revision INTEGER)")
            sql.execSQL("CREATE TABLE tracking_peer_name (peer TEXT PRIMARY KEY, name TEXT, revision INTEGER)")
        }
        val store = SupportSqliteStores.create(sql, object : TransactionRunner {
            override fun <T> runInTransaction(body: Callable<T>): T = db.runInTransaction(body)
        })
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val e2ee = E2ee.initialize(store, JcaAesGcmKeyProtector(key), ApplicationContext.of("app.pumping.activity.test"))
        val repo = Repository(db)
        val constructor = SecurePreview::class.java.getDeclaredConstructor(
            PumpDatabase::class.java, E2ee::class.java, Function1::class.java, Repository::class.java, Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val noMetrics: (ObservationEvent) -> Unit = {}
        return constructor.newInstance(db, e2ee, noMetrics, repo, lab) to repo
    }

    @Test fun oneWayIpMergeRecoversWhenFinalApprovalIsInterrupted() = runBlocking {
        val (client, _) = replica(lab = false)
        val (listener, _) = replica(lab = false)
        val response = requireNotNull(listener.approvePhysicallyScanned(listener.inspect(client.invitation())).response)
        val peer = client.approvePhysicallyScanned(client.inspect(response)).relationship
        var failFinalApproval = false
        val direct = object : OpaqueRoute {
            override val kind = RouteKind.IP
            override suspend fun exchange(message: ByteArray): ByteArray {
                if (failFinalApproval && client.isAuthorized(peer) && !listener.isAuthorized(peer)) {
                    failFinalApproval = false
                    throw java.io.IOException("Interrupted before delivering final local approval")
                }
                return listener.receive(message)
            }
        }
        client.reconcileDirect(peer, direct)
        client.approveMerge(peer, requireNotNull(client.mergePreview(peer)).stamp)
        listener.approveMerge(peer, requireNotNull(listener.mergePreview(peer)).stamp)
        failFinalApproval = true
        try {
            client.reconcileDirect(peer, direct)
            error("Expected the final approval exchange to be interrupted")
        } catch (_: java.io.IOException) { }
        assertTrue(client.isAuthorized(peer))
        assertFalse(listener.isAuthorized(peer))
        client.reconcileDirect(peer, direct)
        assertTrue(listener.isAuthorized(peer))
        client.reconcileDirect(peer, direct)
        assertTrue(client.lastReconciliation.value != null && listener.lastReconciliation.value != null)
    }

    @Test fun lateAuthenticatedRelayProgressAdvancesCoverageOnlyAndReplayDoesNotRefreshIt() = runBlocking {
        val (client, _) = replica(lab = false)
        val (listener, _) = replica(lab = false)
        val response = requireNotNull(listener.approvePhysicallyScanned(listener.inspect(client.invitation())).response)
        val peer = client.approvePhysicallyScanned(client.inspect(response)).relationship
        val direct = object : OpaqueRoute {
            override val kind = RouteKind.IP
            override suspend fun exchange(message: ByteArray) = listener.receive(message)
        }
        client.reconcileDirect(peer, direct)
        client.approveMerge(peer, requireNotNull(client.mergePreview(peer)).stamp)
        listener.approveMerge(peer, requireNotNull(listener.mergePreview(peer)).stamp)
        client.reconcileDirect(peer, direct)
        assertTrue(client.isAuthorized(peer) && listener.isAuthorized(peer))
        assertNull(client.lastReconciliation.value)
        assertNull(client.lastPeerCoverage.value)

        val request = requireNotNull(client.relayProgressRequest(peer)).second
        var reply: ByteArray? = null
        assertEquals(RelayDisposition.CONSUMED, listener.relayReceive(peer, request) { reply = it })
        val lastPossibleSnapshot = System.currentTimeMillis()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        assertEquals(RelayDisposition.CONSUMED, client.relayReceive(peer, requireNotNull(reply)) { error("Reply cannot request another reply") })
        val covered = requireNotNull(client.lastPeerCoverage.value)
        assertTrue(covered <= lastPossibleSnapshot)
        assertNull(client.lastReconciliation.value)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        assertEquals(RelayDisposition.CONSUMED, client.relayReceive(peer, requireNotNull(reply)) { error("Replay cannot request a reply") })
        assertEquals(covered, client.lastPeerCoverage.value)
        assertNull(client.lastReconciliation.value)
    }

    @Before fun pair() = runBlocking {
        val (first, firstRepo) = replica()
        val (second, secondRepo) = replica()
        a = first; b = second; aRepo = firstRepo
        firstRepo.sync.adoptDataset(DATASET)
        secondRepo.sync.adoptDataset(DATASET)
        val response = requireNotNull(b.approvePhysicallyScanned(b.inspect(a.invitation())).response)
        relationship = a.approvePhysicallyScanned(a.inspect(response)).relationship
    }

    @After fun close() { databases.forEach { it.close() } }

    private fun later() = ShadowSystemClock.advanceBy(Duration.ofSeconds(5))

    private suspend fun record() {
        start += 3_600_000L
        aRepo.saveSession(Session(newId(), start, start + 1_200_000, 1200, 100_000))
    }

    /** Delivers to [b] in process and remembers the most concurrent activity either replica showed. */
    private inner class Loop : OpaqueRoute {
        var peak = 0
        override val kind = RouteKind.IP
        override suspend fun exchange(message: ByteArray): ByteArray {
            peak = maxOf(peak, a.activeTransfers.value, b.activeTransfers.value)
            return b.receive(message)
        }
    }

    @Test fun deliveringAndApplyingRecordsIsActivity() = runBlocking {
        record()
        val loop = Loop()
        later()
        val (sentBefore, appliedBefore) = a.transferAt.value to b.transferAt.value
        a.send(relationship, a.pending(relationship).single(), loop)
        assertEquals(1, loop.peak)
        assertTrue("sender completed a transfer", a.transferAt.value > sentBefore)
        assertTrue("receiver applied a new record", b.transferAt.value > appliedBefore)
        assertEquals(0, a.activeTransfers.value + b.activeTransfers.value)
    }

    @Test fun duplicateDeliveryAndNoChangeReconciliationAreNotActivity() = runBlocking {
        record()
        val group = a.pending(relationship).single()
        a.send(relationship, group, Loop())
        later()
        val marks = a.transferAt.value to b.transferAt.value

        // A repeated delivery of a record the peer already holds is acknowledged as a duplicate.
        val repeat = Loop()
        a.send(relationship, group, repeat)
        assertEquals(marks, a.transferAt.value to b.transferAt.value)

        // No-change reconciliation advances freshness without any activity.
        val idle = Loop()
        val freshnessBefore = a.lastReconciliation.value
        later()
        assertEquals(FreshnessCheck.VERIFIED, a.reconcileDirect(relationship, idle))
        assertEquals(0, idle.peak)
        assertEquals(marks, a.transferAt.value to b.transferAt.value)
        val freshness = requireNotNull(a.lastReconciliation.value)
        assertTrue("freshness advanced", freshnessBefore == null || freshness > freshnessBefore)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun actualRecordProgressDrivesPillAndIdlePassesCannotExtendIt() = runTest {
        val transitions = mutableListOf<String?>()
        val collector = backgroundScope.launch {
            observeRecordActivity(a.recordActivity, ::syncClock) { active ->
                transitions += compactSyncLabel(
                    TrackingSyncStatus(enabled = true, pairing = SyncPairing.PAIRED, mutualAt = a.lastReconciliation.value, transferring = active),
                    System.currentTimeMillis(), Settings(),
                )
            }
        }
        runCurrent()
        val loop = Loop()
        // Real database and encryption work blocks: while a runTest body is suspended elsewhere, virtual delays run out by themselves.
        fun send() = runBlocking { record(); a.send(relationship, a.pending(relationship).single(), loop) }
        repeat(3) {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
            assertEquals(FreshnessCheck.VERIFIED, runBlocking { a.reconcileDirect(relationship, loop) })
            runCurrent()
        }
        assertFalse(transitions.contains("Syncing"))
        send()
        runCurrent()
        assertEquals("Syncing", transitions.last())

        // Followup 22a: the gap between batches of incomplete work is 45 seconds, counted from the last record that moved.
        advanceTimeBy(30_000)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        send()
        runCurrent()
        advanceTimeBy(44_900)
        assertEquals("Syncing", transitions.last())
        advanceTimeBy(101)
        runCurrent()
        assertFalse(transitions.last() == "Syncing")

        ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
        send()
        runCurrent()
        assertEquals("Syncing", transitions.last())
        collector.cancelAndJoin()
        assertFalse(transitions.last() == "Syncing")
    }

    @Test fun lateRelayReceiptIsNotActivity() = runBlocking {
        record()
        val group = a.pending(relationship).single()
        val receipts = mutableListOf<ByteArray>()
        later()
        val appliedBefore = b.transferAt.value
        // The peer collects the record from its mailbox while this device is away, and queues its receipt.
        assertEquals(RelayDisposition.CONSUMED, b.relayReceive(relationship, a.prepare(relationship, group)) { receipts += it })
        assertTrue(b.transferAt.value > appliedBefore)

        later()
        val sentBefore = a.transferAt.value
        // This device later collects the receipt: peer acceptance, but no record moves here.
        assertEquals(RelayDisposition.CONSUMED, a.relayReceive(relationship, receipts.single()) { error("A receipt must not produce a reply") })
        assertTrue(a.pending(relationship).isEmpty())
        assertEquals(sentBefore, a.transferAt.value)
        assertEquals(0, a.activeTransfers.value)
    }

    private companion object { const val DATASET = "6f1f4b8e-2a8c-4c7e-9a43-0d6f4a1b2c3d" }
}
