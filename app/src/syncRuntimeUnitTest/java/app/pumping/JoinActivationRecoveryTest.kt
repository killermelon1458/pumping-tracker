package app.pumping

// Regression adapted from the independent PSA-09 audit at 10d2e1e.
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.PumpDatabase
import app.pumping.data.Repository
import app.pumping.data.Session
import app.pumping.data.newId
import app.pumping.sync.preview.CheckpointRequest
import app.pumping.sync.preview.RelayDisposition
import app.pumping.sync.preview.JoinChoice
import app.pumping.sync.preview.RejectedCheckpoint
import app.pumping.sync.preview.SecurePreview
import app.pumping.observability.ObservationEvent
import javax.crypto.KeyGenerator
import java.util.concurrent.Callable
import app.pumping.sync.preview.TrackingCheckpointTransfer
import app.pumping.sync.preview.TrackingMergeReview
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import us.voidpoint.arqs.e2ee.ApplicationContext
import us.voidpoint.arqs.e2ee.E2ee
import us.voidpoint.arqs.e2ee.InspectedInvitation
import us.voidpoint.arqs.e2ee.InspectedResponse
import us.voidpoint.arqs.e2ee.JcaAesGcmKeyProtector
import us.voidpoint.arqs.e2ee.PairingApproval
import us.voidpoint.arqs.e2ee.RelationshipId
import us.voidpoint.arqs.e2ee.android.SupportSqliteStores
import us.voidpoint.arqs.e2ee.android.TransactionRunner

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class JoinActivationRecoveryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val opened = mutableListOf<PumpDatabase>()
    private val names = mutableListOf<String>()
    private val peer = RelationshipId.fromHex("cd".repeat(32))

    private inner class Device {
        private val name = "audit-${UUID.randomUUID()}.db".also(names::add)
        lateinit var repo: Repository
            private set
        lateinit var review: TrackingMergeReview
            private set
        init { open() }
        private fun open() {
            val db = Room.databaseBuilder(context, PumpDatabase::class.java, name).allowMainThreadQueries().build()
            opened += db
            TrackingMergeReview.installTables(db.openHelper.writableDatabase)
            TrackingCheckpointTransfer.installTables(db.openHelper.writableDatabase)
            repo = Repository(db)
            review = TrackingMergeReview(repo)
        }
        fun e2ee(): E2ee {
            val db = repo.db
            val store = SupportSqliteStores.create(db.openHelper.writableDatabase, object : TransactionRunner {
                override fun <T> runInTransaction(body: Callable<T>): T = db.runInTransaction(body)
            })
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            return E2ee.initialize(store, JcaAesGcmKeyProtector(key), ApplicationContext.of("app.pumping.audit.test"))
        }

        fun restart() {
            opened.remove(repo.db)
            repo.db.close()
            open()
        }
        fun granted(): Boolean = repo.db.openHelper.writableDatabase
            .query("SELECT 1 FROM sync_interface_grants WHERE peer=?", arrayOf(peer.toHex())).use { it.moveToFirst() }
    }

    @After fun close() {
        opened.forEach { it.close() }
        names.forEach { context.deleteDatabase(it) }
    }

    private var start = 1_000_000L
    private suspend fun edit(device: Device): String {
        start += 3_600_000L
        val id = newId()
        device.repo.saveSession(Session(id, start, start + 1_200_000, 1200, 100000))
        return id
    }

    /** One authenticated merge-review message from [from] to [to], as SecurePreview.acceptMergeOffer handles it. */
    private suspend fun deliver(from: Device, to: Device) {
        val body = from.review.offer(peer, "merge-review-v1", UUID.randomUUID().toString())
        to.review.accept(peer, body, to.repo.sync.replicaId())
        to.review.commitApproved(peer)
    }

    private suspend fun introduce(a: Device, b: Device) {
        edit(a); edit(b)
        deliver(a, b); deliver(b, a)
    }

    @Test fun mergeControlBothDevicesActivate() = runBlocking {
        val a = Device(); val b = Device()
        introduce(a, b)
        a.review.approve(peer, requireNotNull(a.review.preview(peer)).stamp)
        b.review.approve(peer, requireNotNull(b.review.preview(peer)).stamp)
        deliver(b, a)                 // A activates
        deliver(a, b)                 // B activates
        deliver(b, a)
        assertTrue(a.granted() && b.granted())
        assertTrue(a.review.peerReady(peer) && b.review.peerReady(peer))
    }

    @Test fun mergeEditBetweenActivationsSurvivesInterruptedAcceptance() = runBlocking {
        val a = Device()
        val b = Device()
        introduce(a, b)
        a.review.approve(peer, requireNotNull(a.review.preview(peer)).stamp)
        b.review.approve(peer, requireNotNull(b.review.preview(peer)).stamp)
        deliver(b, a)
        assertTrue(a.granted())
        val added = edit(b)
        val activated = a.review.offer(peer, "merge-review-v1", UUID.randomUUID().toString())
        b.review.accept(peer, activated, b.repo.sync.replicaId())
        b.restart() // Authenticated offer was saved, but commitApproved did not run.
        assertFalse(b.granted())
        deliver(a, b)
        deliver(b, a)
        assertTrue(a.review.peerReady(peer) && b.review.peerReady(peer))
        b.repo.sync.groups().forEach { a.repo.sync.receive(it) }
        assertNotNull(a.repo.dao.session(added))
        assertNotNull(b.repo.dao.session(added))
    }

    @Test fun replaceEditRequiresFreshBackupWithoutChangingActivatedLineage() = runBlocking {
        val recipient = Device()
        val source = Device()
        introduce(recipient, source)
        recipient.review.approve(peer, requireNotNull(recipient.review.preview(peer)).stamp, JoinChoice.REPLACE) { }
        deliver(recipient, source)
        val offer = requireNotNull(source.review.preview(peer))
        assertTrue(offer.requestedReplacement)
        source.review.approve(peer, offer.stamp, JoinChoice.SHARE)
        deliver(recipient, source)
        deliver(source, recipient)
        val original = requireNotNull(recipient.review.replacement(peer))
        val checkpoint = requireNotNull(source.repo.sync.retainedCheckpoint())
        val added = edit(recipient)
        recipient.restart()
        assertNull(recipient.review.replacement(peer))
        assertNotNull(recipient.repo.dao.session(added))
        assertFalse(recipient.granted())
        val again = requireNotNull(recipient.review.preview(peer))
        assertFalse(again.approved)
        assertTrue(runCatching { recipient.review.approve(peer, again.stamp, JoinChoice.REPLACE) {
            error("Recovery backup write failed")
        } }.isFailure)
        assertNull(recipient.review.replacement(peer))
        recipient.review.approve(peer, again.stamp, JoinChoice.REPLACE) { stamp ->
            assertEquals(original.stamp, stamp)
            assertNotNull(recipient.repo.dao.session(added))
        }
        deliver(recipient, source)
        deliver(source, recipient)
        val renewed = requireNotNull(recipient.review.replacement(peer))
        assertEquals(original.dataset, renewed.dataset)
        assertEquals(original.digest, renewed.digest)
        assertEquals(original.recipient, renewed.recipient)
        recipient.review.applyReplacement(peer, checkpoint)
        deliver(recipient, source)
        assertTrue(recipient.review.peerReady(peer) && source.review.peerReady(peer))
        assertEquals(source.repo.dao.allSessions(), recipient.repo.dao.allSessions())
        assertNull(recipient.repo.dao.session(added))
        Unit
    }

    @Test fun sourceEditBeforeReplaceActivationRequiresFreshApprovalFromBothDevices() = runBlocking {
        val recipient = Device()
        val source = Device()
        introduce(recipient, source)
        recipient.review.approve(peer, requireNotNull(recipient.review.preview(peer)).stamp, JoinChoice.REPLACE) { }
        deliver(recipient, source)
        source.review.approve(peer, requireNotNull(source.review.preview(peer)).stamp, JoinChoice.SHARE)
        val added = edit(source)
        deliver(recipient, source)
        assertFalse(source.granted())
        deliver(source, recipient)
        val review = requireNotNull(recipient.review.preview(peer))
        assertFalse(review.approved)
        recipient.review.approve(peer, review.stamp, JoinChoice.REPLACE) { }
        deliver(recipient, source)
        assertFalse(source.granted())
        source.review.approve(peer, requireNotNull(source.review.preview(peer)).stamp, JoinChoice.SHARE)
        deliver(recipient, source)
        deliver(source, recipient)
        recipient.review.applyReplacement(peer, requireNotNull(source.repo.sync.retainedCheckpoint()))
        assertNotNull(recipient.repo.dao.session(added))
        deliver(recipient, source)
        assertTrue(source.review.peerReady(peer))
    }

    @Test fun failedCheckpointInstallRetainsLiveHistoryAndAllowsFreshTransfer() = runBlocking {
        val recipient = Device()
        val source = Device()
        introduce(recipient, source)
        recipient.review.approve(peer, requireNotNull(recipient.review.preview(peer)).stamp, JoinChoice.REPLACE) { }
        deliver(recipient, source)
        source.review.approve(peer, requireNotNull(source.review.preview(peer)).stamp, JoinChoice.SHARE)
        deliver(recipient, source)
        deliver(source, recipient)

        val root = requireNotNull(source.repo.sync.retainedCheckpoint())
        val localBefore = recipient.repo.dao.allSessions()
        fun transfer() = TrackingCheckpointTransfer(recipient.repo.db.openHelper.writableDatabase)
        val request = CheckpointRequest(root.dataset, root.digest, 0)
        transfer().start(peer.toHex(), root.dataset, root.digest)
        val wrongBytes = TrackingCheckpointTransfer.encode(root.copy(payload = "{}"))
        transfer().put(peer.toHex(), request, TrackingCheckpointTransfer.page(request, wrongBytes))
        suspend fun install() = transfer().installWhenComplete(recipient.repo.db, peer.toHex(), eligible = {
            recipient.review.replacement(peer) != null
        }) { recipient.review.applyReplacement(peer, it) }
        assertTrue(runCatching { install() }.exceptionOrNull() is RejectedCheckpoint)
        assertEquals(localBefore, recipient.repo.dao.allSessions())
        assertNull(transfer().active(peer.toHex()))
        recipient.restart()
        transfer().start(peer.toHex(), root.dataset, root.digest)
        assertNull(transfer().active(peer.toHex()))
        assertFalse(requireNotNull(recipient.review.preview(peer)).approved)
        recipient.review.approve(peer, requireNotNull(recipient.review.preview(peer)).stamp, JoinChoice.REPLACE) { }
        transfer().start(peer.toHex(), root.dataset, root.digest)
        transfer().put(peer.toHex(), request, TrackingCheckpointTransfer.page(request, TrackingCheckpointTransfer.encode(root)))
        assertTrue(install())
        assertEquals(source.repo.dao.allSessions(), recipient.repo.dao.allSessions())
    }

    @Test fun rejectedControlReleasesRelayCustodyAndNextAuthenticatedOfferStillActivates() = runBlocking {
        val a = Device()
        val b = Device()
        val alpha = a.e2ee()
        val beta = b.e2ee()
        val invitation = beta.inspect(alpha.createInvitation().text()) as InspectedInvitation
        val response = beta.acceptInvitation(invitation, PairingApproval.of(alpha.identityId))
        val inspected = alpha.inspect(response.responseText()) as InspectedResponse
        val relationship = alpha.completePairing(inspected, PairingApproval.of(beta.identityId)).relationshipId

        // The host test uses the pinned real E2EE and Room replay store. Android hardware
        // key protection is exercised separately by the physical fixture.
        val constructor = SecurePreview::class.java.getDeclaredConstructor(
            PumpDatabase::class.java, E2ee::class.java, Function1::class.java,
            Repository::class.java, Boolean::class.javaPrimitiveType,
        )
        constructor.isAccessible = true
        val noMetrics: (ObservationEvent) -> Unit = {}
        a.repo.db.openHelper.writableDatabase.execSQL(
            "CREATE TABLE tracking_device_name (id INTEGER NOT NULL PRIMARY KEY, name TEXT NOT NULL, revision INTEGER NOT NULL)",
        )
        val receiver = constructor.newInstance(a.repo.db, alpha, noMetrics, a.repo, false)
        val responseWires = mutableListOf<ByteArray>()
        suspend fun deliver(body: JSONObject): Boolean = receiver.relayReceive(
            relationship, beta.seal(relationship, body.toString().encodeToByteArray()).envelopeBytes(),
        ) { responseWires.add(it) } == RelayDisposition.CONSUMED

        val first = b.review.offer(relationship, "merge-review-v1", UUID.randomUUID().toString())
        assertTrue(deliver(first))
        a.review.approve(relationship, requireNotNull(a.review.preview(relationship)).stamp)
        val own = a.review.offer(relationship, "merge-review-v1", UUID.randomUUID().toString())
        b.review.accept(relationship, own, b.repo.sync.replicaId())
        b.review.approve(relationship, requireNotNull(b.review.preview(relationship)).stamp)
        val approved = b.review.offer(relationship, "merge-review-v1", UUID.randomUUID().toString())
        val refused = JSONObject(approved.toString()).put("choice", "invalid-choice")
        assertTrue(deliver(refused))
        assertEquals(1, responseWires.size)
        assertFalse(a.repo.sync.localState().linked)
        assertTrue(deliver(approved))
        assertEquals(2, responseWires.size)
        assertTrue(a.repo.sync.localState().linked)

        // A requested digest is no longer available. ACK the request and respond with a
        // challenge-bound unavailable result so the recipient can release its old staging.
        val dataset = a.repo.sync.localState().dataset
        val stale = JSONObject().put("type", "checkpoint-request-v1")
            .put("challenge", UUID.randomUUID().toString())
            .put("request", CheckpointRequest(dataset, "0".repeat(64), 0).json())
        assertTrue(deliver(stale))
        val reply = requireNotNull(beta.open(responseWires.last()).verifiedMessage)
        assertTrue(JSONObject(reply.payload().decodeToString()).isNull("page"))
    }
}
