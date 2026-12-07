package app.pumping.sync

import org.json.JSONArray
import org.json.JSONObject

/** An initial history review carries stable keys and fingerprints, never record contents. */
internal data class JoinManifest(
    val dataset: String,
    val origin: String,
    val position: Long,
    val entries: Map<String, String>,
) {
    val stamp: String get() = syncHash(stableJson(json()))

    fun json() = JSONObject()
        .put("dataset", dataset)
        .put("origin", origin)
        .put("position", position)
        .put("entries", JSONObject(entries))

    fun compare(peer: JoinManifest): JoinCounts {
        val comparisons = peer.entries.map { (key, digest) -> entries[key] to digest }
        return JoinCounts(entries.size, comparisons.count { it.first == null },
            comparisons.count { it.first == it.second },
            comparisons.count { it.first != null && it.first != it.second },
            peer.entries.keys.count { it.startsWith("deletions/") })
    }

    companion object {
        private const val MAX_ENTRIES = 512

        fun from(local: SyncLocal, rows: Collection<SyncRow>): JoinManifest {
            require(rows.size <= MAX_ENTRIES) { "This history is too large for the initial test build" }
            val encoded = stableJson(JSONArray(rows.map(SyncRow::json)))
            require(encoded.encodeToByteArray().size <= 96 * 1024) {
                "This history is too large for the initial test build"
            }
            val entries = rows.associate { row ->
                row.token to syncHash(requireNotNull(row.value))
            }
            return read(JoinManifest(local.dataset, "${local.replica}/${local.epoch}", local.sequence, entries).json())
        }

        fun read(body: JSONObject): JoinManifest {
            val dataset = body.getString("dataset")
            val origin = body.getString("origin")
            val position = body.getLong("position")
            require(dataset.length in 1..96 && origin.length in 1..96 && position >= 0)
            val entries = body.getJSONObject("entries")
            require(entries.length() <= MAX_ENTRIES)
            val hashes = entries.keys().asSequence().associateWith { key ->
                require(key.length <= 512 && '/' in key)
                val table = key.substringBefore('/')
                require(table in SyncRows.tables)
                SyncRows.clauses(table, key.substringAfter('/'))
                entries.getString(key).also { digest ->
                    require(digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' })
                }
            }
            return JoinManifest(dataset, origin, position, hashes)
        }
    }
}

internal data class JoinCounts(
    val existingRows: Int,
    val newRows: Int,
    val identicalRows: Int,
    val differingRows: Int,
    val peerDeletionMarkers: Int,
)

/** Either device computes the same token. A change on either side invalidates approval. */
internal fun mergeApprovalStamp(relationship: String, local: JoinManifest, peer: JoinManifest): String {
    require(local.origin != peer.origin)
    val ordered = listOf(local.stamp, peer.stamp).sorted()
    return syncHash("pumping-join-v1:merge:all-tracking:$relationship:${ordered[0]}:${ordered[1]}")
}
