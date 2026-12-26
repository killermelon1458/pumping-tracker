package app.pumping.sync

import app.pumping.data.DeletedRecords
import app.pumping.data.DeletionMarker
import app.pumping.data.LegacyRecord
import org.json.JSONObject

/** What a Merge import into shared history does with one incoming record. */
internal enum class ImportState {
    /** Not here yet: added. */
    NEW,
    /** The same record is here, or a later state of it that the import must not undo. */
    SAME,
    /** Differs from the version here: that version stays in use, and the backup's waits in a review. */
    REVIEW,
    /** Deleted here: stays deleted unless the owner approves restoring it. */
    DELETED,
    /** Here, but not shown until an open review is decided. */
    HELD,
}

/**
 * The complete effect of merging a backup into shared history, worked out before anything is stored. The preview and the
 * import both use it, so the numbers shown are the numbers applied.
 *
 * Imported records are independent of each other. Each becomes a journal group of its own (with the rows that only make sense
 * together), and each competing record gets a review of its own. A later disagreement about one record therefore cannot hide
 * another, and accepting one backup version changes nothing else (followup 22).
 */
internal class SharedImport(
    val states: Map<String, ImportState>,
    /** New rows, in the order a peer can apply them: parents first. */
    val groups: List<List<SyncRow>>,
    /** Backup versions waiting for a decision, one list per record. */
    val competing: List<List<SyncRow>>,
    /** Versions that restoring deleted records would bring back, with their links to records that stayed. */
    val restorable: List<SyncRow>,
    /** Undecided reviews in the backup about records this device already has. They are left out. */
    val skippedReviews: Int,
) {
    val added: List<SyncRow> get() = groups.flatten()
}

internal val recordSyncTables = setOf("pump_profiles", "formula_profiles", "sessions", "session_phases", "bags", "movements",
    "feedings", "feeding_withdrawals", "legacy_records", "shared_journey", "sync_corrections")
private const val BOOKKEEPING_CHUNK = 200

internal fun syncToken(table: String, id: String) = "$table/${SyncRows.key(table, id)}"
private fun SyncRow.data() = JSONObject(requireNotNull(value))
private fun JSONObject.text(name: String): String? = if (isNull(name)) null else getString(name)
private fun SyncRow.with(change: JSONObject.() -> Unit) = copy(value = stableJson(data().apply(change)))

internal fun semanticValue(row: SyncRow): String? =
    row.value?.let { stableJson(JSONObject(it).apply { listOf("created", "updated", "revision").forEach(::remove) }) }

/** Parent links that must exist in the store, as (field, parent table). */
private val links = mapOf(
    "sessions" to listOf("pumpProfileId" to "pump_profiles"),
    "bags" to listOf("sourceSession" to "sessions"),
    "movements" to listOf("bagId" to "bags"),
    "feedings" to listOf("formulaProfileId" to "formula_profiles"),
    "feeding_withdrawals" to listOf("feedingId" to "feedings", "bagId" to "bags", "movementId" to "movements", "reversalMovementId" to "movements"),
    "session_phases" to listOf("sessionId" to "sessions"),
)
/** Links a record keeps living without, as when their parent is deleted in the app. */
private val optionalLinks = setOf("bags", "feedings", "feeding_withdrawals", "sessions")

internal fun syncReferences(row: SyncRow): List<String> {
    val j = row.data()
    return links[row.table].orEmpty().mapNotNull { (field, table) -> j.text(field)?.let { syncToken(table, it) } }
}

/** [row] after its [gone] parents were deleted, exactly as deleting them here leaves it; null when it goes with them. */
internal fun withoutDeletedParents(row: SyncRow, gone: (String) -> Boolean): SyncRow? {
    if (row.table == "legacy_records") {
        val projection = JSONObject(row.data().getString("projection"))
        val source = projection.opt("sourceSession") as? String ?: return row
        if (!gone(syncToken("sessions", source))) return row
        return row.with { put("projection", projection.put("sourceSession", JSONObject.NULL).toString()) }
    }
    val j = row.data()
    val lost = links[row.table].orEmpty().filter { (field, table) -> j.text(field)?.let { gone(syncToken(table, it)) } == true }
    val bagGone = row.table == "feeding_withdrawals" && gone(syncToken("bags", j.getString("bagRecordId")))
    if (lost.isEmpty() && !bagGone) return row
    if (row.table !in optionalLinks) return null
    return row.with {
        lost.forEach { (field, _) -> put(field, JSONObject.NULL) }
        if (bagGone) listOf("bagId", "movementId", "reversalMovementId").forEach { put(it, JSONObject.NULL) }
    }
}

