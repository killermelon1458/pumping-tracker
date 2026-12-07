package app.pumping.sync.preview

import androidx.room.withTransaction
import app.pumping.data.Repository
import app.pumping.sync.JoinCounts
import app.pumping.sync.JoinManifest
import app.pumping.sync.mergeApprovalStamp
import org.json.JSONObject
import us.voidpoint.arqs.e2ee.RelationshipId
import java.util.UUID

internal data class TrackingMergePreview(val stamp: String, val counts: JoinCounts, val approved: Boolean)

/**
 * Initial authorization is separate from cryptographic pairing. Authenticated metadata is
 * persisted by the E2EE acceptance transaction. This store never applies a peer's record.
 */
internal class TrackingMergeReview(private val repository: Repository) {
    private val room get() = repository.db
    private val sql get() = room.openHelper.writableDatabase

    private data class LocalApproval(val stamp: String, val frozen: JoinManifest?)

    private fun approval(peer: RelationshipId): LocalApproval? = sql.query(
        "SELECT stamp, manifest FROM sync_interface_approvals WHERE peer=?", arrayOf(peer.toHex()),
    ).use {
        if (it.moveToFirst()) LocalApproval(it.getString(0),
            if (it.isNull(1)) null else JoinManifest.read(JSONObject(it.getString(1)))) else null
    }

    private suspend fun local(peer: RelationshipId) =
        approval(peer)?.frozen ?: repository.sync.joinManifest()

    private fun remote(peer: RelationshipId): JSONObject? = sql.query(
        "SELECT offer FROM sync_interface_offers WHERE peer=?", arrayOf(peer.toHex()),
    ).use { if (it.moveToFirst()) JSONObject(it.getString(0)) else null }

    fun peerReady(peer: RelationshipId): Boolean {
        val approved = approval(peer) ?: return false
        val frozen = approved.frozen ?: return false
        val remote = remote(peer) ?: return false
        val manifest = JoinManifest.read(remote.getJSONObject("manifest"))
        val matching = mergeApprovalStamp(peer.toHex(), frozen, manifest)
        return remote.getBoolean("activated") && remote.optString("approval") == matching && approved.stamp == matching
    }

    fun ownsOrigin(peer: RelationshipId, origin: String): Boolean {
        val manifest = remote(peer)?.getJSONObject("manifest")?.let(JoinManifest::read) ?: return false
        val replica = manifest.origin.substringBefore('/')
        val suffix = origin.removePrefix("$replica/")
        if (suffix == origin) return false
        return suffix.matches(Regex("[a-f0-9-]{36}(/import/[a-f0-9-]{36})?"))
    }

    private fun saveApproval(peer: RelationshipId, approval: LocalApproval) {
        sql.execSQL("INSERT OR REPLACE INTO sync_interface_approvals VALUES (?, ?, ?)",
            arrayOf(peer.toHex(), approval.stamp, approval.frozen?.json()?.toString()))
    }

    suspend fun preview(peer: RelationshipId): TrackingMergePreview? = room.withTransaction {
        val incoming = remote(peer)?.getJSONObject("manifest")?.let(JoinManifest::read) ?: return@withTransaction null
        val existing = local(peer)
        val stamp = mergeApprovalStamp(peer.toHex(), existing, incoming)
        TrackingMergePreview(stamp, existing.compare(incoming), approval(peer)?.stamp == stamp)
    }

    suspend fun approve(peer: RelationshipId, stamp: String) = room.withTransaction {
        require(preview(peer)?.stamp == stamp) { "The history changed. Review the new preview." }
        saveApproval(peer, LocalApproval(stamp, approval(peer)?.frozen))
    }

    /** Must be called inside the replay acceptance transaction, before reporting custody. */
    fun accept(peer: RelationshipId, body: JSONObject): Boolean {
        val manifest = JoinManifest.read(body.getJSONObject("manifest"))
        val remoteApproval = if (body.isNull("approval")) null else body.getString("approval").also {
            require(it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' })
        }
        val revision = body.getLong("revision")
        require(revision > 0)
        // A delayed relay offer cannot invalidate a newer offer received over IP.
        val previous = remote(peer)
        if (previous != null && previous.getLong("revision") >= revision) return false
        val offer = JSONObject().put("manifest", manifest.json())
            .put("approval", remoteApproval ?: JSONObject.NULL).put("revision", revision)
            .put("activated", body.getBoolean("activated"))
        sql.execSQL("INSERT OR REPLACE INTO sync_interface_offers VALUES (?, ?)",
            arrayOf(peer.toHex(), offer.toString()))
        return previous == null || previous.getBoolean("activated") != offer.getBoolean("activated") ||
            previous.optString("approval") != offer.optString("approval") ||
            JoinManifest.read(previous.getJSONObject("manifest")) != manifest
    }

    suspend fun offer(peer: RelationshipId, type: String, challenge: String): JSONObject = room.withTransaction {
        val manifest = local(peer)
        val incoming = remote(peer)?.getJSONObject("manifest")?.let(JoinManifest::read)
        val approved = approval(peer)?.stamp?.takeIf {
            incoming != null && mergeApprovalStamp(peer.toHex(), manifest, incoming) == it
        }
        sql.execSQL("INSERT OR IGNORE INTO sync_interface_revision VALUES (?, 0)", arrayOf(peer.toHex()))
        sql.execSQL("UPDATE sync_interface_revision SET revision=revision+1 WHERE peer=?", arrayOf(peer.toHex()))
        val revision = sql.query("SELECT revision FROM sync_interface_revision WHERE peer=?", arrayOf(peer.toHex()))
            .use { check(it.moveToFirst()); it.getLong(0) }
        JSONObject().put("type", type).put("challenge", challenge).put("manifest", manifest.json())
            .put("approval", approved ?: JSONObject.NULL).put("revision", revision)
            .put("activated", approval(peer)?.frozen != null && approved != null)
    }

    suspend fun commitApproved(peer: RelationshipId) = room.withTransaction {
        val confirmed = approval(peer) ?: return@withTransaction
        if (confirmed.frozen != null) return@withTransaction
        val remote = remote(peer) ?: return@withTransaction
        val existing = local(peer)
        val incoming = JoinManifest.read(remote.getJSONObject("manifest"))
        val stamp = mergeApprovalStamp(peer.toHex(), existing, incoming)
        if (remote.optString("approval") != stamp || confirmed.stamp != stamp) return@withTransaction
        val dataset = UUID.nameUUIDFromBytes("pumping-sync-v1:${peer.toHex()}".encodeToByteArray()).toString()
        repository.sync.adoptReviewedMerge(dataset, existing.stamp)
        saveApproval(peer, LocalApproval(stamp, existing))
        sql.execSQL("INSERT INTO sync_interface_grants VALUES (?, ?)", arrayOf(peer.toHex(), dataset))
    }

    suspend fun forget(peer: RelationshipId) = room.withTransaction {
        for (table in listOf("grants", "approvals", "offers", "revision", "status", "coverage")) {
            sql.execSQL("DELETE FROM sync_interface_$table WHERE peer=?", arrayOf(peer.toHex()))
        }
        if (repository.sync.localState().linked) repository.sync.separateDataset(preserveReviews = true)
    }
}
