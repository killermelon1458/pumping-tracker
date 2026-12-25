package app.pumping.sync

import androidx.room.withTransaction
import app.pumping.data.Repository
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.ResultCode
import org.json.JSONArray
import org.json.JSONObject

/*
 * What conflict review shows (docs/gui/CONFLICT_REVIEW.md). Everything here reads stored data. A choice is applied only
 * by [resolveReview], through the engine's existing handlers; [previewReview] runs the same handler in a transaction that
 * is always rolled back, so the outcome shown before confirming is the engine's own and nothing is stored.
 */

/** Where a version came from, as far as the stored history proves it. [UNKNOWN] is shown neutrally, never guessed. */
enum class ReviewOrigin { THIS_DEVICE, OTHER_DEVICE, NOW, BACKUP, UNKNOWN }

/** One alternative of a review that chooses between complete change groups. */
class ReviewVersion(
    val group: String,
    val origin: ReviewOrigin,
    /** The writing device (for telling several other devices apart); empty when unknown. */
    val device: String,
    /** Every record change the engine applies with this version, by token; a null value deletes the record. */
    val rows: Map<String, SyncRow>,
    /** False when a restored review no longer has the whole group: the engine refuses to select it. */
    val complete: Boolean,
    /** What the other device decided, for a competing resolution ("keep-both", "merge-pump:…", …). */
    val decision: String? = null,
)

class ReviewData(
    val conflict: SyncConflict,
    val data: JSONObject,
    val versions: List<ReviewVersion>,
    /** The device that logged each compared record of a possible duplicate, when its whole history proves one. */
    val loggedOn: Map<String, ReviewOrigin>,
    /** Records the review compares, in the order found. */
    val subjects: List<String>,
    /** Bags on hold because of this review. */
    val bags: List<String>,
)

/** The current records and every open review, read together. */
class ReviewSet(val records: Map<String, SyncRow>, val reviews: List<ReviewData>, val linked: Boolean)

private val recordTables = setOf("pump_profiles", "formula_profiles", "sessions", "bags", "movements", "feedings",
    "feeding_withdrawals", "session_phases", "shared_journey")

internal fun recordToken(table: String, id: String) = "$table/${SyncRows.key(table, id)}"
internal fun recordId(token: String): String = SyncRows.clauses(token.substringBefore('/'), token.substringAfter('/')).second.first()
internal fun SyncRow.json0(): JSONObject? = value?.let(::JSONObject)
private fun JSONArray.strings() = (0 until length()).map(::getString)

/** The record a row belongs to for a person: an interval to its pump, a stock movement to its bag, and so on. */
internal fun subjectOf(row: SyncRow, records: Map<String, SyncRow>): String? {
    val j = row.json0() ?: records[row.token]?.json0()
    return when (row.table) {
        "sessions", "bags", "feedings", "pump_profiles", "formula_profiles", "shared_journey" -> row.token
        "session_phases" -> j?.let { recordToken("sessions", it.getString("sessionId")) }
        "movements" -> j?.let { recordToken("bags", it.getString("bagId")) }
        "feeding_withdrawals" -> j?.let { recordToken("feedings", it.getString("feedingRecordId")) }
        else -> null
    }
}

suspend fun Repository.readReviews(): ReviewSet = db.withTransaction {
    val dao = db.syncDao()
    val local = dao.local()
    val snapshot = SyncRows.snapshot(db)
    val records = snapshot.filterValues { it.table in recordTables }
    ReviewSet(records, dao.allConflicts().map { readReview(it, records, local) }, local?.linked == true)
}