/** Rows that describe one thing to a person and are only valid together. */
private fun unitOf(row: SyncRow): String {
    val j = row.data()
    return when (row.table) {
        "session_phases" -> syncToken("sessions", j.getString("sessionId"))
        "movements" -> syncToken("bags", j.getString("bagId"))
        // A returned stock use is valid only together with its movements, so it travels with the bag.
        "feeding_withdrawals" -> syncToken("bags", j.getString("bagRecordId"))
        "legacy_records" -> if (j.getString("kind") == "pump") syncToken("sessions", j.getString("id")) else syncToken("bags", "legacy:bag:${j.getString("id")}")
        else -> row.token
    }
}

private class Union {
    private val parent = mutableMapOf<String, String>()
    fun find(x: String): String { var r = x; while (true) { val p = parent[r] ?: return r; if (p == r) return r; r = p } }
    fun join(a: String, b: String) { val x = find(a); val y = find(b); if (x != y) parent[x] = y }
}

private fun units(rows: List<SyncRow>, movements: Map<String, SyncRow>): List<List<SyncRow>> {
    val union = Union()
    // A correction moves stock between two bags.
    rows.filter { it.table == "sync_corrections" }.forEach { row ->
        val j = row.data()
        listOf("originalMovement", "correctionMovement", "replacementMovement").mapNotNull { j.text(it) }
            .mapNotNull { movements[syncToken("movements", it)] }.forEach { union.join(row.token, unitOf(it)) }
    }
    return rows.groupBy { union.find(unitOf(it)) }.values.toList()
}

/**
 * @param current every row stored here, by token.
 * @param held rows that only held journal groups contain, by token: every version of them.
 * @param undecided records that are shown in one of several versions until their review is decided.
 * @param open reviews waiting here, and [decided] ones.
 */
