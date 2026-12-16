package app.pumping.sync.preview

import android.content.Context
import app.pumping.observability.ObservationEvent
import app.pumping.sync.syncHash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val routePreference = Regex("synthetic-arqs-route-(track[a-f0-9]{11})\\.xml(?:\\.bak)?")
private val identityFile = Regex("synthetic-arqs-identity-(track[a-f0-9]{11})\\.bin(?:\\.bak)?")

internal fun trackingRelaySlot(origin: String) = "track" + syncHash(origin).take(11)

internal suspend fun scanRelayInventory(
    context: Context, observe: (ObservationEvent) -> Unit,
): List<RelayRegistrationSummary> = withContext(Dispatchers.IO) {
    val preferences = File(context.applicationInfo.dataDir, "shared_prefs").list().orEmpty()
    val vaults = context.noBackupFilesDir.list().orEmpty()
    val slots = (preferences.mapNotNull { routePreference.matchEntire(it)?.groupValues?.get(1) } +
        vaults.mapNotNull { identityFile.matchEntire(it)?.groupValues?.get(1) }).distinct()
    slots.mapNotNull { slot ->
        val relay = previewRelay(context, observe, slot) ?: return@mapNotNull null
        try {
            val state = relay.registration()
            if (state == RelayRegistration.NEVER) return@mapNotNull null
            val origin = requireNotNull(relay.configuredOrigin()).let(::relayOrigin)
            require(trackingRelaySlot(origin) == slot)
            RelayRegistrationSummary(origin, state)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            RelayRegistrationSummary(null, RelayRegistration.UNREADABLE)
        }
    }.sortedBy { it.origin.orEmpty() }
}
