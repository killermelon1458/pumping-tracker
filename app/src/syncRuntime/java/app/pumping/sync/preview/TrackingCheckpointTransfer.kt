package app.pumping.sync.preview

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.data.PumpDatabase
import app.pumping.sync.SyncGroup
import java.nio.charset.CharacterCodingException
import org.json.JSONException
import org.json.JSONObject
import java.util.Base64

internal data class CheckpointRequest(val dataset: String, val digest: String, val part: Int) {
    init {
        require(dataset.length in 1..96 && digest.length == 64 && digest.all { it in "0123456789abcdef" })
        require(part in 0 until TrackingCheckpointTransfer.MAX_PARTS)
    }

    fun json(): JSONObject = JSONObject().put("dataset", dataset).put("digest", digest).put("part", part)

    companion object {
        fun read(body: JSONObject) = CheckpointRequest(body.getString("dataset"), body.getString("digest"), body.getInt("part"))
    }
}

internal class RejectedCheckpoint(cause: Exception) : Exception(cause)

/** Rows hold one incomplete transfer per approved peer, independently of relay packet lifetimes. */
internal class TrackingCheckpointTransfer(private val sql: SupportSQLiteDatabase) {
    fun start(peer: String, dataset: String, digest: String) {
        CheckpointRequest(dataset, digest, 0)
        if (sql.query("SELECT 1 FROM tracking_checkpoint_rejections WHERE peer=? AND dataset=? AND digest=?",
                arrayOf(peer, dataset, digest)).use { it.moveToFirst() }) return
        val current = active(peer)
        if (current?.dataset == dataset && current.digest == digest) return
        clear(peer)
        sql.execSQL("INSERT INTO tracking_checkpoint_transfer VALUES (?, ?, ?, 0)", arrayOf(peer, dataset, digest))
    }

    fun active(peer: String): CheckpointRequest? = sql.query(
        "SELECT dataset, digest FROM tracking_checkpoint_transfer WHERE peer=?",
        arrayOf(peer),
    ).use { if (it.moveToFirst()) CheckpointRequest(it.getString(0), it.getString(1), 0) else null }

    fun next(peer: String): CheckpointRequest? {
        val active = active(peer) ?: return null
        val next = sql.query(
            "SELECT count(*) FROM tracking_checkpoint_parts WHERE peer=?",
            arrayOf(peer),
        ).use { check(it.moveToFirst()); it.getInt(0) }
        val total = size(peer)
        val pages = if (total == 0) MAX_PARTS else (total + PART_BYTES - 1) / PART_BYTES
        return if (next < pages) active.copy(part = next) else null
    }

    fun put(peer: String, expected: CheckpointRequest, body: JSONObject) {
        val page = CheckpointRequest.read(body)
        require(expected == page && active(peer) == page.copy(part = 0))
        val total = body.getInt("size")
        require(total in 1..MAX_BYTES)
        val offset = page.part * PART_BYTES
        require(offset < total)
        val length = minOf(PART_BYTES, total - offset)
        val encoded = body.getString("data")
        require(encoded.length == 4 * ((length + 2) / 3))
        val bytes = Base64.getDecoder().decode(encoded)
        require(bytes.size == length)
        val existingSize = size(peer)
        require(existingSize == 0 || existingSize == total)
        val old = sql.query("SELECT data FROM tracking_checkpoint_parts WHERE peer=? AND part=?",
            arrayOf<Any>(peer, page.part)).use { if (it.moveToFirst()) it.getBlob(0) else null }
        if (old != null) {
            require(old.contentEquals(bytes))
            return
        }
        require(next(peer) == page)
        sql.execSQL("INSERT INTO tracking_checkpoint_parts VALUES (?, ?, ?)", arrayOf<Any>(peer, page.part, bytes))
        sql.execSQL("UPDATE tracking_checkpoint_transfer SET size=? WHERE peer=?", arrayOf<Any>(total, peer))
    }

