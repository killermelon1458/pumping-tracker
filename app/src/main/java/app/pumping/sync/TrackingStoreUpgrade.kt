package app.pumping.sync

import app.pumping.data.Repository

/** Recovers business rows from the temporary 1.6.13-dev store without adopting its peer or credentials. */
internal const val INTERFACE_RECOVERY_EVENT = "c25a8dbd-ff1e-49c9-9d46-bfcf9980cdd2"

internal suspend fun recoverTrackingStore(target: Repository, source: Repository) {
    if (target.db.syncDao().importEvent(INTERFACE_RECOVERY_EVENT) != null) return
    val rows = source.syncBusinessSnapshot()
    val snapshot = SyncRows.snapshot(source.db).values.associateByTo(linkedMapOf(), SyncRow::token)
    for (index in 0 until rows.length()) {
        val row = SyncRow.from(rows.getJSONObject(index))
        snapshot[row.token] = row
    }
    val fingerprint = syncHash(snapshot.values.sortedBy(SyncRow::token).joinToString("\n") { stableJson(it.json()) })
    val event = SyncImportEvent(INTERFACE_RECOVERY_EVENT, "tracking-store-upgrade", 1, fingerprint,
        System.currentTimeMillis(), false)
    target.sync.acceptImport(event, snapshot.values.toList(), restoreDeleted = true, preserveCompeting = true)
}
