package app.pumping.sync.preview

import android.content.SharedPreferences
import java.util.UUID
import org.json.JSONObject
import us.voidpoint.arqs.Link

/** A single resumable attempt. Codes are held only long enough to show/enter them. */
internal data class RelayRepairSession(
    val peer: String,
    val expires: Long,
    val digest: String,
    val issuedFrom: Long = 0,
    val issuedUntil: Long = 0,
    val outgoing: RelayRepairProof? = null,
    val sealed: String? = null,
    val promote: Boolean = false,
    val sent: Boolean = false,
) {
    fun expects(incoming: RelayRepairProof): Boolean {
        val sent = outgoing
        return when (sent?.step) {
            null -> incoming.step == RelayProofStep.HELLO && incoming.binding.codeDigest == digest
            RelayProofStep.HELLO -> incoming.step == RelayProofStep.CHALLENGE && incoming.binding == sent.binding
            RelayProofStep.CHALLENGE -> incoming.step == RelayProofStep.CONFIRM &&
                incoming.binding == sent.binding && incoming.challenge == sent.challenge
            RelayProofStep.CONFIRM -> incoming.step == RelayProofStep.FINISH &&
                incoming.binding == sent.binding && incoming.challenge == sent.challenge
            RelayProofStep.FINISH -> false
        }
    }

    fun matchesIssuedLink(binding: RelayProofBinding, link: Link): Boolean =
        link.linkId == binding.link && link.endpointAId == binding.issuer && link.endpointBId == binding.redeemer &&
            link.status == "active" && link.mode == "bidirectional" &&
            link.createdAt.toEpochMilli() in issuedFrom..issuedUntil

    fun advance(incoming: RelayRepairProof, challenge: () -> UUID = UUID::randomUUID): RelayRepairSession {
        require(expects(incoming))
        if (incoming.step == RelayProofStep.FINISH) return copy(promote = true)
        val response = when (incoming.step) {
            RelayProofStep.HELLO -> RelayRepairProof(RelayProofStep.CHALLENGE, incoming.binding, challenge())
            RelayProofStep.CHALLENGE -> incoming.copy(step = RelayProofStep.CONFIRM)
            RelayProofStep.CONFIRM -> incoming.copy(step = RelayProofStep.FINISH)
            RelayProofStep.FINISH -> error("Finished")
        }
        return copy(outgoing = response, sealed = null, sent = false)
    }

    fun encode(): String = JSONObject().put("peer", peer).put("expires", expires).put("digest", digest)
        .put("issuedFrom", issuedFrom).put("issuedUntil", issuedUntil).put("outgoing", outgoing?.json())
        .put("sealed", sealed).put("promote", promote).put("sent", sent).toString()

    companion object {
        fun decode(text: String): RelayRepairSession = JSONObject(text).let {
            RelayRepairSession(it.getString("peer"), it.getLong("expires"), it.getString("digest"),
                it.getLong("issuedFrom"), it.getLong("issuedUntil"),
                it.optJSONObject("outgoing")?.let(RelayRepairProof::decode),
                it.optString("sealed").takeIf(String::isNotEmpty), it.getBoolean("promote"), it.optBoolean("sent"))
        }
    }
}

internal class RelayRepairStore(private val preferences: SharedPreferences) {
    val attempt get() = preferences.getString("repair-session", null)?.let(RelayRepairSession::decode)
    val cleanup get() = preferences.getString("repair-cleanup", null)?.let(UUID::fromString)
    val expired get() = preferences.getBoolean("repair-expired", false)

    fun save(attempt: RelayRepairSession) {
        check(preferences.edit().putString("repair-session", attempt.encode()).remove("repair-expired").commit())
    }

    fun cancel(expired: Boolean) {
        val link = attempt?.outgoing?.binding?.link
        val edit = preferences.edit().remove("repair-session").putBoolean("repair-expired", expired)
        if (link != null) {
            check(cleanup == null || cleanup == link)
            edit.putString("repair-cleanup", link.toString())
        }
        check(edit.commit())
    }

    fun clearCleanup() {
        check(preferences.edit().remove("repair-cleanup").commit())
    }

    /** Pin and remove provisional state in one durable write. */
    fun promote(editor: SharedPreferences.Editor) {
        check(editor.remove("repair-session").remove("repair-expired").commit())
    }
}
