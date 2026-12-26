package app.pumping.data

import androidx.room.withTransaction
import app.pumping.sync.*
import org.json.JSONObject

/** What a person recognizes in a backup. One bag is one item, whatever happened to its milk. */
enum class ImportItem(val table: String) {
    PUMP("sessions"), FEED("feedings"), BAG("bags"), SAVED_PUMP("pump_profiles"), FORMULA("formula_profiles"),
    /** At most one. Shown only when the backup changes something about it. */
    JOURNEY("shared_journey")
}

/** Every item of one kind in the backup is counted exactly once. */
data class ImportCounts(
    val added: Int = 0,
    val here: Int = 0,
    /** The copy here differs. Shared history asks in a review; a Merge without one cannot be done. */
    val differs: Int = 0,
    val deleted: Int = 0,
) {
    val total get() = added + here + differs + deleted
}

/** Why an import opened a review, other than two versions of one record. */
enum class ImportQuestion { SAME_NUMBER, MAYBE_TWICE, STOCK, FROM_FILE }

/** What an import did, or would do: measured from the stored records before and after it, never estimated. */
data class ImportEffect(
    val counts: Map<ImportItem, ImportCounts>,
    /** Reviews that this import opened. */
    val reviews: Int,
    /** Items stored before and after, by kind. */
    val before: Map<ImportItem, Int>,
    val after: Map<ImportItem, Int>,
    /** Items here that an earlier review keeps out of the lists. */
    val held: Int = 0,
    /** Reviews by reason, without those about differing versions. */
    val questions: Map<ImportQuestion, Int> = emptyMap(),
    /** Items whose copy here differs, but whose difference was already decided in a review. Counted as already here. */
    val settled: Int = 0,
) {
    fun sum(part: (ImportCounts) -> Int) = counts.values.sumOf(part)
    val added get() = sum(ImportCounts::added)
}

/** Why a Merge without shared history is impossible. It would be all or nothing, so nothing is stored. */
data class MergeRefused(
    /** Items whose copy here is different. */
    val differs: Map<ImportItem, Int>,
    /** Names of saved pumps and formulas that another one here already uses. */
    val names: List<String> = emptyList(),
    /** Items here that were deleted on the device the backup comes from. */
    val deletedThere: Int = 0,
    /** Bag numbers that another bag here already uses (iPhone backups). */
    val numbers: List<Int> = emptyList(),
)

/** The complete preview of one file. [merge] is null when [refused] says why. */
data class ImportPreview(
    /** This device's history is shared with a paired device. */
    val shared: Boolean,
    val merge: ImportEffect?,
    val refused: MergeRefused?,
    /** Null while paired: Replace is not available then. */
    val replace: ImportEffect?,
    /** What approving restoration of deleted records does. Null when there is nothing to restore, or it is not possible. */
    val restore: ImportEffect?,
    val stamp: String?,
)

private class RolledBack : Exception()

private fun items(rows: Collection<SyncRow>): Map<ImportItem, Int> = ImportItem.entries.associateWith { i -> rows.count { it.table == i.table && it.value != null } }

/**
 * Measures [change], a real import. With [keep] false everything it stored is rolled back, so a preview is the import itself
 * and its numbers are the numbers the import gives.
 */
internal suspend fun Repository.measureImport(incoming: List<SyncRow>, keep: Boolean, change: suspend () -> Unit): ImportEffect {
    var effect: ImportEffect? = null
    try {
        db.withTransaction {
            val shared = sync.localState().linked
            val before = SyncRows.snapshot(db)
            val openBefore = db.syncDao().allConflicts().map { it.id }.toSet()
            val plan = if (shared) sync.planImport(incoming) else null
            change()
            val after = SyncRows.snapshot(db)
            val open = db.syncDao().allConflicts()
            val opened = open.filter { it.id !in openBefore }
            val questions = opened.mapNotNull(::question).groupingBy { it }.eachCount()
            // A pump differs when its intervals do, and a bag when its stock history does.
            val differing = plan?.competing.orEmpty().flatMap { unit -> unit.map(::itemOf) }.toSet()
            // The same difference is asked about once. Importing the file again must not promise another review.
            fun waiting(row: SyncRow) = JSONObject(row.value!!).get("id").toString().let { id -> open.any { id in it.data } }
            var held = 0; var settled = 0
            val counts = ImportItem.entries.associateWith { item ->
                var c = ImportCounts()
                for (row in incoming) if (row.table == item.table && row.value != null) c = when {
                    row.token in differing && !waiting(row) -> { settled++; c.copy(here = c.here + 1) }
                    row.token in differing -> c.copy(differs = c.differs + 1)
                    row.token in before && row.token in after -> c.copy(here = c.here + 1)
                    row.token in after -> c.copy(added = c.added + 1)
                    plan?.states?.get(row.token) == ImportState.HELD -> { held++; c.copy(here = c.here + 1) }
                    // Merged into another record here.
                    plan?.states?.get(row.token) == ImportState.SAME -> c.copy(here = c.here + 1)
                    else -> c.copy(deleted = c.deleted + 1)
                }
                c
            }
            effect = ImportEffect(counts, opened.size, items(before.values), items(after.values), held, questions, settled)
            if (!keep) throw RolledBack()
        }
    } catch (_: RolledBack) { /* only a preview */ }
    return requireNotNull(effect)
}

