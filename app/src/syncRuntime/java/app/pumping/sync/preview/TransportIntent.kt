package app.pumping.sync.preview

import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID
import org.json.JSONObject

internal enum class SyncTransport(val bit: Int) { IP(1), RELAY(2) }
internal const val TRACKING_TRANSPORTS = 3
internal const val TRANSPORT_INTENT = "transport-intent-v1"

internal data class IntentState(
    val revision: Long = 0,
    val enabled: Int = 0,
    val peerRevision: Long = 0,
    val peerSupported: Int = 0,
    val peerEnabled: Int = 0,
    val acknowledged: Long = 0,
) {
    fun withLocal(mask: Int): IntentState =
        if (revision > 0 && enabled == mask) this else copy(revision = revision + 1, enabled = mask)

    fun withPeer(signal: IntentSignal): IntentState {
        val newest = if (signal.revision > peerRevision) copy(
            peerRevision = signal.revision, peerEnabled = signal.enabled, peerSupported = signal.supported,
        ) else this
        return if (signal.ack in (acknowledged + 1)..revision) newest.copy(acknowledged = signal.ack) else newest
    }

    fun allows(transport: SyncTransport): Boolean =
        peerRevision == 0L || peerSupported and transport.bit == 0 || peerEnabled and transport.bit != 0

    val pending: Boolean get() = peerRevision > 0 && revision > acknowledged
}

internal data class IntentSignal(val revision: Long, val supported: Int, val enabled: Int, val ack: Long) {
    init {
        require(revision in 1..Long.MAX_VALUE / 2 && ack in 0..Long.MAX_VALUE / 2)
        require(supported > 0 && enabled >= 0 && enabled and supported == enabled)
    }

    fun json(dataset: String): JSONObject = JSONObject().put("v", 1).put("dataset", dataset)
        .put("revision", revision).put("supported", supported).put("enabled", enabled).put("ack", ack)

    companion object {
        fun read(value: JSONObject?, dataset: String): IntentSignal? = runCatching {
            if (value == null || value.optInt("v") != 1 || value.optString("dataset") != dataset) return null
            IntentSignal(value.getLong("revision"), value.getInt("supported"), value.getInt("enabled"), value.getLong("ack"))
        }.getOrNull()
    }
}

internal class TransportIntentStore(private val db: SupportSQLiteDatabase) {
    init {
        db.execSQL("""CREATE TABLE IF NOT EXISTS transport_intent (
            peer TEXT NOT NULL, dataset TEXT NOT NULL, revision INTEGER NOT NULL, enabled INTEGER NOT NULL,
            peerRevision INTEGER NOT NULL, peerSupported INTEGER NOT NULL, peerEnabled INTEGER NOT NULL,
            acknowledged INTEGER NOT NULL, PRIMARY KEY(peer,dataset))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS transport_intent_attempt (
            peer TEXT NOT NULL, dataset TEXT NOT NULL, token TEXT NOT NULL, packet TEXT NOT NULL,
            wire BLOB NOT NULL, sentAt INTEGER NOT NULL, PRIMARY KEY(peer,dataset))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS transport_deferred_receipt (
            peer TEXT NOT NULL, dataset TEXT NOT NULL, delivery TEXT NOT NULL, packet TEXT NOT NULL,
            wire BLOB NOT NULL, PRIMARY KEY(peer,dataset,delivery))""")
    }

    fun read(peer: String, dataset: String): IntentState =
        db.query("SELECT revision,enabled,peerRevision,peerSupported,peerEnabled,acknowledged FROM transport_intent WHERE peer=? AND dataset=?",
            arrayOf(peer, dataset)).use {
            if (!it.moveToFirst()) IntentState() else IntentState(it.getLong(0), it.getInt(1), it.getLong(2),
                it.getInt(3), it.getInt(4), it.getLong(5))
        }

    fun write(peer: String, dataset: String, state: IntentState) {
        db.execSQL("INSERT OR REPLACE INTO transport_intent VALUES (?,?,?,?,?,?,?,?)", arrayOf(peer, dataset,
            state.revision, state.enabled, state.peerRevision, state.peerSupported, state.peerEnabled, state.acknowledged))
    }

    data class Attempt(val packet: UUID, val wire: ByteArray, val sentAt: Long)

    fun outbound(peer: String, dataset: String, token: String): Attempt? =
        db.query("SELECT token,packet,wire,sentAt FROM transport_intent_attempt WHERE peer=? AND dataset=?",
            arrayOf(peer, dataset)).use {
            if (!it.moveToFirst() || it.getString(0) != token) null
            else Attempt(UUID.fromString(it.getString(1)), it.getBlob(2), it.getLong(3))
        }

    fun saveOutbound(peer: String, dataset: String, token: String, attempt: Attempt) {
        db.execSQL("INSERT OR REPLACE INTO transport_intent_attempt VALUES (?,?,?,?,?,?)",
            arrayOf<Any>(peer, dataset, token, attempt.packet.toString(), attempt.wire, attempt.sentAt))
    }

    fun defer(peer: String, dataset: String, delivery: UUID, wire: ByteArray) {
        db.execSQL("INSERT OR IGNORE INTO transport_deferred_receipt VALUES (?,?,?,?,?)",
            arrayOf<Any>(peer, dataset, delivery.toString(), UUID.randomUUID().toString(), wire))
    }

    fun deferred(peer: String, dataset: String): List<Pair<UUID, ByteArray>> =
        db.query("SELECT packet,wire FROM transport_deferred_receipt WHERE peer=? AND dataset=? ORDER BY rowid LIMIT 2",
            arrayOf(peer, dataset)).use {
            buildList { while (it.moveToNext()) add(UUID.fromString(it.getString(0)) to it.getBlob(1)) }
        }

    fun clearDeferred(peer: String, dataset: String, packet: UUID) {
        db.execSQL("DELETE FROM transport_deferred_receipt WHERE peer=? AND dataset=? AND packet=?",
            arrayOf(peer, dataset, packet.toString()))
    }
}

/** Owned by the main-thread activity lifecycle; listener/job wakes do not call enter. */
internal class ForegroundRelayActivation {
    private var active = false
    private var available = false

    fun enter() {
        if (!active) available = true
        active = true
    }

    fun leave() { active = false; available = false }

    fun consume(): Boolean {
        if (!active || !available) return false
        available = false
        return true
    }
}