private suspend fun Repository.readReview(c: SyncConflict, records: Map<String, SyncRow>, local: SyncLocal?): ReviewData {
    val dao = db.syncDao()
    val data = JSONObject(c.data)
    val entries = (data.optJSONArray("rows") ?: JSONArray()).let { a -> (0 until a.length()).map(a::getJSONObject) }
    fun change(entry: JSONObject) = SyncRow.from(entry.optJSONObject("change") ?: entry)
    val restored = data.optJSONObject("restoredAlternatives")
    suspend fun payload(group: String): List<SyncRow>? = dao.group(group)?.let { g ->
        val text = JSONArray(if (g.kind == "checkpoint") JSONObject(g.payload).getJSONArray("rows").toString() else g.payload)
        (0 until text.length()).map { SyncRow.from(text.getJSONObject(it)) }
    }
    val versions = (data.optJSONArray("groups") ?: JSONArray()).strings().map { id ->
        val stored = dao.group(id)
        val whole = payload(id) ?: restored?.optJSONArray(id)?.let { a -> (0 until a.length()).map { SyncRow.from(a.getJSONObject(it)) } }
        val shown = entries.filter { it.optString("group") == id }.map(::change)
        val decision = shown.firstOrNull { it.table == "sync_decisions" }?.json0()?.getString("action")
        // A resolution stores only what it changed; the version it selected supplies the rest of its content.
        val selected = decision?.takeIf { it.startsWith("selected:") }?.let { payload(it.removePrefix("selected:")) }.orEmpty()
        val writer = stored?.origin?.substringBefore('/').orEmpty()
        val origin = when {
            id.endsWith(":accept-backup") -> ReviewOrigin.BACKUP
            id.endsWith(":retain-current") -> ReviewOrigin.NOW
            stored == null || local == null || stored.kind == "checkpoint" || "/import/" in stored.origin -> ReviewOrigin.UNKNOWN
            writer == local.replica -> ReviewOrigin.THIS_DEVICE
            stored.dataset == local.dataset -> ReviewOrigin.OTHER_DEVICE
            else -> ReviewOrigin.UNKNOWN
        }
        // "Keep what is here" writes nothing, so its content is what the review recorded.
        val content = if (origin == ReviewOrigin.NOW) shown else selected + (whole ?: shown)
        ReviewVersion(id, origin, writer, content.filter { it.table in recordTables }.associateBy { it.token }, whole != null, decision)
    }
    val subjects = (entries.map(::change).mapNotNull { row ->
        subjectOf(row, records) ?: versions.firstNotNullOfOrNull { v -> v.rows[row.token]?.let { subjectOf(it, records) } }
    } + (if (c.kind == "RESOLUTION") versions.flatMap { v -> v.rows.values.mapNotNull { subjectOf(it, records) } } else emptyList())
        + (if (c.kind == "INVENTORY") listOf(recordToken("bags", data.getString("bagId"))) else emptyList())).distinct()
    val logged = if (c.kind != "SEMANTIC" || local == null) emptyMap() else entries.map(::change).associate { row ->
        val writers = dao.writers(local.dataset, "\"key\":${JSONObject.quote(row.key)},\"table\":${JSONObject.quote(row.table)},")
        row.token to when {
            writers.isEmpty() || writers.any { it.kind != "mutation" && it.kind != "resolution" } -> ReviewOrigin.UNKNOWN
            writers.all { it.origin.substringBefore('/') == local.replica } -> ReviewOrigin.THIS_DEVICE
            writers.none { it.origin.substringBefore('/') == local.replica } &&
                writers.map { it.origin.substringBefore('/') }.distinct().size == 1 -> ReviewOrigin.OTHER_DEVICE
            else -> ReviewOrigin.UNKNOWN
        }
    }
    return ReviewData(c, data, versions, logged, subjects, JSONArray(c.bags).strings())
}

/** The choices the engine supports. Each maps to one existing handler. */
sealed interface ReviewAction {
    data class Select(val group: String) : ReviewAction
    data object KeepBoth : ReviewAction
    data class MergeRecords(val table: String, val survivor: String) : ReviewAction
    /** Both withdrawals are one: [kept] stays and the stock effect of [duplicate] is neutralized. */
    data class CountOnce(val kept: String, val duplicate: String) : ReviewAction
    data class CorrectWithdrawal(val movement: String, val amount: Long, val bag: String) : ReviewAction
    data class EditBag(val bag: String, val number: Int, val notes: String) : ReviewAction
    /** The effect of settling the review from a record's editor before any value is changed there. */
    data object CorrectByHand : ReviewAction
}

private suspend fun Repository.runAction(review: String, action: ReviewAction) {
    when (action) {
        is ReviewAction.Select -> sync.selectVersion(review, action.group)
        ReviewAction.KeepBoth -> sync.keepBoth(review)
        is ReviewAction.MergeRecords -> when (action.table) {
            "sessions" -> mergeDuplicateSessions(review, action.survivor)
            "feedings" -> mergeDuplicateFeedings(review, action.survivor)
            else -> mergeDuplicateBags(review, action.survivor)
        }
        is ReviewAction.CountOnce -> correctWithdrawal(review, action.duplicate, 0, duplicateOf = action.kept)
        is ReviewAction.CorrectWithdrawal -> correctWithdrawal(review, action.movement, action.amount, action.bag)
        is ReviewAction.EditBag -> {
            val row = SyncRows.read(db, "bags", SyncRows.key("bags", action.bag)).single()
            val value = JSONObject(requireNotNull(row.value)).put("number", action.number).put("notes", action.notes)
            sync.manual(review, listOf(row.copy(value = stableJson(value))))
        }
        ReviewAction.CorrectByHand -> sync.resolveEditing(review) {}
    }
}

