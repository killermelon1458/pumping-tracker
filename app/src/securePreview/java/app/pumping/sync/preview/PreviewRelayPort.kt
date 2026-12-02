package app.pumping.sync.preview

import us.voidpoint.arqs.e2ee.RelationshipId

internal interface PreviewRelayPort {
    suspend fun enable(server: String)
    suspend fun disable()
    fun enabled(): Boolean
    suspend fun invite(): RelayHint?
    suspend fun approve(peer: RelationshipId, hint: RelayHint?, responding: Boolean): RelayHint?
    suspend fun cycle(replica: SecurePreview, submitPending: Boolean = true, pollInbox: Boolean = true): Boolean
}
