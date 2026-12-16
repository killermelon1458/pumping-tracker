package app.pumping.sync.preview

import android.content.SharedPreferences
import java.util.UUID
import us.voidpoint.arqs.IdentityDeleteResult

/** Serialized by the runtime. The protected identity is retained until durable server confirmation. */
internal class RelayDeletionState(private val preferences: SharedPreferences) {
    val status: RelayDeletion
        get() = when (preferences.getString("deletion", null)) {
            null -> RelayDeletion.NONE
            "confirmed" -> RelayDeletion.CONFIRMED
            "deleted" -> RelayDeletion.DELETED
            else -> RelayDeletion.PENDING
        }

    fun begin(origin: String, node: UUID, endpoint: UUID) {
        check(status == RelayDeletion.NONE)
        check(preferences.edit().putString("deletion", "pending").putString("deletionOrigin", origin)
            .putString("deletionNode", node.toString()).putString("deletionEndpoint", endpoint.toString())
            .putBoolean("enabled", false).commit())
    }

    suspend fun confirm(
        origin: String, node: UUID, endpoint: UUID,
        delete: suspend () -> IdentityDeleteResult,
    ): Boolean {
        check(status == RelayDeletion.PENDING)
        require(preferences.getString("deletionOrigin", null) == origin &&
            preferences.getString("deletionNode", null) == node.toString() &&
            preferences.getString("deletionEndpoint", null) == endpoint.toString())
        // Reassert the durable fence before each attempt. A failed SharedPreferences commit can
        // have changed only the in-memory values.
        check(preferences.edit().putString("deletion", "pending").commit())
        val result = delete()
        if (!result.deleted || result.nodeId != node) return false
        if (!preferences.edit().putString("deletion", "confirmed").commit()) {
            // Leave the credential intact if storing the result failed.
            preferences.edit().putString("deletion", "pending").apply()
            error("Could not persist relay deletion confirmation")
        }
        return true
    }

    suspend fun finish(discard: suspend (UUID) -> Unit) {
        check(status == RelayDeletion.CONFIRMED)
        discard(UUID.fromString(requireNotNull(preferences.getString("deletionEndpoint", null))))
        val origin = requireNotNull(preferences.getString("deletionOrigin", null))
        // One slot owns only this registration. Retain the fence and the non-secret origin for the inventory.
        check(preferences.edit().clear().putString("deletion", "deleted").putString("catalogOrigin", origin).commit())
    }

    fun allowRegistration() {
        check(status == RelayDeletion.DELETED)
        check(preferences.edit().remove("deletion").commit())
    }
}
