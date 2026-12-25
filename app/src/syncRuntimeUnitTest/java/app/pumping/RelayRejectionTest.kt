package app.pumping

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.PumpDatabase
import app.pumping.data.Repository
import app.pumping.data.Session
import app.pumping.data.newId
import app.pumping.observability.ObservationEvent
import app.pumping.sync.installSyncTriggers
import app.pumping.sync.preview.CheckpointRequest
import app.pumping.sync.preview.OperationalPreviewRelay
import app.pumping.sync.preview.RelayDeletion
import app.pumping.sync.preview.RelayDisposition
import app.pumping.sync.preview.RelayRepairCode
import app.pumping.sync.preview.RelayRepairStatus
import app.pumping.sync.preview.relayOrigin
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.preview.SecureRelay
import app.pumping.sync.preview.TrackingCheckpointTransfer
import app.pumping.sync.preview.TrackingFreshnessLedger
import app.pumping.sync.preview.TrackingMergeReview
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.RelayMailbox
import app.pumping.sync.transport.RouteKind
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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
 * GIR-01: a relay delivery the E2EE layer permanently refuses is removed from the bounded relay inbox, for every
 * relay message type, without applying records, sending an application receipt or advancing freshness.
 * Recoverable acceptance failures keep custody and succeed on a later poll.
 *
 * A permanent refusal is produced exactly as the engine classifies a reused message ID with different content:
 * the receiver's replay record for the envelope's message ID carries another digest (MESSAGE_ID_CONFLICT).
 * Two paired synthetic replicas use pinned real E2EE and in-memory Room.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class RelayRejectionTest {
    private class Replica(val preview: SecurePreview, val repo: Repository, val e2ee: E2ee, val sql: SupportSQLiteDatabase)

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val databases = mutableListOf<PumpDatabase>()
    private lateinit var a: Replica
    private lateinit var b: Replica
    private lateinit var peer: RelationshipId
    private var start = 1_000_000L

    private fun replica(): Replica {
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
            "CREATE TABLE tracking_device_name (id INTEGER PRIMARY KEY, name TEXT, revision INTEGER)",
            "CREATE TABLE tracking_peer_name (peer TEXT PRIMARY KEY, name TEXT, revision INTEGER)",
        ).forEach(sql::execSQL)
        TrackingMergeReview.installTables(sql)
        TrackingCheckpointTransfer.installTables(sql)
        TrackingFreshnessLedger.installTables(sql)
        val store = SupportSqliteStores.create(sql, object : TransactionRunner {
            override fun <T> runInTransaction(body: Callable<T>): T = db.runInTransaction(body)
        })
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val e2ee = E2ee.initialize(store, JcaAesGcmKeyProtector(key), ApplicationContext.of("app.pumping.rejection.test"))
        val repo = Repository(db)
        val constructor = SecurePreview::class.java.getDeclaredConstructor(
            PumpDatabase::class.java, E2ee::class.java, Function1::class.java, Repository::class.java, Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val noMetrics: (ObservationEvent) -> Unit = {}
        return Replica(constructor.newInstance(db, e2ee, noMetrics, repo, false), repo, e2ee, sql)
    }

    /** Pair and approve Merge on both replicas so records and progress are authorized in both directions. */
    @Before fun pair() = runBlocking {
        a = replica(); b = replica()
        peer = trust(a, b)
    }

    private suspend fun trust(first: Replica, second: Replica): RelationshipId {
        val response = requireNotNull(second.preview.approvePhysicallyScanned(
            second.preview.inspect(first.preview.invitation())).response)
        val relationship = first.preview.approvePhysicallyScanned(first.preview.inspect(response)).relationship
        val direct = object : OpaqueRoute {
            override val kind = RouteKind.IP
            override suspend fun exchange(message: ByteArray) = second.preview.receive(message)
        }
        first.preview.reconcileDirect(relationship, direct)
        first.preview.approveMerge(relationship, requireNotNull(first.preview.mergePreview(relationship)).stamp)
        second.preview.approveMerge(relationship, requireNotNull(second.preview.mergePreview(relationship)).stamp)
        first.preview.reconcileDirect(relationship, direct)
        assertTrue(first.preview.isAuthorized(relationship) && second.preview.isAuthorized(relationship))
        return relationship
    }

    @After fun close() { databases.forEach { it.close() } }

    private suspend fun record() {
        start += 3_600_000L
        a.repo.saveSession(Session(newId(), start, start + 1_200_000, 1200, 100_000))
    }

    /** The authenticated sender reused this envelope's message ID for different content, as far as [to] knows. */
    private fun conflict(to: Replica, wire: ByteArray) {
        val verified = requireNotNull(to.e2ee.open(wire).verifiedMessage)
        val otherDigest = ByteArray(32).also(SecureRandom()::nextBytes)
        to.sql.execSQL(
            "INSERT INTO arqs_e2ee_replay (relationship_id, sender_identity_id, message_id, content_digest) VALUES (?, ?, ?, ?)",
            arrayOf(verified.relationshipId.toByteArray(), verified.senderIdentityId.toByteArray(),
                verified.messageId.toByteArray(), otherDigest),
        )
    }

    private fun sealed(from: Replica, body: JSONObject) =
        from.e2ee.seal(peer, body.toString().encodeToByteArray()).envelopeBytes()

    private fun control(type: String, challenge: UUID = UUID.randomUUID()) =
        JSONObject().put("type", type).put("challenge", challenge.toString())

    private data class Observed(val sessions: Int, val pending: Int, val mutual: Long?, val coverage: Long?, val transfer: Long)

    private suspend fun observed(r: Replica) = Observed(
        r.preview.sessionCount(), r.preview.pending(peer).size,
        r.preview.lastReconciliation.value, r.preview.lastPeerCoverage.value, r.preview.transferAt.value,
    )

    /** Delivers a conflicting copy of [wire] to [to]; it is removed, and nothing observable changes on either side. */
    private suspend fun assertRejected(type: String, to: Replica, wire: ByteArray) {
        conflict(to, wire)
        val before = observed(a) to observed(b)
        val replies = mutableListOf<ByteArray>()
        assertEquals(type, RelayDisposition.REJECTED, to.preview.relayReceive(peer, wire) { replies += it })
        assertEquals("$type must not produce a reply or receipt", 0, replies.size)
        assertEquals("$type must not change records, pending work or freshness", before, observed(a) to observed(b))
    }

    @Test fun everyRelayMessageTypeRemovesAPermanentRejectionWithoutDeliveryOrFreshness() = runBlocking {
        record(); record()
        // Refuse the later operation: a valid successor of a refused operation would be held for causal order.
        val (group, refused) = a.preview.pending(peer).also { assertEquals(2, it.size) }
        val bystander = setOf(refused.id, group.id)

        // Record operation: not applied, no receipt; the sender keeps it pending. Its retained envelope reuses the
        // same message ID, so only this operation stays refused while the faulty state persists.
        assertRejected("group", b, a.preview.prepare(peer, refused))
        assertEquals(bystander, a.preview.pending(peer).map { it.id }.toSet())

        // Application receipt: removal from the queue must not confirm the sender's operation.
        val receipts = mutableListOf<ByteArray>()
        assertEquals(RelayDisposition.CONSUMED, b.preview.relayReceive(peer, a.preview.prepare(peer, group)) { receipts += it })
        assertRejected("receipt", a, receipts.single())
        assertEquals(bystander, a.preview.pending(peer).map { it.id }.toSet())

        val dataset = a.repo.sync.localState().dataset
        val progress = JSONObject().put("dataset", dataset).put("complete", true)
        assertRejected("relay-progress-request-v1", b, sealed(a, control("relay-progress-request-v1")))
        assertRejected("relay-progress-response-v1 (late)", a,
            sealed(b, control("relay-progress-response-v1").put("progress", progress)))
        assertRejected("relay-test-v1", b, sealed(a, control("relay-test-v1")))
        val test = UUID.randomUUID()
        a.preview.relayTestRequest(peer, test)
        assertRejected("relay-test-result-v1", a, sealed(b, control("relay-test-result-v1", test)))
        assertRejected("merge-review-v1", b, sealed(a, control("merge-review-v1")))
        assertRejected("checkpoint-request-v1", b, sealed(a, control("checkpoint-request-v1")
            .put("request", CheckpointRequest(dataset, "0".repeat(64), 0).json())))
        val (probe, _) = requireNotNull(a.preview.relayProgressRequest(peer))
        assertRejected("merge-review-result-v1", a, sealed(b, control("merge-review-result-v1", probe)))

        // An envelope the engine cannot open at all is removed the same way.
        val corrupt = a.preview.prepare(peer, group).also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertEquals(RelayDisposition.REJECTED, b.preview.relayReceive(peer, corrupt) { error("No reply") })

        // A redelivered valid record is a duplicate; its fresh receipt confirms only that operation.
        val honest = mutableListOf<ByteArray>()
        assertEquals(RelayDisposition.CONSUMED, b.preview.relayReceive(peer, a.preview.prepare(peer, group)) { honest += it })
        assertEquals(RelayDisposition.CONSUMED, a.preview.relayReceive(peer, honest.single()) { error("No reply") })
        assertEquals(listOf(refused.id), a.preview.pending(peer).map { it.id })
        assertEquals(1, b.preview.sessionCount())
    }

    /** A bounded relay inbox (ARQS polls at most two deliveries) that records queue acknowledgments. */
    private class Mailbox(private val local: UUID, private val remote: UUID) : RelayMailbox {
        val queue = mutableListOf<Pair<Delivery, ByteArray>>()
        val acks = mutableListOf<Pair<UUID, AckStatus>>()
        val sent = mutableListOf<ByteArray>()
        var polls = 0
        var failAck = false

        fun enqueue(wire: ByteArray): UUID {
            val now = Instant.now()
            val empty = JsonObject(emptyMap())
            val delivery = Delivery(UUID.randomUUID(), local, now, "queued",
                packet = DeliveryPacket(UUID.randomUUID(), 1, remote, local, empty, null, empty, empty, now))
            queue += delivery to wire
            return delivery.deliveryId
        }

        override suspend fun poll() = queue.take(2).map { it.first }.also { polls++ }
        override suspend fun envelopeFromPinnedPeer(delivery: Delivery, local: UUID, remote: UUID) =
            queue.first { it.first == delivery }.second
        override suspend fun acknowledge(deliveryId: UUID, disposition: AckStatus) {
            if (failAck) throw java.io.IOException("Synthetic lost mailbox acknowledgement")
            acks += deliveryId to disposition
            queue.removeAll { it.first.deliveryId == deliveryId }
        }
        override suspend fun send(from: UUID, to: UUID, attemptId: UUID, wireBytes: ByteArray): PacketSendResult {
            sent += wireBytes
            return PacketSendResult("accepted", attemptId)
        }
    }

    @Test fun custodyIsNotActivityAndLanStillDeliversQueuedWork() = runBlocking {
        record()
        val group = a.preview.pending(peer).single()
        val local = UUID.randomUUID()
        val remote = UUID.randomUUID()
        val mailbox = Mailbox(local, remote)
        val relay = SecureRelay(a.preview, mailbox, local, remote, peer)
        val before = a.preview.transferAt.value

        // Uploading the record is sending it (followup 22a). Its custody afterwards neither starts nor extends activity.
        relay.cycle(submitPending = true, pollInbox = true, checkProgress = false)
        val uploaded = a.preview.transferAt.value
        assertTrue(uploaded > before)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5))
        repeat(3) { relay.cycle(submitPending = true, pollInbox = true, checkProgress = false) }
        val oldWire = mailbox.sent.single()
        assertEquals(uploaded, a.preview.transferAt.value)
        assertEquals(1, a.preview.relayCustodyCount(peer, "$local:$remote:"))
        assertEquals(0, a.preview.relayCustodyCount(peer, "$remote:$local:"))
        assertEquals(group, a.preview.pending(peer).single())

        val direct = object : OpaqueRoute {
            override val kind = RouteKind.IP
            override suspend fun exchange(message: ByteArray) = b.preview.receive(message)
        }
        a.preview.send(peer, group, direct)
        assertTrue(a.preview.pending(peer).isEmpty())
        assertEquals(0, a.preview.relayCustodyCount(peer))
        assertTrue(a.preview.transferAt.value > before)
        val appliedAt = b.preview.transferAt.value
        assertEquals(RelayDisposition.CONSUMED, b.preview.relayReceive(peer, oldWire) { receipt ->
            a.preview.relayReceive(peer, receipt) { error("No reply to receipt") }
        })
        assertEquals(appliedAt, b.preview.transferAt.value)
        assertEquals(1, b.preview.sessionCount())
    }

    /**
     * Optional two-origin lab with the deployed-compatible server implementation and a test CA.
     * The origins are required to be loopback; a normal unit run never contacts a server.
     */
    @Test fun disposableHttpsRelaysRepairAnExistingCaregiverWithOnlyAQRCodeOrLinkCode() = runBlocking {
        val primary = System.getenv("PUMPING_RELAY_LAB_A")
        val other = System.getenv("PUMPING_RELAY_LAB_B")
        val trust = System.getenv("PUMPING_RELAY_LAB_TRUST")
        assumeTrue(primary != null && other != null && trust != null)
        val origin = relayOrigin(requireNotNull(primary))
        val alternate = relayOrigin(requireNotNull(other))
        require(origin != alternate && listOf(origin, alternate).all {
            java.net.URI(it).host in setOf("localhost", "127.0.0.1")
        })
        val trustProperty = "javax.net.ssl.trustStore"
        val passwordProperty = "javax.net.ssl.trustStorePassword"
        val previousTrust = System.getProperty(trustProperty)
        val previousPassword = System.getProperty(passwordProperty)
        System.setProperty(trustProperty, requireNotNull(trust))
        System.setProperty(passwordProperty, "changeit")
        val protector = JcaAesGcmKeyProtector(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
        fun port(slot: String) = OperationalPreviewRelay(context, {}, slot, protector)
        var sender = port("arqslaba")
        var receiver = port("arqslabb")
        val wrongOrigin = port("arqslabc")
        val outsider = port("arqslabd")
        val senderFingerprint = a.preview.fingerprint()
        val receiverFingerprint = b.preview.fingerprint()
        try {
            sender.enable(origin)
            receiver.enable(origin)
            wrongOrigin.enable(alternate)
            val direct = object : OpaqueRoute {
                override val kind = RouteKind.IP
                override suspend fun exchange(message: ByteArray) = b.preview.receive(message, receiver)
            }
            val idleStart = System.nanoTime()
            assertTrue(a.preview.enrollRelay(peer, direct, sender))
            assertTrue(receiver.hasRoute(peer))
            println("Build3 isolated initial-idle-route-ms=${(System.nanoTime() - idleStart) / 1_000_000}")

            val stranger = replica()
            val strangerPair = trust(stranger, replica())
            outsider.enable(origin)
            val misdirected = receiver.issueRepair(b.preview, peer)
            outsider.redeemRepair(stranger.preview, strangerPair, misdirected.code)
            outsider.cycle(stranger.preview, submitPending = true)
            receiver.cycle(b.preview, submitPending = false, checkProgress = false)
            assertTrue(receiver.hasRoute(peer)) // the verified existing route survives
            assertFalse(outsider.hasRoute(strangerPair))
            assertEquals(0, b.preview.sessionCount())
            outsider.cancelRepair()
            outsider.retryRouteCleanup(force = true)
            receiver.cancelRepair()

            record()
            sender.cycle(a.preview, submitPending = true, pollInbox = false)
            assertEquals(1, sender.custodyCount(a.preview, peer))
            assertEquals(0, b.preview.sessionCount())

            sender.beginDeletion(origin)
            assertFalse(sender.cycle(a.preview))
            assertTrue(sender.confirmDeletion(origin))
            sender.finishDeletion { local ->
                SecurePreview.discardRelayAttempts(context as PumpingApp, local)
            }
            assertEquals(RelayDeletion.DELETED, sender.deletion())
            assertEquals(1, a.preview.pending(peer).size)
            // An ordinary outgoing probe from B discovers the endpoint deleted by A.
            assertFalse(receiver.sendConnectionTest(b.preview, peer, UUID.randomUUID()))
            assertEquals(RelayRepairStatus.ROUTE_UNAVAILABLE, receiver.repairStatus(peer))
            assertTrue(receiver.hasRegistration())

            sender.allowRegistrationAfterDeletion()
            sender.enable(origin)
            val offer = receiver.issueRepair(b.preview, peer)
            assertTrue(runCatching { wrongOrigin.redeemRepair(a.preview, peer, offer.code) }.isFailure)
            assertFalse(wrongOrigin.hasRoute(peer))
            assertTrue(runCatching { RelayRepairCode.decode(offer.qr(), alternate) }.isFailure)
            sender.redeemRepair(a.preview, peer, RelayRepairCode.decode(offer.qr(), origin).code)
            val senderActivity = a.preview.transferAt.value
            val receiverActivity = b.preview.transferAt.value
            val senderFreshness = a.preview.lastPeerCoverage.value to a.preview.lastReconciliation.value
            val receiverFreshness = b.preview.lastPeerCoverage.value to b.preview.lastReconciliation.value
            assertFalse(sender.hasRoute(peer))
            assertFalse(receiver.hasRoute(peer))
            assertEquals(0, b.preview.sessionCount())
            sender.cycle(a.preview, submitPending = true) // proof only

            // Reopen both ports with the same protected registration and pending attempt data.
            sender = port("arqslaba")
            receiver = port("arqslabb")
            repeat(6) {
                receiver.cycle(b.preview, submitPending = false, checkProgress = false)
                sender.cycle(a.preview, submitPending = false, checkProgress = false)
            }
            assertTrue(sender.hasRoute(peer))
            assertTrue(receiver.hasRoute(peer))
            assertEquals(0, b.preview.sessionCount()) // no tracking transfer from the proof itself
            assertEquals(senderActivity, a.preview.transferAt.value)
            assertEquals(receiverActivity, b.preview.transferAt.value)
            assertEquals(senderFreshness, a.preview.lastPeerCoverage.value to a.preview.lastReconciliation.value)
            assertEquals(receiverFreshness, b.preview.lastPeerCoverage.value to b.preview.lastReconciliation.value)
            assertEquals(senderFingerprint, a.preview.fingerprint())
            assertEquals(receiverFingerprint, b.preview.fingerprint())
            assertEquals(peer, a.preview.activeRelationshipOrNull())
            assertEquals(peer, b.preview.activeRelationshipOrNull())

            sender.cycle(a.preview)
            receiver.cycle(b.preview)
            sender.cycle(a.preview)
            assertEquals(1, b.preview.sessionCount())
            assertTrue(a.preview.pending(peer).isEmpty())

            // Delete B this time. Repair solely with the human-transferable code, no scanner or direct exchange.
            receiver.beginDeletion(origin)
            assertTrue(receiver.confirmDeletion(origin))
            receiver.finishDeletion {}
            assertFalse(sender.sendConnectionTest(a.preview, peer, UUID.randomUUID()))
            assertFalse(sender.hasRoute(peer))
            receiver.allowRegistrationAfterDeletion()
            receiver.enable(origin)
            val manual = sender.issueRepair(a.preview, peer)
            receiver.redeemRepair(b.preview, peer, manual.code.lowercase())
            repeat(6) { receiver.cycle(b.preview); sender.cycle(a.preview) }
            assertTrue(sender.hasRoute(peer) && receiver.hasRoute(peer))
            assertEquals(1, b.preview.sessionCount())

            exerciseRemoteResume(sender, receiver, origin, direct)

            // Re-enroll one deleted endpoint while the other side has an asymmetric backlog.
            val before = b.preview.sessionCount()
            repeat(32) { record() }
            sender.beginDeletion(origin)
            assertTrue(sender.confirmDeletion(origin))
            sender.finishDeletion {}
            assertFalse(receiver.sendConnectionTest(b.preview, peer, UUID.randomUUID()))
            sender.allowRegistrationAfterDeletion()
            sender.enable(origin)
            val coordinator = app.pumping.sync.preview.PreviewCoordinator {}
            val started = System.nanoTime()
            coordinator.advance(a.preview, { direct }, sender, pollDue = false, checkDirect = true)
            assertTrue(sender.hasRoute(peer) && receiver.hasRoute(peer))
            val routeMs = (System.nanoTime() - started) / 1_000_000
            repeat(35) { sender.cycle(a.preview); receiver.cycle(b.preview) }
            assertEquals(before + 32, b.preview.sessionCount())
            assertTrue(a.preview.pending(peer).isEmpty())
            println("Build3 isolated backlog=32 route-and-first-pass-ms=$routeMs convergence-ms=${(System.nanoTime() - started) / 1_000_000}")
        } finally {
            // All three credentials were created on isolated test servers in this run.
            listOf(sender, receiver, wrongOrigin, outsider).forEach { port -> runCatching { port.removeTestIdentity() } }
            if (previousTrust == null) System.clearProperty(trustProperty) else System.setProperty(trustProperty, previousTrust)
            if (previousPassword == null) System.clearProperty(passwordProperty) else System.setProperty(passwordProperty, previousPassword)
        }
    }

    private suspend fun exerciseRemoteResume(
        sender: OperationalPreviewRelay, receiver: OperationalPreviewRelay, origin: String, direct: OpaqueRoute,
    ) {
        var mask = 3
        var otherMask = 3
        a.preview.localTransportIntent = { mask }
        b.preview.localTransportIntent = { otherMask }
        a.preview.probe(peer, direct)
        assertTrue(a.preview.peerAllows(peer, app.pumping.sync.preview.SyncTransport.RELAY))
        val before = b.preview.sessionCount()
        repeat(12) { record() }
        repeat(6) { sender.cycle(a.preview, submitPending = true, pollInbox = false, checkProgress = false) }
        mask = 1
        sender.disable()
        assertFalse(sender.cycle(a.preview))
        a.preview.probe(peer, direct)
        assertFalse(b.preview.peerAllows(peer, app.pumping.sync.preview.SyncTransport.RELAY))
        repeat(3) { receiver.cycle(b.preview) }
        assertEquals(before, b.preview.sessionCount())

        mask = 3
        sender.enable(origin)
        sender.cycle(a.preview, submitPending = false, pollInbox = false, checkProgress = false)
        val receiverGeneration = requireNotNull(receiver.mutedRouteGeneration(peer))
        val slices = mutableListOf<app.pumping.sync.preview.RelayInboxSlice>()
        app.pumping.sync.preview.drainMutedRelay {
            receiver.mutedInboxSlice(b.preview, peer, receiverGeneration).also {
                slices += it
                check(slices.size <= 8)
            }
        }
        assertTrue(b.preview.peerAllows(peer, app.pumping.sync.preview.SyncTransport.RELAY))
        assertEquals(before + 12, b.preview.sessionCount())
        assertEquals(12, a.preview.pending(peer).size)
        assertEquals(6, slices.count { it == app.pumping.sync.preview.RelayInboxSlice.PROGRESSED })
        repeat(9) { receiver.cycle(b.preview); sender.cycle(a.preview) }
        assertTrue(a.preview.pending(peer).isEmpty())
        assertTrue(b.preview.deferredApplicationReceipts(peer).isEmpty())

        mask = 1
        otherMask = 1
        a.preview.probe(peer, direct)
        sender.disable()
        receiver.disable()
        assertFalse(sender.cycle(a.preview))
        assertFalse(receiver.cycle(b.preview))
        assertFalse(a.preview.peerAllows(peer, app.pumping.sync.preview.SyncTransport.RELAY))
        assertFalse(b.preview.peerAllows(peer, app.pumping.sync.preview.SyncTransport.RELAY))
        mask = 3
        sender.enable(origin)
        sender.cycle(a.preview, submitPending = false, pollInbox = false, checkProgress = false)
        receiver.mutedInboxSlice(b.preview, peer, receiverGeneration)
        assertFalse(b.preview.peerAllows(peer, app.pumping.sync.preview.SyncTransport.RELAY))
        otherMask = 3
        receiver.enable(origin)
        receiver.mutedInboxSlice(b.preview, peer, receiverGeneration)
        sender.mutedInboxSlice(a.preview, peer, requireNotNull(sender.mutedRouteGeneration(peer)))
        assertTrue(a.preview.peerAllows(peer, app.pumping.sync.preview.SyncTransport.RELAY))
        assertTrue(b.preview.peerAllows(peer, app.pumping.sync.preview.SyncTransport.RELAY))
    }

    @Test fun mutedPeerSuppressesOrdinaryRequestsAndActivationRetainsReceiptThroughAckFailure() = runBlocking {
        a.preview.localTransportIntent = { 1 }
        b.preview.localTransportIntent = { 3 }
        val direct = object : OpaqueRoute {
            override val kind = RouteKind.IP
            override suspend fun exchange(message: ByteArray) = b.preview.receive(message)
        }
        // The second compatible authenticated probe confirms B's initial revision on both sides.
        a.preview.probe(peer, direct)
        a.preview.probe(peer, direct)
        assertFalse(b.preview.peerAllows(peer, app.pumping.sync.preview.SyncTransport.RELAY))
        record()
        val operation = a.preview.pending(peer).single()
        val local = UUID.randomUUID()
        val remote = UUID.randomUUID()
        val mailbox = Mailbox(local, remote)
        val relay = SecureRelay(b.preview, mailbox, local, remote, peer)
        mailbox.enqueue(a.preview.prepare(peer, operation))
        repeat(3) { relay.cycle(submitPending = true, pollInbox = true, checkProgress = true) }
        assertEquals(0, mailbox.polls)
        assertTrue(mailbox.sent.isEmpty())
        assertEquals(0, b.preview.sessionCount())

        mailbox.failAck = true
        relay.cycle(submitPending = false, pollInbox = true, checkProgress = false, mutedDrain = true)
        assertEquals(1, mailbox.queue.size)
        assertEquals(1, b.preview.sessionCount())
        val receipt = b.preview.deferredApplicationReceipts(peer).single().first
        mailbox.failAck = false
        relay.cycle(submitPending = false, pollInbox = true, checkProgress = false, mutedDrain = true)
        assertTrue(mailbox.queue.isEmpty())
        assertEquals(1, b.preview.sessionCount())
        assertEquals(receipt, b.preview.deferredApplicationReceipts(peer).single().first)
        assertTrue(mailbox.sent.isEmpty())
        assertEquals(1, a.preview.pending(peer).size)
    }

    @Test fun permanentRejectionsCannotHoldTheBoundedInboxWhileRecoverableFailuresRetry() = runBlocking {
        record(); record()
        val (group, refused) = a.preview.pending(peer).also { assertEquals(2, it.size) }
        val local = UUID.randomUUID()
        val remote = UUID.randomUUID()
        val mailbox = Mailbox(local, remote)
        val relay = SecureRelay(b.preview, mailbox, local, remote, peer)

        // Two permanently refused deliveries fill the whole poll window ahead of a valid record.
        val first = sealed(a, control("relay-progress-request-v1")).also { conflict(b, it) }
        val second = a.preview.prepare(peer, refused).also { conflict(b, it) }
        val rejected = listOf(mailbox.enqueue(first), mailbox.enqueue(second))
        val valid = mailbox.enqueue(a.preview.prepare(peer, group))

        // Storage cannot take the record yet: the application inbox is full, a recoverable condition.
        repeat(64) { b.sql.execSQL("INSERT INTO preview_inbox VALUES ('synthetic-full', ?, x'00')", arrayOf("$it")) }

        relay.cycle(submitPending = false, pollInbox = true, checkProgress = false)
        assertEquals(rejected.map { it to AckStatus.REJECTED }, mailbox.acks)
        assertEquals(listOf(valid), mailbox.queue.map { it.first.deliveryId })
        assertTrue("a rejection is never an application receipt", mailbox.sent.isEmpty())

        relay.cycle(submitPending = false, pollInbox = true, checkProgress = false)
        assertEquals("the recoverable delivery keeps custody", listOf(valid), mailbox.queue.map { it.first.deliveryId })
        assertEquals(2, mailbox.acks.size)
        assertEquals(0, b.preview.sessionCount())
        assertTrue(mailbox.sent.isEmpty())

        b.sql.execSQL("DELETE FROM preview_inbox WHERE peer='synthetic-full'")
        relay.cycle(submitPending = false, pollInbox = true, checkProgress = false)
        assertTrue(mailbox.queue.isEmpty())
        assertEquals(valid to AckStatus.RECEIVED, mailbox.acks.last())
        assertEquals(1, b.preview.sessionCount())

        // The application receipt travels separately and is what confirms the sender's operation.
        val receipt = mailbox.sent.single()
        assertEquals(2, a.preview.pending(peer).size)
        assertEquals(RelayDisposition.CONSUMED, a.preview.relayReceive(peer, receipt) { error("No reply") })
        assertEquals(listOf(refused.id), a.preview.pending(peer).map { it.id })
    }
}
