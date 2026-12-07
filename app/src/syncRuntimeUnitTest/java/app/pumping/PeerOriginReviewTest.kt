package app.pumping

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.PumpDatabase
import app.pumping.data.Repository
import app.pumping.data.Session
import app.pumping.sync.JoinManifest
import app.pumping.sync.mergeApprovalStamp
import app.pumping.sync.preview.TrackingCheckpointTransfer
import app.pumping.sync.preview.TrackingMergeReview
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import us.voidpoint.arqs.e2ee.RelationshipId

/** Defensive adaptation of the independent PSA-01 regression. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class PeerOriginReviewTest {
    @Test fun reviewRejectsLocalReplicaAndPinsTheApprovedPeerAcrossLaterOffers() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<PumpingApp>()
        val database = Room.inMemoryDatabaseBuilder(context, PumpDatabase::class.java).build()
        try {
            val repo = Repository(database)
            val sql = database.openHelper.writableDatabase
            TrackingMergeReview.installTables(sql)
            TrackingCheckpointTransfer.installTables(sql)
            repo.saveSession(Session(start = 1_000_000, end = 1_060_000, activeSeconds = 60, volume = 30_000))
            val own = repo.sync.joinManifest()
            val replica = repo.sync.replicaId()
            val peer = RelationshipId.fromHex("ab".repeat(32))
            val review = TrackingMergeReview(repo)
            val unknown = JoinManifest("peer-dataset", "${UUID.randomUUID()}/${UUID.randomUUID()}", 0, emptyMap())
            val sameReplica = unknown.copy(origin = "$replica/${UUID.randomUUID()}")
            fun body(manifest: JoinManifest, revision: Long, approval: String? = null, activated: Boolean = false) =
                JSONObject().put("manifest", manifest.json()).put("revision", revision)
                    .put("approval", approval ?: JSONObject.NULL).put("activated", activated)
            assertTrue(runCatching { mergeApprovalStamp(peer.toHex(), own, sameReplica) }.isFailure)
            assertTrue(runCatching { review.accept(peer, body(sameReplica, 1), replica) }.isFailure)
            val stamp = mergeApprovalStamp(peer.toHex(), own, unknown)
            assertTrue(review.accept(peer, body(unknown, 1, stamp), replica))
            review.approve(peer, stamp)
            review.commitApproved(peer)
            assertTrue(review.ownsOrigin(peer, unknown.origin))
            assertFalse(review.ownsOrigin(peer, own.origin))
            assertTrue(review.accept(peer, body(unknown, 2, stamp, activated = true), replica))
            val different = unknown.copy(origin = "${UUID.randomUUID()}/${UUID.randomUUID()}")
            assertTrue(runCatching { review.accept(peer, body(different, 3, stamp, activated = true), replica) }.isFailure)
            assertTrue(review.ownsOrigin(peer, unknown.origin))
            assertFalse(review.ownsOrigin(peer, different.origin))
            sql.execSQL("INSERT INTO sync_interface_revocations VALUES (?)", arrayOf(peer.toHex()))
            assertTrue(review.fenced(peer))
            assertTrue(runCatching { review.accept(peer, body(unknown, 4, stamp, activated = true), replica) }.isFailure)
            repo.saveSession(Session(start = 2_000_000, end = 2_060_000, activeSeconds = 60, volume = 31_000))
            assertEquals(2, repo.dao.allSessions().size)
        } finally {
            database.close()
        }
    }
}