private fun question(c: SyncConflict): ImportQuestion? = when (c.kind) {
    "INVENTORY", "ALLOCATION" -> ImportQuestion.STOCK
    "SEMANTIC" -> if (JSONObject(c.data).optString("table") == "bags") ImportQuestion.SAME_NUMBER else ImportQuestion.MAYBE_TWICE
    else -> if (JSONObject(c.data).optString("reviewReason") in listOf("IMPORT", "RESTORE")) null else ImportQuestion.FROM_FILE
}

/** The item a row belongs to, as its token. */
private fun itemOf(row: SyncRow): String {
    // A removed row has no content. Its competing unit always contains the item itself.
    val j = row.value?.let(::JSONObject) ?: return row.token
    return when (row.table) {
        "session_phases" -> syncToken("sessions", j.getString("sessionId"))
        "movements" -> syncToken("bags", j.getString("bagId"))
        "feeding_withdrawals" -> syncToken("bags", j.getString("bagRecordId"))
        "legacy_records" -> if (j.getString("kind") == "pump") syncToken("sessions", j.getString("id")) else syncToken("bags", "legacy:bag:${j.getString("id")}")
        else -> row.token
    }
}

/** What does not fit, in the terms of the records themselves. */
internal suspend fun Repository.whyRefused(incoming: List<SyncRow>, sameNumber: Boolean): MergeRefused = db.withTransaction {
    val here = SyncRows.snapshot(db)
    val differing = planSharedImport(incoming, here, emptyMap(), emptySet(), emptySet(), emptySet()).competing.flatMap { u -> u.map(::itemOf) }.toSet()
    fun clashes(table: String, field: String): List<Any> {
        val used = here.values.filter { it.table == table }.associateBy { JSONObject(it.value!!).get(field).toString().lowercase() }
        return incoming.filter { it.table == table && it.value != null }.map { it to JSONObject(it.value!!).get(field) }
            .filter { (row, v) -> used[v.toString().lowercase()].let { it != null && it.token != row.token } }.map { it.second }
    }
    val deleted = incoming.filter { it.table == "deletions" }.map { JSONObject(it.value!!) }
        .count { j -> markerTable(j.getString("kind"))?.let { t -> ImportItem.entries.any { it.table == t } && syncToken(t, j.getString("id")) in here } == true }
    MergeRefused(ImportItem.entries.associateWith { i -> differing.count { it.startsWith("${i.table}/") } }.filterValues { it > 0 },
        clashes("pump_profiles", "nickname").map { it.toString() } + clashes("formula_profiles", "name").map { it.toString() }, deleted,
        if (sameNumber) clashes("bags", "number").map { (it as Number).toInt() }.sorted() else emptyList())
}

/**
 * The preview of a file for every choice the screen offers. [merge] and [replace] are the real imports; [parsed] is the
 * file's content read into an isolated store, which also proves that the file is valid.
 */
internal suspend fun Repository.previewImport(
    parsed: List<SyncRow>, merge: suspend (restoreDeleted: Boolean) -> Unit, replace: suspend () -> Unit, native: Boolean,
): ImportPreview {
    if (sync.localState().linked) {
        val effect = measureImport(parsed, keep = false) { merge(false) }
        val restore = if (!native || effect.sum(ImportCounts::deleted) == 0) null else measureImport(parsed, keep = false) { merge(true) }
        return ImportPreview(true, effect, null, null, restore?.takeIf { it.reviews > effect.reviews }, db.withTransaction { importPreview(parsed) }.reviewStamp)
    }
    val effect = try { measureImport(parsed, keep = false) { merge(false) } }
        // The importer refuses with these when the file is valid but does not fit the records here.
        catch (_: IllegalArgumentException) { null } catch (_: android.database.sqlite.SQLiteConstraintException) { null }
    return ImportPreview(false, effect, if (effect == null) whyRefused(parsed, sameNumber = !native) else null,
        measureImport(parsed, keep = false) { replace() }, null, null)
}
