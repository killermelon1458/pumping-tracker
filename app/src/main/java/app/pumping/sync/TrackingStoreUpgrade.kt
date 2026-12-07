package app.pumping.sync

import app.pumping.data.Repository
import androidx.room.withTransaction
import java.util.UUID

/** Recovers business rows from the temporary 1.6.13-dev store without adopting its peer or credentials. */
internal suspend fun interfaceRecoveryEventId(target: Repository): String {
    val replica = target.sync.localState().replica
    return UUID.nameUUIDFromBytes("pumping/tracking-store-upgrade/1/$replica".encodeToByteArray()).toString()
}

private fun hasLocalRecoveryMarker(target: Repository): Boolean {
    val sql = target.db.openHelper.writableDatabase
    sql.execSQL("CREATE TABLE IF NOT EXISTS tracking_store_migrations (name TEXT PRIMARY KEY NOT NULL)")
    return sql.query("SELECT 1 FROM tracking_store_migrations WHERE name='interface-v14'").use { it.moveToFirst() }
}

internal suspend fun trackingStoreRecoveryComplete(target: Repository): Boolean = target.db.withTransaction {
    if (hasLocalRecoveryMarker(target)) return@withTransaction true
    if (target.db.syncDao().importEvent(interfaceRecoveryEventId(target)) == null) return@withTransaction false
    markRecoveredLocally(target)
    true
}

private fun markRecoveredLocally(target: Repository) {
    target.db.openHelper.writableDatabase.execSQL(
        "INSERT OR IGNORE INTO tracking_store_migrations VALUES ('interface-v14')")
}

internal suspend fun recoverTrackingStore(target: Repository, source: Repository) = target.db.withTransaction {
    if (trackingStoreRecoveryComplete(target)) return@withTransaction
    val eventId = interfaceRecoveryEventId(target)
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
    markRecoveredLocally(target)
}