internal fun planSharedImport(
    incoming: List<SyncRow>, current: Map<String, SyncRow>, held: Map<String, List<SyncRow>>,
    undecided: Set<String>, open: Set<String>, decided: Set<String>, reviveLinks: Boolean = false,
): SharedImport {
    val states = mutableMapOf<String, ImportState>()
    val markers = current.values.filter { it.table == "deletions" }.map { it.data().let { j -> DeletionMarker(j.getString("kind"), j.getString("id")) } }
    val deletedHere = DeletedRecords(markers)
    val markedTokens = markers.mapNotNull { m -> markerTable(m.kind)?.let { syncToken(it, m.id) } }.toSet()
    fun deleted(token: String) = token in markedTokens && token !in current
    val survivors = current.values.filter { it.table == "sync_aliases" }.map { it.data() }
        .associate { syncToken(it.getString("tableName"), it.getString("oldId")) to it.getString("survivorId") }
    // Two records merged here are one: the backup's links to the merged one mean the one that was kept.
    fun survivor(table: String, id: String): String {
        var end = id; val seen = mutableSetOf<String>()
        while (seen.add(end)) end = survivors[syncToken(table, end)] ?: return end
        return id
    }
    val records = incoming.filter { it.table in recordSyncTables && it.value != null }.map { row ->
        if (survivors.isEmpty()) return@map row
        val j = row.data()
        val moved = links[row.table].orEmpty().mapNotNull { (field, table) -> j.text(field)?.let { old -> survivor(table, old).takeIf { it != old }?.let { field to it } } }
        if (moved.isEmpty()) row else row.with { moved.forEach { (field, id) -> put(field, id) } }
    }
    val byToken = records.associateBy { it.token }

    // Deleted here, or part of something deleted here.
    val dropped = mutableSetOf<String>()
    val adjusted = linkedMapOf<String, SyncRow>()
    for (row in records) {
        val j = row.data()
        val gone = deleted(row.token) || row.table == "legacy_records" && deletedHere.record(LegacyRecord(j.getString("kind"), j.getString("id"), "{}", "{}", ""))
        val kept = if (gone) null else withoutDeletedParents(row, ::deleted)
        if (kept == null) dropped += row.token else adjusted[row.token] = kept
    }
    dropped.forEach { states[it] = if (it in current || it in survivors) ImportState.SAME else ImportState.DELETED }

    // Compare with what is here. A pump and its intervals are one record; so are their two forms in an iPhone backup.
    val competing = linkedMapOf<String, SyncRow>()
    fun review(row: SyncRow) { competing[row.token] = row }
    val phasesHere = current.values.filter { it.table == "session_phases" }.groupBy(::unitOf)
    val phasesIn = adjusted.values.filter { it.table == "session_phases" }.groupBy(::unitOf)
    for (row in adjusted.values) {
        if (row.table == "session_phases") continue
        val here = current[row.token]
        states[row.token] = when {
            row.token in undecided -> if (sameRecord(here!!, row) || held[row.token].orEmpty().any { semanticValue(it) == semanticValue(row) }) ImportState.SAME else ImportState.HELD
            here != null -> if (row.table == "sync_corrections" || sameRecord(here, row) || held[row.token].orEmpty().any { semanticValue(it) == semanticValue(row) }) ImportState.SAME
                else ImportState.REVIEW.also { review(row) }
            row.token in held -> ImportState.HELD
            else -> ImportState.NEW
        }
        if (row.table != "sessions") continue
        val ours = phasesHere[row.token].orEmpty(); val theirs = phasesIn[row.token].orEmpty()
        val state = states.getValue(row.token)
        if (here != null && ours.map(::semanticValue).toSet() != theirs.map(::semanticValue).toSet()) {
            if (state == ImportState.SAME && held.keys.any { it in theirs.map(SyncRow::token) }) theirs.forEach { states[it.token] = ImportState.HELD }
            else {
                states[row.token] = ImportState.REVIEW; review(row)
                theirs.forEach { states[it.token] = ImportState.REVIEW; review(it) }
                (ours.map { it.token } - theirs.map { it.token }.toSet()).forEach { competing[it] = current.getValue(it).copy(value = null) }
            }
        } else theirs.forEach { states[it.token] = if (state == ImportState.REVIEW) ImportState.SAME else state }
    }
    // A new row that only makes sense with a competing one waits with it: the credit of a returned stock use, for example.
    for (row in adjusted.values) if (states[row.token] == ImportState.NEW) {
        val needs = when (row.table) {
            "movements" -> adjusted.values.filter { w -> w.table == "feeding_withdrawals" && w.data().text("reversalMovementId") == row.data().getString("id") }
            else -> emptyList()
        }
        if (needs.any { states[it.token] == ImportState.REVIEW }) { states[row.token] = ImportState.REVIEW; review(row) }
    }

    val fresh = adjusted.values.filter { states[it.token] == ImportState.NEW }
    val order = listOf("pump_profiles", "formula_profiles", "shared_journey", "sessions", "feedings", "bags", "movements", "feeding_withdrawals", "session_phases", "legacy_records", "sync_corrections")
    val movements = (current.values + adjusted.values).filter { it.table == "movements" }.associateBy { it.token }
    val recordGroups = units(fresh, movements).map { unit -> unit.sortedBy { it.token } }
        .sortedBy { unit -> unit.minOf { order.indexOf(it.table) } }

    // Everything else is the application's own bookkeeping. The copy here always stands; it is never a question for a person.
    val live = current.keys + fresh.map { it.token } + held.keys
    fun other(table: String) = incoming.filter { it.table == table && it.value != null && it.token !in current }
    val newMarkers = other("deletions").filter { row ->
        val j = row.data(); val id = j.getString("id")
        when (j.getString("kind")) {
            "legacy-stash" -> syncToken("bags", "legacy:bag:$id") !in live && "legacy_records/${SyncRows.key("legacy_records", JSONObject().put("kind", "stash").put("id", id))}" !in live
            "session-allocation" -> syncToken("sessions", id) !in current
            else -> markerTable(j.getString("kind"))?.let { syncToken(it, id) !in live } == true
        }
    }
    val aliases = mutableMapOf<Pair<String, String>, String>()
    current.values.filter { it.table == "sync_aliases" }.forEach { it.data().let { j -> aliases[j.getString("tableName") to j.getString("oldId")] = j.getString("survivorId") } }
    val newAliases = other("sync_aliases").filter { row ->
        val j = row.data(); val table = j.getString("tableName"); val old = j.getString("oldId")
        var end: String? = j.getString("survivorId"); val seen = mutableSetOf(old)
        while (end != null && seen.add(end)) end = aliases[table to end]
        (end == null && syncToken(table, old) !in live).also { if (it) aliases[table to old] = j.getString("survivorId") }
    }
    // Which journal groups a decision set aside concerns the history it was made in, never this one.
    val newDecisions = other("sync_decisions").filter { it.data().getString("id") !in open }.map { it.with { put("suppressed", "[]") } }
    val reviews = other("sync_reviews").map { it to conflictFromJson(JSONObject(it.data().getString("snapshot"))) }
        // Possible duplicates and stock problems are found again from the records themselves.
        .filter { (_, c) -> c.kind in setOf("STRUCTURAL", "DELETE_EDIT", "RESOLUTION") && c.id !in decided }
    val (newReviews, skipped) = reviews.partition { (_, c) ->
        reviewRecords(c).none { t -> deleted(t) || t in held || current[t]?.let { here -> byToken[t]?.let { !sameRecord(here, it) } ?: true } == true }
    }
    val bookkeeping = (newMarkers + newAliases).sortedBy { it.token }.chunked(BOOKKEEPING_CHUNK) + newDecisions.map { listOf(it) } + newReviews.map { listOf(it.first) }

    val restorable = if (!reviveLinks) emptyList() else restorableRows(records, dropped.filter { states[it] == ImportState.DELETED }, adjusted, current, states)
    return SharedImport(states, recordGroups + bookkeeping, units(competing.values.filter { it.value != null }, movements).map { unit ->
        val sessions = unit.map { it.token }.toSet()
        unit + competing.values.filter { it.value == null && current[it.token]?.let(::unitOf) in sessions }
    }, restorable, skipped.size)
}

