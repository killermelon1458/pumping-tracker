package app.pumping.sync.preview

import us.voidpoint.arqs.e2ee.RelationshipId
import kotlinx.coroutines.flow.Flow

internal const val DEFAULT_ARQS_RELAY = "https://arqs.voidpoint.us"
internal class UnconfirmedRelayRegistration : IllegalStateException()

internal enum class RelayDeletion { NONE, PENDING, CONFIRMED, DELETED }

internal interface PreviewRelayPort {
    fun deletion(): RelayDeletion = RelayDeletion.NONE
    fun hasRegistration(): Boolean = false
    suspend fun beginDeletion(origin: String) = Unit
    suspend fun confirmDeletion(origin: String): Boolean = false
    suspend fun finishDeletion(discardAttempts: suspend (java.util.UUID) -> Unit) = Unit
    suspend fun allowRegistrationAfterDeletion() = Unit
    suspend fun custodyCount(replica: SecurePreview, peer: RelationshipId): Int = 0

    val routeChanges: Flow<Unit>
    suspend fun enable(server: String, retryUnconfirmed: Boolean = false)
    suspend fun configuredOrigin(): String?
    suspend fun disable()
    fun enabled(): Boolean
    fun hasRoute(peer: RelationshipId): Boolean
    suspend fun confirmRelay(): Boolean = false
    /** Unauthenticated relay server health; needs no registration or pairing and proves nothing about a peer. */
    suspend fun checkServer(server: String): Boolean = false
    suspend fun sendConnectionTest(replica: SecurePreview, peer: RelationshipId, challenge: java.util.UUID): Boolean = false
    suspend fun queueRouteRevocation(peer: RelationshipId? = null) = Unit
    suspend fun retryRouteCleanup(peer: RelationshipId? = null, force: Boolean = false) = Unit
    suspend fun revokeRoute(peer: RelationshipId) {
        queueRouteRevocation(peer)
        retryRouteCleanup(force = true)
    }
    suspend fun removeTestIdentity() = Unit
    suspend fun invite(): RelayHint?
    suspend fun approve(peer: RelationshipId, hint: RelayHint?, responding: Boolean): RelayHint?
    suspend fun cycle(replica: SecurePreview, submitPending: Boolean = true, pollInbox: Boolean = true, checkProgress: Boolean = false): Boolean
}
