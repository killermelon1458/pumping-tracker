package app.pumping

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import app.pumping.observability.ObservationEvent
import app.pumping.sync.*
import app.pumping.sync.preview.*
import app.pumping.sync.transport.*
import app.pumping.ui.compactSyncLabel
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import javax.crypto.KeyGenerator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import us.voidpoint.arqs.AckStatus
import us.voidpoint.arqs.Delivery
import us.voidpoint.arqs.DeliveryPacket
import us.voidpoint.arqs.PacketSendResult
import us.voidpoint.arqs.e2ee.ApplicationContext
import us.voidpoint.arqs.e2ee.E2ee
import us.voidpoint.arqs.e2ee.JcaAesGcmKeyProtector
import us.voidpoint.arqs.e2ee.RelationshipId
import us.voidpoint.arqs.e2ee.android.SupportSqliteStores
import us.voidpoint.arqs.e2ee.android.TransactionRunner

/**
 * The sync badge, as the owner settled it in followup 22a (relay-lifecycle-audit-2026-12-15/followups/22a-sync-badge-behavior.md).
 * Changing an expectation here needs an explicit owner decision (docs/gui/GUI_STANDARD.md, "Sync badge").
 *
 * Two paired devices run the app's own coordinator, relay cycle, encryption, journal and pass timing on a virtual clock. The
 * local network is an in-process call and the relay an in-memory mailbox that hands out two deliveries for each poll.
 */
abstract class SyncBadgeBehavior {
    internal val databases = mutableListOf<PumpDatabase>()
    /** Robolectric moves only the elapsed clock. Without this no confirmation would ever age and these tests would prove nothing. */
    @Before fun clocks() {
        // Always from eight in the morning: a run near midnight would turn the time in "Last synced" into "yesterday".
        val base = java.time.LocalDate.now().atTime(8, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() - syncClock()
        wallClockSource = { base + syncClock() }
    }
    @After fun close() { wallClockSource = System::currentTimeMillis; databases.forEach { it.close() } }
    internal lateinit var peer: RelationshipId
    internal lateinit var a: Device
    internal lateinit var b: Device

    internal inner class Device(val name: String, val preview: SecurePreview, val repo: Repository) {
        val coordinator = PreviewCoordinator {}
        val cadence = PassCadence()
        var due = 0L
        var open = true
        var direct: OpaqueRoute? = null
        var relay: PreviewRelayPort? = null
        var outcome: PreviewCoordinator.Outcome? = null
        val labels = mutableListOf<String>()
        fun status() = TrackingSyncStatus(enabled = true, pairing = SyncPairing.PAIRED,
            transferring = (preview.recordActivity.value?.remaining(syncClock()) ?: 0L) > 0,
            pending = outcome?.pending ?: 0, custody = outcome?.custody ?: 0,
            mutualAt = preview.lastReconciliation.value, peerCoverageAt = preview.lastPeerCoverage.value)
        fun label() = compactSyncLabel(status(), wallClock(), Settings(clock24 = true))!!
        /** One pass of the foreground loop in TrackingSyncRuntime. */
        suspend fun pass() {
            preview.recoverInbox()
            val custody = outcome?.custody ?: 0
            val o = coordinator.advance(preview, direct?.let { r -> { _ -> r } }, relay, pollDue = true, checkDirect = true)
            outcome = o
            due = syncClock() + cadence.next(o.directProgress || o.receivedViaRelay > 0 || o.relayReceipts > 0 ||
                o.custody > custody && o.pending > o.custody)
        }
        /** A saved record asks for a pass at once. */
        suspend fun save(session: Session) { repo.saveSession(session); cadence.woken(); due = 0 }
    }

    internal fun device(name: String): Device {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), PumpDatabase::class.java)
            .allowMainThreadQueries().addCallback(object : RoomDatabase.Callback() {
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
            "CREATE TABLE tracking_device_name (id INTEGER PRIMARY KEY, name TEXT, revision INTEGER)",
            "CREATE TABLE tracking_peer_name (peer TEXT PRIMARY KEY, name TEXT, revision INTEGER)",
        ).forEach(sql::execSQL)
        TrackingMergeReview.installTables(sql); TrackingCheckpointTransfer.installTables(sql); TrackingFreshnessLedger.installTables(sql)
        val store = SupportSqliteStores.create(sql, object : TransactionRunner {
            override fun <T> runInTransaction(body: Callable<T>): T = db.runInTransaction(body)
        })
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val repo = Repository(db)
        val none: (ObservationEvent) -> Unit = {}
        val preview = SecurePreview::class.java.getDeclaredConstructor(
            PumpDatabase::class.java, E2ee::class.java, Function1::class.java, Repository::class.java, Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }.newInstance(db, E2ee.initialize(store, JcaAesGcmKeyProtector(key), ApplicationContext.of("app.pumping.badge.test")), none, repo, false)
        return Device(name, preview, repo)
    }