/** Records a stored review compares. */
internal fun reviewRecords(c: SyncConflict): Set<String> {
    val data = JSONObject(c.data)
    val rows = data.optJSONArray("rows") ?: return emptySet()
    val named = (0 until rows.length()).map { i -> rows.getJSONObject(i).let { SyncRow.from(it.optJSONObject("change") ?: it) } }
    val all = if (c.kind != "RESOLUTION") named else data.optJSONObject("restoredAlternatives")?.let { alternatives ->
        alternatives.keys().asSequence().toList().flatMap { k -> alternatives.getJSONArray(k).let { a -> (0 until a.length()).map { SyncRow.from(a.getJSONObject(it)) } } }
    }.orEmpty()
    return all.filter { it.table in recordSyncTables }.map { it.token }.toSet()
}

/** The same record for a person, or the state here already includes what the backup says. */
private fun sameRecord(here: SyncRow, incoming: SyncRow): Boolean {
    if (semanticValue(here) == semanticValue(incoming)) return true
    val mine = here.data(); val theirs = incoming.data()
    fun without(vararg fields: String): Boolean {
        fun strip(j: JSONObject) = stableJson(JSONObject(j.toString()).apply { (listOf("created", "updated", "revision") + fields).forEach(::remove) })
        return strip(mine) == strip(theirs)
    }
    return when (here.table) {
        // Backups before version 7 do not carry the origin label.
        "bags" -> (mine.getString("originId").isBlank() || theirs.getString("originId").isBlank()) && without("originId")
        // Links follow the records here. Returned to stock after the backup was made is a finished correction, not a competing version.
        "feeding_withdrawals" -> without("feedingId", "bagId", "movementId", "reversalMovementId") ||
            !mine.isNull("reversedAt") && theirs.isNull("reversedAt") && without("feedingId", "bagId", "movementId", "reversedAt", "reversalMovementId", "reversalRecordId")
        "legacy_records" -> without("json", "projection") && app.pumping.data.LegacyFormat.equivalent(mine.getString("json"), theirs.getString("json"))
        else -> false
    }
}

/** Deleted records as the backup has them, and records that stayed with their link to a restored one back. */
private fun restorableRows(incoming: List<SyncRow>, dropped: List<String>, adjusted: Map<String, SyncRow>, current: Map<String, SyncRow>, states: Map<String, ImportState>): List<SyncRow> {
    val originals = incoming.associateBy { it.token }
    val back = dropped.map(originals::getValue)
    val relinked = adjusted.values.filter { originals.getValue(it.token).value != it.value }.mapNotNull { row ->
        val base = if (states[row.token] == ImportState.NEW) row else current[row.token] ?: return@mapNotNull null
        val from = originals.getValue(row.token).data(); val to = row.data()
        base.with { from.keys().forEach { k -> if (stableJson(from.get(k)) != stableJson(to.get(k)) && stableJson(get(k)) == stableJson(to.get(k))) put(k, from.get(k)) } }
            .takeIf { it.value != base.value }
    }
    return back + relinked
}
