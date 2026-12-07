package app.pumping.sync

import app.pumping.data.Repository
import java.util.UUID

/** Recovers business rows from the temporary 1.6.13-dev store without adopting its peer or credentials. */
internal suspend fun interfaceRecoveryEventId(target: Repository): String {
    val replica = target.sync.localState().replica
    return UUID.nameUUIDFromBytes("pumping/tracking-store-upgrade/1/$replica".encodeToByteArray()).toString()
}

internal suspend fun recoverTrackingStore(target: Repository, source: Repository) {
    val eventId = interfaceRecoveryEventId(target)
    if (target.db.syncDao().importEvent(eventId) != null) return
    val rows = source.syncBusinessSnapshot()
    val snapshot = SyncRows.snapshot(source.db).values.associateByTo(linkedMapOf(), SyncRow::token)
    for (index in 0 until rows.length()) {
        val row = SyncRow.from(rows.getJSONObject(index))
        snapshot[row.token] = row
    }
    val fingerprint = syncHash(snapshot.values.sortedBy(SyncRow::token).joinToString("\n") { stableJson(it.json()) })
    val event = SyncImportEvent(eventId, "tracking-store-upgrade", 1, fingerprint,
        System.currentTimeMillis(), false)
    target.sync.acceptImport(event, snapshot.values.toList(), restoreDeleted = true, preserveCompeting = true)
}