    internal fun lan(to: Device) = object : OpaqueRoute {
        override val kind = RouteKind.IP
        override suspend fun exchange(message: ByteArray): ByteArray {
            if (!to.open) throw java.io.IOException("closed")
            return to.preview.receive(message).also { to.wake() }
        }
    }
    /** TrackingSyncRuntime asks for a pass when a direct message moved something. */
    internal fun Device.wake() { if ((preview.recordActivity.value?.last ?: -1) == syncClock()) { cadence.woken(); due = 0 } }

    internal inner class Mailbox { val queue = mutableListOf<Pair<Delivery, ByteArray>>(); var accepts = true }
    internal inner class Relay(val from: UUID, val to: UUID, val inbox: Mailbox, val outbox: Mailbox, val device: Device) : PreviewRelayPort {
        var uploads = 0
        val session = SecureRelay(device.preview, object : RelayMailbox {
            override suspend fun poll() = inbox.queue.take(2).map { it.first }
            override suspend fun envelopeFromPinnedPeer(delivery: Delivery, local: UUID, remote: UUID) = inbox.queue.first { it.first == delivery }.second
            override suspend fun acknowledge(deliveryId: UUID, disposition: AckStatus) { inbox.queue.removeAll { it.first.deliveryId == deliveryId } }
            override suspend fun send(from: UUID, to: UUID, attemptId: UUID, wireBytes: ByteArray): PacketSendResult {
                val now = Instant.now(); val empty = JsonObject(emptyMap())
                if (outbox.accepts) outbox.queue += Delivery(UUID.randomUUID(), to, now, "queued",
                    packet = DeliveryPacket(attemptId, 1, from, to, empty, null, empty, empty, now)) to wireBytes
                uploads++
                return PacketSendResult("accepted", attemptId)
            }
        }, from, to, peer)
        override val routeChanges: Flow<Unit> = emptyFlow()
        override suspend fun enable(server: String, retryUnconfirmed: Boolean) = Unit
        override suspend fun configuredOrigin(): String? = null
        override suspend fun disable() = Unit
        override fun enabled() = true
        override fun hasRoute(peer: RelationshipId) = true
        override suspend fun invite(): RelayHint? = null
        override suspend fun approve(peer: RelationshipId, hint: RelayHint?, responding: Boolean): RelayHint? = null
        override suspend fun custodyCount(replica: SecurePreview, peer: RelationshipId) = replica.relayCustodyCount(peer)
        override suspend fun cycle(replica: SecurePreview, submitPending: Boolean, pollInbox: Boolean, checkProgress: Boolean): Boolean {
            session.cycle(submitPending, pollInbox, checkProgress); return true
        }
    }
    internal val toA = Mailbox(); internal val toB = Mailbox()

    internal fun pump(id: String, day: Int, notes: String = "") = Session(id, day * 86_400_000L, day * 86_400_000L + 1_200_000, 1200, 100_000, notes = notes, created = 1, updated = 1)

    internal suspend fun pair(relay: Boolean, phase: Long = 7_000, before: suspend () -> Unit = {}) {
        val wall = wallClock(); val up = syncClock()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        assertTrue("both clocks are virtual", wallClock() - wall >= 600_000 && syncClock() - up >= 600_000)
        a = device("A"); b = device("B")
        a.repo.saveSession(pump("shared", 1)); before()
        val response = requireNotNull(b.preview.approvePhysicallyScanned(b.preview.inspect(a.preview.invitation())).response)
        peer = a.preview.approvePhysicallyScanned(a.preview.inspect(response)).relationship
        val direct = lan(b)
        a.preview.reconcileDirect(peer, direct)
        a.preview.approveMerge(peer, requireNotNull(a.preview.mergePreview(peer)).stamp)
        b.preview.approveMerge(peer, requireNotNull(b.preview.mergePreview(peer)).stamp)
        repeat(6) { a.preview.reconcileDirect(peer, direct); b.preview.reconcileDirect(peer, lan(a)) }
        assertTrue(a.preview.isAuthorized(peer) && b.preview.isAuthorized(peer))
        if (relay) {
            val one = UUID.randomUUID(); val two = UUID.randomUUID()
            a.relay = Relay(one, two, toA, toB, a); b.relay = Relay(two, one, toB, toA, b)
        } else { a.direct = lan(b); b.direct = lan(a) }
        a.due = syncClock(); b.due = syncClock() + phase
        run(90); a.labels.clear(); b.labels.clear()
    }