/** Records, holds and open reviews before and after a choice. */
class ReviewOutcome(
    val before: Map<String, SyncRow>, val after: Map<String, SyncRow>,
    val heldBefore: Set<String>, val heldAfter: Set<String>,
    val reviewsBefore: List<SyncConflict>, val reviewsAfter: List<SyncConflict>,
) {
    val changed: List<String> = (before.keys + after.keys).filter { plain(before[it], false) != plain(after[it], false) }

    /** Equal for two runs of the same choice on the same records; IDs created by the run itself are left out. */
    internal val signature: String get() = changed.map { t ->
        val created = before[t] == null
        "${if (created) t.substringBefore('/') else t}|${plain(before[t], false)}|${plain(after[t], created)}"
    }.sorted().joinToString("\n") + "\n$heldAfter\n${reviewsAfter.size}"

    private fun plain(row: SyncRow?, created: Boolean) = row?.json0()?.apply {
        listOf("created", "updated", "revision").forEach(::remove)
        if (created) remove("id")
    }?.let(::stableJson)
}

sealed interface ReviewPreview {
    class Ready(val outcome: ReviewOutcome) : ReviewPreview
    /** The engine refuses this choice now; [reason] is its own message. */
    class Refused(val reason: String) : ReviewPreview
    /** Something unexpected went wrong. Nothing was stored, and diagnostics have the event without any record content. */
    data object Failed : ReviewPreview
}

private class Rollback(val outcome: ReviewOutcome) : RuntimeException(null, null, false, false)
/** An unexpected failure while storing a choice. The transaction was rolled back, so nothing was stored. */
class ReviewFailed(cause: Throwable) : IllegalStateException("The choice could not be saved. Nothing was changed.", cause)
class ReviewChanged : IllegalArgumentException("The records changed since this was shown. Look at the updated outcome before choosing.")

private suspend fun Repository.state(): Triple<Map<String, SyncRow>, Set<String>, List<SyncConflict>> {
    val records = SyncRows.snapshot(db).filterValues { it.table in recordTables }
    val held = records.values.filter { it.table == "bags" }.map { recordId(it.token) }.filter { db.syncDao().held(it) }.toSet()
    return Triple(records, held, db.syncDao().allConflicts())
}

private suspend fun Repository.outcomeOf(review: String, action: ReviewAction): ReviewOutcome {
    val (before, held, open) = state()
    runAction(review, action)
    val (after, heldAfter, openAfter) = state()
    return ReviewOutcome(before, after, held, heldAfter, open, openAfter)
}

/** What [action] would do, from the engine itself. The transaction is always rolled back. */
suspend fun Repository.previewReview(review: String, action: ReviewAction): ReviewPreview = try {
    db.withTransaction { throw Rollback(outcomeOf(review, action)) }
} catch (done: Rollback) {
    ReviewPreview.Ready(done.outcome)
} catch (cancel: kotlinx.coroutines.CancellationException) {
    throw cancel
} catch (refused: IllegalArgumentException) {
    ReviewPreview.Refused(refused.message.orEmpty())
} catch (_: Exception) {
    reportReviewFailure()
    ReviewPreview.Failed
}

/** Only that it happened. The exception text can contain record values, so it is not kept. */
internal fun Repository.reportReviewFailure() = observe(ObservationEvent(Observation.ACTION_ERROR, ResultCode.FAILURE))

/** Applies [action] only if it still does exactly what [shown] said; otherwise nothing is stored. */
suspend fun Repository.resolveReview(review: String, action: ReviewAction, shown: ReviewOutcome) = try {
    db.withTransaction { if (outcomeOf(review, action).signature != shown.signature) throw ReviewChanged() }
} catch (cancel: kotlinx.coroutines.CancellationException) {
    throw cancel
} catch (refused: IllegalArgumentException) {
    throw refused
} catch (failure: Exception) {
    reportReviewFailure()
    throw ReviewFailed(failure)
}
