package app.pumping.sync

import org.json.JSONObject

/** An initial history review carries stable keys and fingerprints, never record contents. */
internal data class JoinManifest(
    val dataset: String,
    val origin: String,
    val position: Long,
    val entries: Map<String, String>,
    val summary: JoinSummary? = null,
) {
    val stamp: String get() = syncHash(stableJson(json()))

    fun json() = JSONObject()
        .put("dataset", dataset)
        .put("origin", origin)
        .put("position", position)
        .put("entries", JSONObject(entries))
        .apply { summary?.let { put("summary", it.json()) } }

    fun matches(rows: Collection<SyncRow>): Boolean {
        val current = rows.associate { it.token to syncHash(requireNotNull(it.value)) }
        return if (summary == null) entries == current else
            summary == JoinSummary(rows.size, rows.count { it.table == "deletions" },
                syncHash(stableJson(JSONObject(current))))
    }

    fun compare(peer: JoinManifest): JoinCounts {
        if (summary != null || peer.summary != null) return JoinCounts(
            summary?.rows ?: entries.size, 0, 0, 0,
            peer.summary?.deletions ?: peer.entries.keys.count { it.startsWith("deletions/") },
            comparisonAvailable = false, peerRows = peer.summary?.rows ?: peer.entries.size,
        )
        val comparisons = peer.entries.map { (key, digest) -> entries[key] to digest }
        return JoinCounts(entries.size, comparisons.count { it.first == null },
            comparisons.count { it.first == it.second },
            comparisons.count { it.first != null && it.first != it.second },
            peer.entries.keys.count { it.startsWith("deletions/") })
    }

    companion object {
        private const val MAX_ENTRIES = 512
        private const val MAX_TRACKING_ROWS = 100_000

        fun from(local: SyncLocal, rows: Collection<SyncRow>): JoinManifest {
            require(rows.size <= MAX_TRACKING_ROWS) { "This history exceeds the synchronization review limit" }
            val entries = rows.associate { row -> row.token to syncHash(requireNotNull(row.value)) }
            val manifest = JoinManifest(local.dataset, "${local.replica}/${local.epoch}", local.sequence, entries)
            if (rows.size <= MAX_ENTRIES && manifest.json().toString().encodeToByteArray().size <= 80 * 1024) {
                return read(manifest.json())
            }
            return manifest.copy(entries = emptyMap(),
                summary = JoinSummary(rows.size, rows.count { it.table == "deletions" },
                    syncHash(stableJson(JSONObject(entries)))))
        }

        fun read(body: JSONObject): JoinManifest {
            val dataset = body.getString("dataset")
            val origin = body.getString("origin")
            val position = body.getLong("position")
            require(dataset.length in 1..96 && origin.length in 1..MAX_ORIGIN_LENGTH && position >= 0)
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
            val summary = body.optJSONObject("summary")?.let { compact ->
                require(hashes.isEmpty())
                val rows = compact.getInt("rows")
                val deletions = compact.getInt("deletions")
                val digest = compact.getString("digest")
                require(rows in 1..MAX_TRACKING_ROWS && deletions in 0..rows)
                require(digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' })
                JoinSummary(rows, deletions, digest)
            }
            return JoinManifest(dataset, origin, position, hashes, summary)
        }
    }
}

internal data class JoinSummary(val rows: Int, val deletions: Int, val digest: String) {
    fun json() = JSONObject().put("rows", rows).put("deletions", deletions).put("digest", digest)
}

internal data class JoinCounts(
    val existingRows: Int,
    val newRows: Int,
    val identicalRows: Int,
    val differingRows: Int,
    val peerDeletionMarkers: Int,
    val comparisonAvailable: Boolean = true,
    val peerRows: Int? = null,
)

/** Either device computes the same token. A change on either side invalidates approval. */
internal fun mergeApprovalStamp(relationship: String, local: JoinManifest, peer: JoinManifest): String {
    require(local.origin.substringBefore('/') != peer.origin.substringBefore('/'))
    val ordered = listOf(local.stamp, peer.stamp).sorted()
    return syncHash("pumping-join-v1:merge:all-tracking:$relationship:${ordered[0]}:${ordered[1]}")
}