    /** Runs both open apps for [seconds] and reads each badge once a second, or [each] milliseconds. */
    internal suspend fun run(seconds: Int, each: Long = 1_000, every: suspend (Int) -> Unit = {}) {
        repeat((seconds * 1_000 / each).toInt()) { i ->
            ShadowSystemClock.advanceBy(Duration.ofMillis(each))
            if (i % (1_000 / each).toInt() == 0) every((i * each / 1_000).toInt())
            for (d in listOf(a, b)) if (d.open && syncClock() >= d.due) d.pass()
            for (d in listOf(a, b)) d.labels += d.label()
        }
    }
    internal fun Device.sequence() = labels.fold(mutableListOf<String>()) { l, x -> if (l.lastOrNull() != x) l += x; l }
    internal fun Device.counts() = labels.groupingBy { it.substringBefore(" 0").substringBefore(" 1").substringBefore(" 2") }.eachCount()
    internal fun report(what: String) = println("BADGE $what A=${a.counts()} B=${b.counts()}")

    internal fun idle(relay: Boolean, phase: Long) = runBlocking {
        pair(relay, phase)
        run(600)
        report("idle ${if (relay) "relay" else "lan"} phase=${phase / 1000}s")
        for (d in listOf(a, b)) assertEquals(d.name, mapOf("Synced" to 600), d.counts())
    }
}

