package app.pumping.sync.preview

import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.data.Repository
import app.pumping.sync.JoinCounts
import app.pumping.sync.JoinManifest
import app.pumping.sync.mergeApprovalStamp
import app.pumping.sync.SyncGroup
import app.pumping.sync.syncHash
import org.json.JSONObject
import us.voidpoint.arqs.e2ee.RelationshipId
import java.util.UUID

internal enum class JoinChoice { MERGE, REPLACE, SHARE }

internal data class TrackingMergePreview(
    val stamp: String, val counts: JoinCounts, val approved: Boolean, val requestedReplacement: Boolean,
    val choice: JoinChoice,
)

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

    fun fenced(peer: RelationshipId): Boolean = sql.query(
        """
        SELECT 1 FROM tracking_identity_recovery WHERE id=1
        UNION ALL SELECT 1 FROM sync_interface_revocations WHERE peer=?
        """.trimIndent(), arrayOf(peer.toHex()),
    ).use { it.moveToFirst() }

    private fun choice(peer: RelationshipId): JoinChoice = sql.query(
        "SELECT choice FROM tracking_join_choice WHERE peer=?", arrayOf(peer.toHex()),
    ).use { if (it.moveToFirst()) JoinChoice.valueOf(it.getString(0)) else JoinChoice.MERGE }

    private fun remoteChoice(offer: JSONObject) = JoinChoice.valueOf(offer.optString("choice", JoinChoice.MERGE.name))

    private fun reviewStamp(peer: RelationshipId, own: JoinManifest, other: JoinManifest, action: JoinChoice): String =
        when (action) {
            JoinChoice.MERGE -> mergeApprovalStamp(peer.toHex(), own, other)
            JoinChoice.REPLACE -> replacementStamp(peer, other, own)
            JoinChoice.SHARE -> replacementStamp(peer, own, other)
        }

    private fun replacementStamp(peer: RelationshipId, source: JoinManifest, recipient: JoinManifest): String {
        require(source.origin.substringBefore('/') != recipient.origin.substringBefore('/'))
        return syncHash("pumping-join-v1:replace:all-tracking:${peer.toHex()}:${source.stamp}:${recipient.stamp}")
    }

    private fun compatible(own: JoinChoice, other: JoinChoice) = when (own) {
        JoinChoice.MERGE -> other == JoinChoice.MERGE
        JoinChoice.REPLACE -> other == JoinChoice.SHARE
        JoinChoice.SHARE -> other == JoinChoice.REPLACE
    }

    private fun dataset(peer: RelationshipId, action: JoinChoice, stamp: String): String =
        UUID.nameUUIDFromBytes((if (action == JoinChoice.MERGE) "pumping-sync-v1:${peer.toHex()}"
            else "pumping-sync-v1:replace:$stamp").encodeToByteArray()).toString()

    fun peerReady(peer: RelationshipId): Boolean {
        val approved = approval(peer) ?: return false
        val frozen = approved.frozen ?: return false
        val remote = remote(peer) ?: return false
        val action = choice(peer)
        val manifest = JoinManifest.read(remote.getJSONObject("manifest"))
        val matching = reviewStamp(peer, frozen, manifest, action)
        return compatible(action, remoteChoice(remote)) && remote.getBoolean("activated") &&
            remote.optString("approval") == matching && approved.stamp == matching
    }

    data class Replacement(val stamp: String, val dataset: String, val digest: String,
        val recipient: JoinManifest, val source: JoinManifest)

    suspend fun replacement(peer: RelationshipId): Replacement? {
        if (fenced(peer)) return null
        val current = approval(peer) ?: return null
        if (current.frozen != null || choice(peer) != JoinChoice.REPLACE) return null
        val remote = remote(peer) ?: return null
        if (remoteChoice(remote) != JoinChoice.SHARE || !remote.getBoolean("activated")) return null
        val recipient = local(peer)
        val source = JoinManifest.read(remote.getJSONObject("manifest"))
        val stamp = reviewStamp(peer, recipient, source, JoinChoice.REPLACE)
        if (stamp != current.stamp || remote.optString("approval") != stamp) return null
        val root = remote.optString("root").takeIf { it.length == 64 && it.all { ch -> ch in "0123456789abcdef" } } ?: return null
        return Replacement(stamp, dataset(peer, JoinChoice.REPLACE, stamp), root, recipient, source)
    }

    suspend fun applyReplacement(peer: RelationshipId, group: SyncGroup) = room.withTransaction {
        val replacement = requireNotNull(replacement(peer))
        require(group.digest == replacement.digest)
        repository.sync.installReviewedReplacement(group, replacement.dataset, replacement.recipient, replacement.source)
        saveApproval(peer, LocalApproval(replacement.stamp, replacement.recipient))
        grant(peer, replacement.dataset, replacement.source)
    }

    private fun pinnedManifest(peer: RelationshipId): JoinManifest? {
        val pin = sql.query("SELECT manifest FROM tracking_peer_manifest WHERE peer=?", arrayOf(peer.toHex())).use {
            if (it.moveToFirst()) JoinManifest.read(JSONObject(it.getString(0))) else null
        }
        if (pin != null) return pin
        // Upgrade existing Merge pairs only when the stored manifest matches the actual approval.
        val approved = approval(peer) ?: return null
        val own = approved.frozen ?: return null
        val incoming = remote(peer)?.getJSONObject("manifest")?.let(JoinManifest::read) ?: return null
        if (own.origin.substringBefore('/') == incoming.origin.substringBefore('/')) return null
        return incoming.takeIf { reviewStamp(peer, own, it, choice(peer)) == approved.stamp }
    }

    fun ownsOrigin(peer: RelationshipId, origin: String): Boolean {
        val manifest = pinnedManifest(peer) ?: return false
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
        val remote = requireNotNull(remote(peer))
        val choice = choice(peer)
        val stamp = mergeApprovalStamp(peer.toHex(), existing, incoming)
        val approved = approval(peer)?.stamp == reviewStamp(peer, existing, incoming, choice)
        TrackingMergePreview(stamp, existing.compare(incoming), approved,
            requestedReplacement = remoteChoice(remote) == JoinChoice.REPLACE, choice = choice)
    }

    suspend fun approve(peer: RelationshipId, stamp: String, action: JoinChoice = JoinChoice.MERGE,
        saveRecovery: (suspend (String) -> Unit)? = null,
    ) = room.withTransaction {
        val existing = local(peer)
        val peerOffer = requireNotNull(remote(peer))
        val other = JoinManifest.read(peerOffer.getJSONObject("manifest"))
        require(approval(peer)?.frozen == null && mergeApprovalStamp(peer.toHex(), existing, other) == stamp) {
            "The history changed. Review the new preview."
        }
        require(action != JoinChoice.SHARE || remoteChoice(peerOffer) == JoinChoice.REPLACE)
        val approved = reviewStamp(peer, existing, other, action)
        if (action == JoinChoice.REPLACE) {
            requireNotNull(saveRecovery)(approved)
            require(local(peer) == existing) { "The history changed while making the recovery backup." }
        }
        if (action == JoinChoice.SHARE) TrackingCheckpointTransfer.encode(repository.sync.checkpointCandidate())
        TrackingCheckpointTransfer(sql).clear(peer.toHex())
        sql.execSQL("INSERT OR REPLACE INTO tracking_join_choice VALUES (?, ?)", arrayOf(peer.toHex(), action.name))
        saveApproval(peer, LocalApproval(approved, null))
    }

    /** Must be called inside the replay acceptance transaction, before reporting custody. */
    fun accept(peer: RelationshipId, body: JSONObject, localReplica: String): Boolean {
        require(!fenced(peer)) { "Pairing authorization was revoked" }
        val manifest = JoinManifest.read(body.getJSONObject("manifest"))
        require(manifest.origin.substringBefore('/') != localReplica) { "The peer cannot claim this device's replica" }
        if (approval(peer)?.frozen != null) {
            val pinned = requireNotNull(pinnedManifest(peer)) { "The approved peer history is unavailable" }
            require(manifest == pinned) { "The approved peer history cannot change after activation" }
            pin(peer, pinned)
        }
        val remoteApproval = if (body.isNull("approval")) null else body.getString("approval").also {
            require(it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' })
        }
        val choice = remoteChoice(body)
        val root = if (body.isNull("root")) null else body.getString("root").also {
            require(choice == JoinChoice.SHARE && body.getBoolean("activated") && it.length == 64 &&
                it.all { ch -> ch in "0123456789abcdef" })
        }
        val revision = body.getLong("revision")
        require(revision > 0)
        // A delayed relay offer cannot invalidate a newer offer received over IP.
        val previous = remote(peer)
        if (previous != null && previous.getLong("revision") >= revision) return false
        if (previous?.getBoolean("activated") == true && approval(peer)?.frozen != null) {
            require(body.getBoolean("activated") && remoteChoice(previous) == choice &&
                previous.optString("approval") == body.optString("approval") &&
                (if (previous.isNull("root")) null else previous.getString("root")) == root) { "The peer already activated this history" }
        }
        val offer = JSONObject().put("manifest", manifest.json())
            .put("approval", remoteApproval ?: JSONObject.NULL).put("revision", revision)
            .put("activated", body.getBoolean("activated"))
            .put("choice", choice.name).put("root", root ?: JSONObject.NULL)
        sql.execSQL("INSERT OR REPLACE INTO sync_interface_offers VALUES (?, ?)",
            arrayOf(peer.toHex(), offer.toString()))
        return previous == null || previous.getBoolean("activated") != offer.getBoolean("activated") ||
            previous.optString("approval") != offer.optString("approval") || remoteChoice(previous) != choice ||
            previous.optString("root") != offer.optString("root") ||
            JoinManifest.read(previous.getJSONObject("manifest")) != manifest
    }

    suspend fun offer(peer: RelationshipId, type: String, challenge: String): JSONObject = room.withTransaction {
        val manifest = local(peer)
        val incoming = remote(peer)?.getJSONObject("manifest")?.let(JoinManifest::read)
        val action = choice(peer)
        val approved = approval(peer)?.stamp?.takeIf {
            incoming != null && reviewStamp(peer, manifest, incoming, action) == it
        }
        val activated = approval(peer)?.frozen != null && approved != null
        val root = if (activated && action == JoinChoice.SHARE) repository.sync.progress().checkpoint else null
        sql.execSQL("INSERT OR IGNORE INTO sync_interface_revision VALUES (?, 0)", arrayOf(peer.toHex()))
        sql.execSQL("UPDATE sync_interface_revision SET revision=revision+1 WHERE peer=?", arrayOf(peer.toHex()))
        val revision = sql.query("SELECT revision FROM sync_interface_revision WHERE peer=?", arrayOf(peer.toHex()))
            .use { check(it.moveToFirst()); it.getLong(0) }
        JSONObject().put("type", type).put("challenge", challenge).put("manifest", manifest.json())
            .put("approval", approved ?: JSONObject.NULL).put("revision", revision)
            .put("activated", activated).put("choice", action.name).put("root", root ?: JSONObject.NULL)
    }

    suspend fun commitApproved(peer: RelationshipId) = room.withTransaction {
        if (fenced(peer)) return@withTransaction
        val confirmed = approval(peer) ?: return@withTransaction
        if (confirmed.frozen != null) return@withTransaction
        val remote = remote(peer) ?: return@withTransaction
        val existing = local(peer)
        val incoming = JoinManifest.read(remote.getJSONObject("manifest"))
        val action = choice(peer)
        if (action == JoinChoice.REPLACE || !compatible(action, remoteChoice(remote))) return@withTransaction
        val stamp = reviewStamp(peer, existing, incoming, action)
        if (remote.optString("approval") != stamp || confirmed.stamp != stamp) return@withTransaction
        val dataset = dataset(peer, action, stamp)
        when (action) {
            JoinChoice.MERGE -> repository.sync.adoptReviewedMerge(dataset, existing.stamp)
            JoinChoice.SHARE -> TrackingCheckpointTransfer.encode(repository.sync.startReviewedReplacement(dataset, existing))
            JoinChoice.REPLACE -> error("The recipient must install the authenticated checkpoint")
        }
        saveApproval(peer, LocalApproval(stamp, existing))
        grant(peer, dataset, incoming)
    }

    private fun pin(peer: RelationshipId, manifest: JoinManifest) =
        sql.execSQL("INSERT OR IGNORE INTO tracking_peer_manifest VALUES (?, ?)", arrayOf(peer.toHex(), manifest.json().toString()))

    private fun grant(peer: RelationshipId, dataset: String, manifest: JoinManifest) {
        pin(peer, manifest)
        sql.execSQL("INSERT INTO sync_interface_grants VALUES (?, ?)", arrayOf(peer.toHex(), dataset))
    }

    suspend fun forget(peer: RelationshipId) = room.withTransaction {
        for (table in listOf("grants", "approvals", "offers", "revision", "status", "coverage")) {
            sql.execSQL("DELETE FROM sync_interface_$table WHERE peer=?", arrayOf(peer.toHex()))
        }
        sql.execSQL("DELETE FROM tracking_peer_manifest WHERE peer=?", arrayOf(peer.toHex()))
        sql.execSQL("DELETE FROM tracking_join_choice WHERE peer=?", arrayOf(peer.toHex()))
        TrackingCheckpointTransfer(sql).clear(peer.toHex())
        if (repository.sync.localState().linked) repository.sync.separateDataset(preserveReviews = true)
    }
    companion object {
        fun installTables(database: SupportSQLiteDatabase) {
            database.execSQL("CREATE TABLE IF NOT EXISTS tracking_identity_recovery (id INTEGER PRIMARY KEY NOT NULL)")
            database.execSQL("CREATE TABLE IF NOT EXISTS sync_interface_revocations (peer TEXT NOT NULL PRIMARY KEY)")
            database.execSQL("CREATE TABLE IF NOT EXISTS tracking_peer_manifest (peer TEXT PRIMARY KEY NOT NULL, manifest TEXT NOT NULL)")
            database.execSQL("CREATE TABLE IF NOT EXISTS tracking_join_choice (peer TEXT PRIMARY KEY NOT NULL, choice TEXT NOT NULL)")
            database.execSQL("CREATE TABLE IF NOT EXISTS sync_interface_grants (peer TEXT NOT NULL PRIMARY KEY, dataset TEXT NOT NULL)")
            database.execSQL("CREATE TABLE IF NOT EXISTS sync_interface_approvals (peer TEXT NOT NULL PRIMARY KEY, stamp TEXT NOT NULL, manifest TEXT)")
            database.execSQL("CREATE TABLE IF NOT EXISTS sync_interface_offers (peer TEXT NOT NULL PRIMARY KEY, offer TEXT NOT NULL)")
            database.execSQL("CREATE TABLE IF NOT EXISTS sync_interface_revision (peer TEXT NOT NULL PRIMARY KEY, revision INTEGER NOT NULL)")
        }
    }

}
