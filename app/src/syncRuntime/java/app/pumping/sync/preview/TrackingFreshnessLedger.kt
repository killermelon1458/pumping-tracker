package app.pumping.sync.preview

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Durable synchronization freshness for one relationship and dataset. Callers supply only authenticated evidence:
 *
 * - **Mutual**: a challenge-bound comparison in which the peer's current progress equalled the local applied progress.
 *   Each such comparison is stamped with the local clock, so continued agreement keeps freshness current even when
 *   no records change.
 * - **Coverage**: a peer's authenticated sender state ("my complete applied progress as of T", stamped by the peer).
 *   Once the local applied frontier covers that progress, the shared data is known current as of T. T is the peer's
 *   snapshot time, never the download time, so a relay packet created earlier but received later shows its real age.
 *
 * Sender-state times in the future of the local clock are rejected rather than trusted. Repeated, duplicated or
 * out-of-order states never move coverage backwards. A state whose changes are not all applied locally does not count.
 */
internal class TrackingFreshnessLedger(
    private val sql: () -> SupportSQLiteDatabase,
    private val clock: () -> Long = ::wallClock,
) {
    /** Records a peer sender state. Returns false when its time is not usable. Call inside the acceptance transaction. */
    fun stage(peer: String, dataset: String, at: Long, cut: String, summary: String): Boolean {
        if (at !in 1L..clock()) return false
        sql().execSQL("INSERT OR IGNORE INTO sync_interface_coverage VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any>(peer, dataset, cut, at, summary))
        // The same cut stated again later is newer evidence that nothing further existed on the peer.
        sql().execSQL("UPDATE sync_interface_coverage SET as_of=max(as_of, ?) WHERE peer=? AND dataset=? AND cut=?",
            arrayOf<Any>(at, peer, dataset, cut))
        sql().execSQL("""
            DELETE FROM sync_interface_coverage
            WHERE peer=? AND dataset=? AND cut NOT IN (
                SELECT cut FROM sync_interface_coverage WHERE peer=? AND dataset=? ORDER BY as_of DESC LIMIT 8
            )
        """.trimIndent(), arrayOf(peer, dataset, peer, dataset))
        return true
    }

    /**
     * Advances coverage to the newest staged sender state that the local applied frontier covers.
     * Returns the covered time, or null when no staged state is covered yet.
     */
    suspend fun advance(peer: String, dataset: String, covers: suspend (String) -> Boolean): Long? {
        val offers = sql().query(
            "SELECT as_of, summary FROM sync_interface_coverage WHERE peer=? AND dataset=? ORDER BY as_of DESC",
            arrayOf(peer, dataset),
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1)) } }
        val now = clock()
        val covered = offers.firstOrNull { (at, summary) -> at <= now && covers(summary) }?.first ?: return null
        recordCoverage(peer, dataset, covered)
        return covered
    }

    /** The time of the newest staged sender state, covered or not. */
    fun newest(peer: String, dataset: String): Long? =
        sql().query("SELECT max(as_of) FROM sync_interface_coverage WHERE peer=? AND dataset=?", arrayOf(peer, dataset))
            .use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

    fun recordMutual(peer: String, dataset: String) {
        ensure(peer, dataset)
        sql().execSQL("UPDATE sync_interface_status SET mutual=? WHERE peer=? AND dataset=?", arrayOf<Any>(clock(), peer, dataset))
    }

    fun recordCoverage(peer: String, dataset: String, at: Long) {
        val now = clock()
        if (at !in 1L..now) return
        ensure(peer, dataset)
        // A value left in the future by a local clock change is replaced; otherwise coverage never regresses.
        sql().execSQL("""
            UPDATE sync_interface_status SET covered = CASE WHEN covered > ? THEN ? ELSE max(covered, ?) END
            WHERE peer=? AND dataset=?
        """.trimIndent(), arrayOf<Any>(now, at, at, peer, dataset))
    }

    /** Persisted (mutual, covered); values not in the past of the local clock are withheld. */
    fun load(peer: String, dataset: String): Pair<Long?, Long?> {
        val now = clock()
        return sql().query("SELECT mutual, covered FROM sync_interface_status WHERE peer=? AND dataset=?", arrayOf(peer, dataset))
            .use { row ->
                if (!row.moveToFirst()) null to null
                else row.getLong(0).takeIf { it in 1..now } to row.getLong(1).takeIf { it in 1..now }
            }
    }

    private fun ensure(peer: String, dataset: String) =
        sql().execSQL("INSERT OR IGNORE INTO sync_interface_status VALUES (?, ?, 0, 0)", arrayOf(peer, dataset))

    companion object {
        fun installTables(database: SupportSQLiteDatabase) {
            database.execSQL("CREATE TABLE IF NOT EXISTS sync_interface_coverage (peer TEXT NOT NULL, dataset TEXT NOT NULL, cut TEXT NOT NULL, as_of INTEGER NOT NULL, summary TEXT NOT NULL, PRIMARY KEY(peer,dataset,cut))")
            database.execSQL("CREATE TABLE IF NOT EXISTS sync_interface_status (peer TEXT NOT NULL, dataset TEXT NOT NULL, mutual INTEGER NOT NULL, covered INTEGER NOT NULL, PRIMARY KEY(peer,dataset))")
        }
    }
}