// Several classes, so that they run beside each other.

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class SyncBadgeIdleTest : SyncBadgeBehavior() {
    // Acceptance 1, rules 1 and 2: ten minutes with nothing changing.

    @Test fun rule2_tenIdleMinutesOverTheLocalNetworkAreAlwaysSynced() = listOf(0L, 7_000L, 19_000L).forEach { idle(false, it) }
    @Test fun rule2_tenIdleMinutesOverTheRelayAreAlwaysSynced() = listOf(0L, 1_000L, 7_000L).forEach { idle(true, it) }

    /** The relay's questions stay inside the existing polls: at most one question and one answer for each. */
    @Test fun rule2_theRelayCadenceStaysWithinTheExistingPolls() = runBlocking {
        pair(true); val before = (a.relay as Relay).uploads
        run(600)
        val sent = (a.relay as Relay).uploads - before
        println("BADGE relay packets in 10 minutes: $sent")
        assertTrue("$sent", sent in 20..62)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class SyncBadgeIdlePhasesTest : SyncBadgeBehavior() {
    @Test fun rule2_tenIdleMinutesOverTheRelayAreAlwaysSyncedInOtherPhases() = listOf(10_000L, 13_000L, 19_000L).forEach { idle(true, it) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class SyncBadgeWaitingTest : SyncBadgeBehavior() {
    private fun withOpenReview(relay: Boolean) = runBlocking {
        pair(relay)
        a.repo.saveSession(pump("shared", 1, "on A")); b.repo.saveSession(pump("shared", 1, "on B")); a.due = 0; b.due = 0
        run(120); a.labels.clear(); b.labels.clear()
        for (d in listOf(a, b)) assertEquals(1, d.repo.db.syncDao().allConflicts().size)
        run(600)
        report("open review ${if (relay) "relay" else "lan"}")
        for (d in listOf(a, b)) assertEquals(d.name, mapOf("Synced" to 600), d.counts())
    }
    @Test fun rule2_anOpenReviewDoesNotRemoveSyncedOverTheLocalNetwork() = withOpenReview(false)
    @Test fun rule2_anOpenReviewDoesNotRemoveSyncedOverTheRelay() = withOpenReview(true)

    /** Followup 24: a saved pump that differs is shown on both devices while undecided, and the decision travels. */
    private fun undecidedSavedPump(relay: Boolean) = runBlocking {
        pair(relay) { for (d in listOf(a, b)) { d.repo.savePumpProfile(PumpProfile("p", nickname = "Hand", notes = d.name)); d.repo.saveSession(pump("own${d.name}", if (d === a) 3 else 4).copy(pumpProfileId = "p")) } }
        a.save(pump("later", 5).copy(pumpProfileId = "p")); run(120); a.labels.clear(); b.labels.clear()
        for (d in listOf(a, b)) { assertEquals(4, d.repo.dao.allSessions().size); assertEquals(1, d.repo.db.syncDao().allConflicts().size) }
        assertEquals(a.repo.dao.allPumpProfiles(), b.repo.dao.allPumpProfiles())
        run(600); report("undecided saved pump ${if (relay) "relay" else "lan"}")
        for (d in listOf(a, b)) assertEquals(d.name, mapOf("Synced" to 600), d.counts())
        val c = b.repo.db.syncDao().allConflicts().single()
        b.repo.sync.selectVersion(c.id, org.json.JSONObject(c.data).getJSONArray("groups").getString(0)); b.cadence.woken(); b.due = 0; run(120)
        for (d in listOf(a, b)) { assertEquals(4, d.repo.dao.allSessions().size); assertEquals(0, d.repo.db.syncDao().allConflicts().size) }
        assertEquals(a.repo.dao.allPumpProfiles(), b.repo.dao.allPumpProfiles())
    }
    @Test fun anUndecidedSavedPumpHidesNothingOverTheLocalNetwork() = undecidedSavedPump(false)
    @Test fun anUndecidedSavedPumpHidesNothingOverTheRelay() = undecidedSavedPump(true)

    /** The relay holds a change of A that never reaches B. A still has everything B has, and each check confirms it. */
    @Test fun rule2_pendingChangesAndCustodyDoNotRemoveSynced() = runBlocking {
        pair(true)
        toB.accepts = false; a.save(pump("stuck", 2)); a.pass(); toB.accepts = true
        assertEquals(1, a.outcome!!.pending); assertEquals(1, a.outcome!!.custody)
        run(60); a.labels.clear(); b.labels.clear()
        run(600) { assertTrue(a.outcome!!.pending == 1 && a.outcome!!.custody == 1) }
        report("stuck custody relay")
        assertEquals(mapOf("Synced" to 600), a.counts())
        // B knows of a change it does not have, so it is honestly not confirmed.
        assertEquals(listOf("Last synced"), b.sequence().map { it.substringBefore(" 0").substringBefore(" 1").substringBefore(" 2") }.distinct())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class SyncBadgeBusyTest : SyncBadgeBehavior() {
    /** Ordinary use for ten minutes: records keep coming, so changes and custody are often waiting. */
    private fun busy(relay: Boolean) = runBlocking {
        pair(relay)
        var waiting = 0
        run(600) { s -> if (s % 50 == 5) (if (s % 100 == 5) a else b).save(pump("r$s", 3 + s)); if (a.outcome!!.pending + b.outcome!!.pending > 0) waiting++ }
        report("busy ${if (relay) "relay" else "lan"} pending in $waiting s")
        for (d in listOf(a, b)) { assertEquals(d.name, setOf("Synced", "Syncing"), d.counts().keys); assertEquals(600, d.labels.size) }
        if (relay) assertTrue(waiting > 60)
    }
    @Test fun rule2_recordsThatKeepComingShowOnlySyncingAndSyncedOverTheLocalNetwork() = busy(false)
    @Test fun rule2_recordsThatKeepComingShowOnlySyncingAndSyncedOverTheRelay() = busy(true)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class SyncBadgeActivityTest : SyncBadgeBehavior() {
    // Rule 1.

    private fun oneRecord(relay: Boolean) = runBlocking {
        pair(relay)
        run(5, 250); a.save(pump("one", 2)); run(70, 250)
        report("one record ${if (relay) "relay" else "lan"} (4 samples a second)")
        for (d in listOf(a, b)) assertEquals(d.name, listOf("Synced", "Syncing", "Synced"), d.sequence())
        assertNotNull(b.repo.dao.session("one"))
    }
    @Test fun rule1_oneRecordShowsSyncingThenSyncedOverTheLocalNetwork() = oneRecord(false)
    @Test fun rule1_oneRecordShowsSyncingThenSyncedOverTheRelay() = oneRecord(true)

    @Test fun rule1_aSlowTransferHoldsSyncingAndAStallEndsAfter45Seconds() = runBlocking {
        pair(true)
        repeat(24) { a.repo.saveSession(pump("m$it", 10 + it)) }; a.due = 0
        run(240, 500)
        report("24 records in slices, relay (2 samples a second)")
        // A uploads in the first sampled second; B starts when it collects the first records.
        assertEquals(listOf("Syncing", "Synced"), a.sequence())
        assertEquals(listOf("Synced", "Syncing", "Synced"), b.sequence())
        assertEquals(25, b.repo.dao.allSessions().size)

        // The relay stops delivering in the middle.
        repeat(40) { a.repo.saveSession(pump("n$it", 50 + it)) }; a.due = 0
        while (b.repo.dao.allSessions().size < 27) run(1)
        toB.accepts = false; toA.accepts = false; toA.queue.clear(); toB.queue.clear()
        assertTrue(b.repo.dao.allSessions().size < 65)
        run(30); val last = b.preview.recordActivity.value!!.last
        while (b.label() == "Syncing") run(1)
        val gap = syncClock() - last
        assertTrue("stall ended after $gap ms", gap in 45_000..46_000)
    }

    /** Checks, empty polls, control messages, receipts, duplicates, custody and pending counts are not records moving. */
    @Test fun rule1_checksNeverStartOrExtendSyncing() = runBlocking {
        for (relay in listOf(false, true)) {
            pair(relay); val moved = a.preview.recordActivity.value to b.preview.recordActivity.value
            run(120)
            assertEquals(moved, a.preview.recordActivity.value to b.preview.recordActivity.value)
        }
        // A custody that waits, with its peer away, does not extend the upload that started it.
        b.open = false; a.save(pump("late", 2)); a.pass()
        assertEquals("Syncing", a.label())
        a.labels.clear(); run(120)
        assertTrue(a.labels.take(44).all { it == "Syncing" }); assertTrue(a.labels.drop(45).none { it == "Syncing" })
        // Its receipt arrives much later: an acknowledgment, no record moves here.
        b.open = true; b.due = 0; a.labels.clear(); run(60)
        assertEquals(0, a.outcome!!.pending); assertTrue("Syncing" !in a.labels)
        assertEquals("Synced", a.labels.last())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class SyncBadgeLabelTest : SyncBadgeBehavior() {
    // Rule 3.

    @Test fun rule3_closingThePeerShowsLastSyncedOnceAt60Seconds() = runBlocking {
        for (relay in listOf(false, true)) {
            pair(relay); b.open = false; a.labels.clear()
            run(300)
            val seq = a.sequence()
            assertEquals(2, seq.size); assertEquals("Synced", seq[0]); assertTrue(seq[1].startsWith("Last synced "))
            val at = a.status().lastSynced!!
            val since = syncClock() // the change came in the second in which the confirmation became 60 seconds old
            val changed = a.labels.indexOfFirst { it != "Synced" }
            val age = wallClock() - at - (300 - 1 - changed) * 1_000L
            assertTrue("relay=$relay changed at age $age", since > 0 && age in 60_000..60_999)
        }
    }

    // Rules 2 to 4 and the labels that stay: the label alone.

    private val now = 1_800_000_000_000L
    private fun label(clock: Long = now, change: (TrackingSyncStatus) -> TrackingSyncStatus) =
        compactSyncLabel(change(TrackingSyncStatus(enabled = true, pairing = SyncPairing.PAIRED)), clock, Settings())!!

    @Test fun rule2_elapsedTimeIsTheOnlyCondition() {
        for (age in listOf(0L, 1L, 30_000L, 59_999L)) for (s in listOf<(TrackingSyncStatus) -> TrackingSyncStatus>(
            { it }, { it.copy(pending = 3) }, { it.copy(custody = 2) }, { it.copy(actionable = "Relay unavailable") }, { it.copy(offline = true) },
        )) {
            assertEquals("Synced", label { s(it.copy(mutualAt = now - age)) })
            assertEquals("Synced", label { s(it.copy(peerCoverageAt = now - age)) })
        }
        assertTrue(label { it.copy(mutualAt = now - 60_000) }.startsWith("Last synced "))
    }
    @Test fun rule2_aConfirmationJustAheadOfTheDisplayTickIsNewAndAClockSetBackIsNot() {
        for (ahead in listOf(1L, 700L, 1_500L)) assertEquals("Synced", label { it.copy(mutualAt = now + ahead) })
        assertTrue(label { it.copy(mutualAt = now + 3_600_000) }.startsWith("Last synced "))
    }
    @Test fun rule4_withoutAnyConfirmationItSaysNotYetSynced() {
        assertEquals("Not yet synced", label { it })
        assertEquals("Not yet synced", label { it.copy(pending = 2, custody = 2) })
    }
    @Test fun otherLabelsStay() {
        val fresh = { it: TrackingSyncStatus -> it.copy(mutualAt = now, transferring = true) }
        assertEquals("Sync off", label { fresh(it).copy(enabled = false) })
        assertEquals("Sync paused", label { fresh(it).copy(paused = true) })
        assertEquals("Pair device", label { fresh(it).copy(pairing = SyncPairing.ABSENT) })
        assertEquals("Sync unavailable", label { fresh(it).copy(pairing = SyncPairing.UNAVAILABLE) })
        assertEquals("Sync needs reset", label { fresh(it).copy(pairing = SyncPairing.RESET_REQUIRED) })
        assertEquals("Review history", label { it.copy(pairing = SyncPairing.LINKING, mutualAt = now) })
    }

    @Test fun aRestartKeepsTheConfirmationAndPauseEndsSyncing() = runBlocking {
        pair(false)
        a.preview.loadTrackingStatus(peer) // what a new process reads before any network work
        assertEquals("Synced", a.label())
        a.direct = null; a.save(pump("one", 2)); a.preview.recordsMoved()
        assertEquals("Syncing", a.label())
        a.preview.clearRecordActivity() // pause, off
        assertEquals("Synced", a.label())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(90)); a.preview.loadTrackingStatus(peer)
        assertTrue(a.label().startsWith("Last synced "))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class SyncBadgeLargeImportTest : SyncBadgeBehavior() {
    /** A backup of six weeks, imported by Merge while paired: one unbroken "Syncing" on both devices, then "Synced". */
    private fun sixWeeks(relay: Boolean) = runBlocking {
        val other = device("C"); repeat(270) { other.repo.saveSession(pump("w$it", 100 + it, "imported")) }
        pair(relay)
        val settings = PairedStores().settings(a.repo)
        val text = app.pumping.data.Backup(other.repo, PairedStores().settings(other.repo)).export()
        app.pumping.data.Backup(a.repo, settings).import(text, sharedConfirmed = true); a.due = 0
        var received = 0
        run(if (relay) 330 else 180) { s -> if (received == 0 && b.repo.dao.allSessions().size == 271) received = s }
        report("270 imported records ${if (relay) "relay" else "lan"}, all received after $received s")
        for (d in listOf(a, b)) assertEquals(d.name, listOf("Syncing", "Synced"), d.sequence().dropWhile { it == "Synced" })
        assertTrue("$received", received in 1..400)
    }
    /** PT-0052: from the first import on, an earlier version's journal stopped every confirmation. Both devices updated: it works again. */
    @Test fun rule2_aStoreWithAnImportFromAnEarlierVersionIsConfirmedAgain() = runBlocking {
        val stores = PairedStores(); val other = device("C"); other.repo.saveSession(pump("old", 100))
        val text = stores.backup(other.repo).export()
        for (relay in listOf(false, true)) {
            pair(relay)
            repeat(3) { stores.earlierImport(a.repo, text) }
            assertTrue(a.repo.sync.progress().through.keys.any { it.length > 96 })
            a.due = 0; run(120); a.labels.clear(); b.labels.clear(); run(120)
            for (d in listOf(a, b)) assertEquals("${d.name} relay=$relay", mapOf("Synced" to 120), d.counts())
            assertNotNull(b.repo.dao.session("old"))
        }
    }
    /** What an older app accepts: a name of at most 96 characters, and `replica/epoch`. */
    @Test fun anImportKeepsOriginNamesThatEveryVersionAccepts() = runBlocking {
        val stores = PairedStores(); val other = device("C"); other.repo.saveSession(pump("one", 100))
        pair(false)
        repeat(40) { stores.backup(a.repo).import(stores.backup(other.repo).export(), sharedConfirmed = true) }
        val origins = a.repo.sync.progress().through.keys
        assertTrue(origins.all { it.matches(Regex("[^/]{1,59}/[a-f0-9-]{36}")) }); assertTrue(origins.size <= 3)
    }
    @Test fun rule1_aSixWeekImportOverTheLocalNetwork() = sixWeeks(false)
    @Test fun rule1_aSixWeekImportOverTheRelay() = sixWeeks(true)
}
