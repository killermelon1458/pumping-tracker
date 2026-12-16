package app.pumping.sync.preview

import java.util.Locale
import java.util.UUID
import org.json.JSONObject

internal enum class RelayRegistration {
    NEVER, ENROLLING, ACTIVE, RETAINED, DENIED, UNREADABLE, DELETION_PENDING, DELETION_CONFIRMED, DELETED,
}

internal data class RelayRegistrationSummary(val origin: String?, val state: RelayRegistration)

internal enum class RelayServerChange {
    CHANGED, DESTINATION_UNREACHABLE, CLEANUP_REQUIRED, OLD_REGISTRATION_UNAVAILABLE, DESTINATION_CLEANUP_REQUIRED,
}

internal enum class RelayRepairStatus { IDLE, WAITING, RECONNECTED, EXPIRED, CLEANUP_PENDING, ROUTE_UNAVAILABLE }

/** A QR carries the same code a caregiver can enter by hand, with an additional server check. */
internal class RelayRepairCode(val origin: String, val code: String) {
    fun qr(): String = JSONObject().put("repair", 1).put("server", origin).put("code", code).toString()

    override fun toString() = "RelayRepairCode(<redacted>)"

    companion object {
        fun manual(raw: String): String = raw.trim().uppercase(Locale.ROOT).also {
            require(it.matches(Regex("[A-Z0-9-]{4,64}")))
        }

        fun decode(qr: String, selectedOrigin: String): RelayRepairCode {
            require(qr.length in 1..400)
            val value = JSONObject(qr)
            require(value.get("repair") == 1)
            val origin = relayOrigin(value.getString("server"))
            require(origin == selectedOrigin)
            return RelayRepairCode(origin, manual(value.getString("code")))
        }
    }
}

internal enum class RelayProofStep { HELLO, CHALLENGE, CONFIRM, FINISH }

internal data class RelayProofBinding(
    val origin: String,
    val link: UUID,
    val issuer: UUID,
    val redeemer: UUID,
    val attempt: UUID,
    val codeDigest: String,
) {
    init {
        require(issuer != redeemer && codeDigest.matches(Regex("[0-9a-f]{64}")))
    }

    fun json(): JSONObject = JSONObject().put("origin", origin).put("link", link.toString())
        .put("issuer", issuer.toString()).put("redeemer", redeemer.toString())
        .put("attempt", attempt.toString()).put("codeDigest", codeDigest)

    companion object {
        fun decode(json: JSONObject) = RelayProofBinding(
            relayOrigin(json.getString("origin")), UUID.fromString(json.getString("link")),
            UUID.fromString(json.getString("issuer")), UUID.fromString(json.getString("redeemer")),
            UUID.fromString(json.getString("attempt")), json.getString("codeDigest"),
        )
    }
}

internal data class RelayRepairProof(val step: RelayProofStep, val binding: RelayProofBinding, val challenge: UUID?) {
    init { require((step == RelayProofStep.HELLO) == (challenge == null)) }

    fun json(): JSONObject = JSONObject().put("type", TYPE).put("step", step.name)
        .put("binding", binding.json()).put("challenge", challenge?.toString() ?: JSONObject.NULL)

    fun fromEndpoint(): UUID = when (step) {
        RelayProofStep.HELLO, RelayProofStep.CONFIRM -> binding.redeemer
        RelayProofStep.CHALLENGE, RelayProofStep.FINISH -> binding.issuer
    }

    fun toEndpoint(): UUID = if (fromEndpoint() == binding.issuer) binding.redeemer else binding.issuer

    companion object {
        const val TYPE = "relay-repair-v1"

        fun decode(json: JSONObject): RelayRepairProof {
            require(json.getString("type") == TYPE)
            return RelayRepairProof(RelayProofStep.valueOf(json.getString("step")),
                RelayProofBinding.decode(json.getJSONObject("binding")),
                if (json.isNull("challenge")) null else UUID.fromString(json.getString("challenge")))
        }
    }
}