    fun complete(peer: String): SyncGroup? {
        val request = active(peer) ?: return null
        val size = size(peer)
        if (size == 0) return null
        val count = (size + PART_BYTES - 1) / PART_BYTES
        val present = sql.query("SELECT count(*) FROM tracking_checkpoint_parts WHERE peer=?",
            arrayOf(peer)).use { check(it.moveToFirst()); it.getInt(0) }
        if (present != count) return null
        val bytes = ByteArray(size)
        sql.query("SELECT part, data FROM tracking_checkpoint_parts WHERE peer=? ORDER BY part", arrayOf(peer)).use {
            for (part in 0 until count) {
                require(it.moveToNext() && it.getInt(0) == part)
                val offset = part * PART_BYTES
                val data = it.getBlob(1)
                require(data.size == minOf(PART_BYTES, size - offset))
                data.copyInto(bytes, offset)
            }
        }
        val payload = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
        val group = SyncGroup(payload.getString("id"), request.dataset, "checkpoint", 0L,
            payload.getString("context"), payload.getString("payload"), request.digest, "checkpoint")
        return group
    }

    /** Exit the failed transaction before dropping deterministic failures. Storage errors may retry. */
    suspend fun installWhenComplete(
        room: PumpDatabase, peer: String, eligible: suspend () -> Boolean,
        install: suspend (SyncGroup) -> Unit,
    ): Boolean {
        var attempted: CheckpointRequest? = null
        try {
            return room.withTransaction {
                attempted = active(peer) ?: return@withTransaction false
                if (!eligible()) return@withTransaction false
                val checkpoint = complete(peer) ?: return@withTransaction false
                install(checkpoint)
                clear(peer)
                allowRetry(peer)
                true
            }
        } catch (failure: Exception) {
            if (failure !is IllegalArgumentException && failure !is JSONException &&
                failure !is CharacterCodingException && failure !is SQLiteConstraintException) throw failure
            val expected = attempted ?: throw failure
            room.withTransaction { reject(peer, expected) }
            throw RejectedCheckpoint(failure)
        }
    }

    fun clear(peer: String) {
        sql.execSQL("DELETE FROM tracking_checkpoint_parts WHERE peer=?", arrayOf(peer))
        sql.execSQL("DELETE FROM tracking_checkpoint_transfer WHERE peer=?", arrayOf(peer))
    }

    fun reject(peer: String, expected: CheckpointRequest): Boolean {
        if (active(peer) != expected.copy(part = 0)) return false
        clear(peer)
        sql.execSQL("INSERT OR REPLACE INTO tracking_checkpoint_rejections VALUES (?, ?, ?)",
            arrayOf(peer, expected.dataset, expected.digest))
        return true
    }

    fun hasRejected(peer: String): Boolean = sql.query(
        "SELECT 1 FROM tracking_checkpoint_rejections WHERE peer=?", arrayOf(peer),
    ).use { it.moveToFirst() }

    fun allowRetry(peer: String) {
        sql.execSQL("DELETE FROM tracking_checkpoint_rejections WHERE peer=?", arrayOf(peer))
    }

    private fun size(peer: String) = sql.query("SELECT size FROM tracking_checkpoint_transfer WHERE peer=?",
        arrayOf(peer)).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    companion object {
        const val PART_BYTES = 24 * 1024
        const val MAX_BYTES = 16 * 1024 * 1024
        const val MAX_PARTS = (MAX_BYTES + PART_BYTES - 1) / PART_BYTES

        fun installTables(sql: SupportSQLiteDatabase) {
            sql.execSQL("CREATE TABLE IF NOT EXISTS tracking_checkpoint_transfer (peer TEXT PRIMARY KEY NOT NULL, dataset TEXT NOT NULL, digest TEXT NOT NULL, size INTEGER NOT NULL)")
            sql.execSQL("CREATE TABLE IF NOT EXISTS tracking_checkpoint_parts (peer TEXT NOT NULL, part INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY(peer,part))")
            sql.execSQL("CREATE TABLE IF NOT EXISTS tracking_checkpoint_rejections (peer TEXT PRIMARY KEY NOT NULL, dataset TEXT NOT NULL, digest TEXT NOT NULL)")
        }

        fun encode(checkpoint: SyncGroup): ByteArray = JSONObject().put("id", checkpoint.id)
            .put("context", checkpoint.context).put("payload", checkpoint.payload)
            .toString().encodeToByteArray().also { require(it.size in 1..MAX_BYTES) { "The checkpoint exceeds the transfer limit." } }

        fun page(request: CheckpointRequest, encoded: ByteArray): JSONObject {
            val offset = request.part * PART_BYTES
            require(offset < encoded.size)
            val end = minOf(offset + PART_BYTES, encoded.size)
            return request.json().put("size", encoded.size)
                .put("data", Base64.getEncoder().encodeToString(encoded.copyOfRange(offset, end)))
        }
    }
}
