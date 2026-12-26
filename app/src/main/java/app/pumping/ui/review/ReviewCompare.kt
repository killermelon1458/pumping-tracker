package app.pumping.ui.review

import app.pumping.sync.*

/** One field across the versions; [values] has one entry per version. */
class CompareRow(val key: String, val label: String, val values: List<String>)

/** One record across the versions. [present] is false where a version deletes the record or does not have it. */
class RecordComparison(
    val token: String, val title: String, val present: List<Boolean>,
    val different: List<CompareRow>, val same: List<CompareRow>,
)

private val placeholders = setOf(ReviewText.NONE, "Not specified", "Not recorded")
private const val ABSENT = "—"

/** Fields of the same or paired records, one column each. Different stored values always read differently. */
internal fun ReviewText.compare(columns: List<Pair<String, Records>>, title: String): RecordComparison {
    val fields = columns.map { (token, r) -> fields(token, r) }
    val present = columns.map { (token, r) -> r.row(token) != null }
    val shown = fields.filterIndexed { i, _ -> present[i] }
    val keys = shown.flatten().map { it.key }.distinct().sortedBy { k -> shown.minOf { f -> f.indexOfFirst { it.key == k }.let { if (it < 0) Int.MAX_VALUE else it } } }
    val rows = keys.map { key ->
        val cells = fields.map { f -> f.find { it.key == key } }
        val known = cells.filterIndexed { i, _ -> present[i] }
        val differs = known.map { it?.raw }.distinct().size > 1
        val label = known.firstNotNullOf { it }.label
        fun distinct(text: (ReviewField) -> String) = known.filterNotNull().let { l -> l.map(text).distinct().size == l.map { it.raw }.distinct().size }
        val values = cells.mapIndexed { i, c -> when {
            c == null -> ABSENT
            !differs || distinct { it.text } -> c.text
            distinct { it.exact } -> c.exact
            else -> "${c.exact} (${i + 1})" // Two different records with the same description.
        } }
        differs to CompareRow(key, label, values)
    }
    // The saved formula repeats the name written on the feed unless it was renamed since.
    val formula = rows.find { it.second.key == "formulaName" }?.second?.values
    val useful = rows.filterNot { it.second.key == "formulaProfileId" && it.second.values == formula }
    return RecordComparison(columns.first().first, title, present,
        useful.filter { it.first }.map { it.second },
        useful.filter { (differs, row) -> !differs && row.key !in listOf("elapsedKnown", "mode", "archived", "breastfeeding") && row.values.none { it in placeholders } }.map { it.second })
}

/** The records a review compares: the subjects across its versions, or the two records of a possible duplicate. */
internal fun ReviewText.comparisons(review: ReviewData, records: Map<String, SyncRow>): List<RecordComparison> = when (review.kind) {
    ReviewKind.DUPLICATE_RECORDS, ReviewKind.BAG_NUMBER -> Records(records).let { r -> listOf(compare(orderedSubjects(review).map { it to r }, "")) }
    ReviewKind.DUPLICATE_WITHDRAWAL, ReviewKind.OVERDRAWN, ReviewKind.ALLOCATION -> emptyList()
    else -> ordered(review).let { versions ->
        review.subjects.map { token -> compare(versions.map { token to Records(records, it.rows) }, title(token, review.identity(records, token))) }
    }
}

/** This device first, then the others; a backup after what is here now. */
internal fun ordered(review: ReviewData): List<ReviewVersion> = review.versions.sortedBy { it.origin.ordinal }

/** An origin label inside a sentence. A device's own name is never changed. */
internal fun midSentence(origin: String) = when {
    origin.startsWith("This device") -> "this" + origin.removePrefix("This")
    origin.startsWith("Other device") -> "the other" + origin.removePrefix("Other")
    origin == "Backup" -> "the backup"
    else -> origin
}

internal fun recordFrom(name: String, origin: String) = if (origin.startsWith("Record ")) origin else "the $name from ${midSentence(origin)}"

/** Which version an option keeps, under its button. */
internal fun versionFrom(origin: String) = when {
    origin == "On this device now" -> "Your copy, as it is on this device now"
    origin.startsWith("Version ") -> origin
    else -> "The version from ${midSentence(origin)}"
}

/** The two records of a possible duplicate, the one logged here first, then the earlier one. */
internal fun orderedSubjects(review: ReviewData): List<String> {
    val rows = review.data.optJSONArray("rows")?.let { a -> (0 until a.length()).map(a::getJSONObject) }.orEmpty()
        .associate { it.getString("key") to it.optJSONObject("value") }
    fun value(token: String, key: String) = rows[token.substringAfter('/')]?.optLong(key) ?: 0
    return review.subjects.sortedWith(compareBy({ (review.loggedOn[it] ?: ReviewOrigin.UNKNOWN).ordinal },
        { value(it, "start") + value(it, "stored") }, { value(it, "volume") + value(it, "total") + value(it, "initial") }, { it }))
}

/** Records changed together with the compared ones, by version: they are part of the same choice. */
internal fun ReviewText.companions(review: ReviewData, records: Map<String, SyncRow>): List<List<String>> = ordered(review).map { v ->
    val r = Records(records, v.rows)
    companionTokens(v, review, records).map { token ->
        when {
            r.row(token) != null -> line(token, r)
            else -> "${line(token, Records(records))}: deleted"
        }
    }
}

private fun companionTokens(v: ReviewVersion, review: ReviewData, records: Map<String, SyncRow>): List<String> {
    fun content(row: SyncRow?) = row?.json0()?.apply { listOf("created", "updated", "revision").forEach(::remove) }?.let(::stableJson)
    return v.rows.values.filter { content(it) != content(records[it.token]) }
        .mapNotNull { subjectOf(it, records + v.rows) }.distinct().filter { it !in review.subjects }
}

/** A choice, named by its result. */
class ReviewOption(val action: ReviewAction, val label: String, val detail: String? = null, val deletes: Boolean = false)

private fun decisionLabel(decision: String?, name: String): String? = when {
    decision == null || decision.startsWith("selected:") || decision.startsWith("manual:") -> null
    decision == "keep-both" -> "Keep both records"
    decision.startsWith("merge-") -> "Treat them as one $name"
    decision.startsWith("correct-withdrawal:") -> "Use this withdrawal correction"
    else -> null
}

private fun keepWords(row: CompareRow, i: Int, comparison: RecordComparison): String {
    val value = row.values[i].replace('\n', ' ')
    fun cell(key: String) = (comparison.different + comparison.same).find { it.key == key }?.values?.get(i)
    // Saved pumps and formulas are named in every choice, with their place in the list when that differs.
    if (comparison.token.table in listOf("pump_profiles", "formula_profiles")) {
        val name = cell("nickname") ?: cell("name") ?: noun(comparison.token.table)
        val place = comparison.different.find { it.key == "archived" }?.values?.get(i)?.let { if (it == ReviewText.HIDDEN) "hidden from your list" else "in your list" }
        return when {
            place != null -> "Keep $name $place"
            row.key == "nickname" || row.key == "name" -> "Keep the name “$name”"
            value == ReviewText.NONE || value == ABSENT -> "Keep $name with no ${row.label.lowercase()}"
            else -> "Keep $name with ${row.label.lowercase()} “${if (value.length > 40) value.take(39).trimEnd() + "…" else value}”"
        }
    }
    return when {
        row.key.startsWith("phase") -> "Keep " + value.replaceFirstChar(Char::lowercase) + " as ${row.label.lowercase()}"
        row.key in listOf("volume", "total", "initial", "location", "source") -> "Keep $value"
        row.key == "start" || row.key == "end" -> {
            fun of(key: String) = (comparison.different + comparison.same).find { it.key == key }?.values?.get(i)
            val start = of("start"); val end = of("end")
            if (comparison.token.table == "shared_journey") "Keep the goal ending $end".takeIf { row.key == "end" } ?: "Keep the goal starting $start"
            else if (start == null || end == null) "Keep ${row.label.lowercase()}: $value" else "Keep start and end ${start.substringAfter(" · ")} to ${end.substringAfter(" · ")}"
        }
        row.key in listOf("nickname", "name") -> "Keep the name “$value”"
        value == ReviewText.NONE || value == ABSENT -> "Keep it with no ${row.label.lowercase()}"
        row.key == "notes" -> "Keep “${if (value.length > 40) value.take(39).trimEnd() + "…" else value}”"
        else -> "Keep ${row.label.lowercase()}: $value"
    }
}

/** The backup's version of a single record, named by what using it changes. */
private fun backupWords(keep: String, c: RecordComparison, i: Int): String {
    val place = c.different.find { it.key == "archived" }?.values?.get(i) ?: return "Use ${keep.removePrefix("Keep ")} from the backup"
    val name = (c.different + c.same).find { it.key == "nickname" || it.key == "name" }?.values?.get(i) ?: "it"
    return if (place == ReviewText.HIDDEN) "Hide $name from your list, as in the backup" else "Show $name in your list, as in the backup"
}

/** The routine in one line: "10 min pump, 5 min rest, 15 min pump". */
internal fun ReviewText.routine(session: String, r: Records) = r.phases(recordId(session)).joinToString(", ") {
    "${duration(it.getLong("seconds"))} ${if (it.getString("kind") == "PUMP") "pump" else "rest"}"
}

/** Choices between whole versions, for the kinds that have versions. In the order of [ordered]. */
internal fun ReviewText.versionOptions(review: ReviewData, records: Map<String, SyncRow>): List<ReviewOption> {
    val versions = ordered(review)
    val origins = origins(versions)
    val all = comparisons(review, records)
    val name = noun(review.subjects.firstOrNull()?.table.orEmpty())
    fun from(i: Int) = when (versions[i].origin) { ReviewOrigin.THIS_DEVICE -> "this device"; else -> origins[i].let { if (it.startsWith("Other device")) "the " + it.replaceFirstChar(Char::lowercase) else it } }
    val labels = versions.mapIndexed { i, v ->
        val c = all.singleOrNull()
        when {
            review.kind == ReviewKind.BACKUP && (c == null || c.different.isEmpty() || c.present.any { !it }) -> if (v.origin == ReviewOrigin.NOW) "Keep what is on this device" else "Use the backup"
            review.kind == ReviewKind.BACKUP && v.origin == ReviewOrigin.BACKUP -> backupWords(keepWords(c!!.different.first(), i, c), c, i)
            review.kind == ReviewKind.RESTORE -> if (v.origin == ReviewOrigin.NOW) "Leave deleted" else "Restore from the backup"
            c == null -> if (all.isEmpty()) decisionLabel(v.decision, name) ?: "Keep the choice from ${from(i)}" else "Keep all changes from ${from(i)}"
            !c.present[i] -> "Delete the $name"
            c.present.any { !it } -> "Keep the $name"
            review.kind == ReviewKind.ROUTINE && c.different.any { it.key.startsWith("phase") } -> "Keep ${routine(c.token, Records(records, v.rows))}"
            c.different.isEmpty() -> decisionLabel(v.decision, name) ?: "Keep the $name from ${from(i)}"
            else -> keepWords(c.different.first(), i, c)
        }
    }
    return versions.mapIndexed { i, v ->
        val c = all.singleOrNull()
        val label = if (labels.count { it == labels[i] } > 1) "${labels[i]} (${origins[i]})" else labels[i]
        ReviewOption(ReviewAction.Select(v.group), label, origins[i], c != null && !c.present[i])
    }
}

/** Choices for two separate records: keep both, or treat them as one. */
internal fun ReviewText.pairOptions(review: ReviewData, records: Map<String, SyncRow>): List<ReviewOption> {
    val tokens = orderedSubjects(review)
    if (review.kind == ReviewKind.DUPLICATE_WITHDRAWAL) {
        val (kept, other) = withdrawals(review)
        return listOf(ReviewOption(ReviewAction.KeepBoth, "Keep both withdrawals", "They were two separate withdrawals."),
            ReviewOption(ReviewAction.CountOnce(kept.getString("id"), other.getString("id")), "Count it once", "It was one withdrawal, logged twice."))
    }
    val name = noun(tokens.first().table)
    val c = comparisons(review, records).single()
    val origins = recordOrigins(tokens, review.loggedOn)
    val words = tokens.indices.map { i -> c.different.firstOrNull { it.key != "number" }?.let { keepWords(it, i, c) } ?: "Keep one" }
    val same = words.distinct().size < words.size
    return listOf(ReviewOption(ReviewAction.KeepBoth, "Keep both ${name}s",
        if (review.kind == ReviewKind.BAG_NUMBER) "They are two bags. Their numbers stay as they are." else "They were two separate ${name}s.")) +
        tokens.mapIndexed { i, t -> ReviewOption(ReviewAction.MergeRecords(t.table, recordId(t)),
            "One $name: ${words[i].replaceFirstChar(Char::lowercase)}" + if (same) " (${midSentence(origins[i])})" else "", "It was logged twice. Keeps ${recordFrom("record", origins[i])}.") }
}

/** The withdrawals a review is about, the one logged here first. */
internal fun withdrawals(review: ReviewData): List<org.json.JSONObject> = review.data.getJSONArray("rows").let { a -> (0 until a.length()).map(a::getJSONObject) }
    .sortedBy { (review.loggedOn["movements/" + it.getString("key")] ?: ReviewOrigin.UNKNOWN).ordinal }
    .map { it.getJSONObject("value") }.filter { it.getLong("delta") < 0 }

/* ---------- Outcome ---------- */

class OutcomeSection(val heading: String, val lines: List<String>)

/** What confirming will do, in words. [removes] marks an outcome that loses a record. */
class OutcomeText(val sections: List<OutcomeSection>, val removes: Boolean)

private fun ReviewText.changedFields(token: String, a: Records, b: Records): List<CompareRow> =
    compare(listOf(token to a, token to b), "").different

/** Several lines as one. Joined notes have an empty line between them, which is not a part of its own. */
internal fun oneLine(v: String) = v.lines().filter { it.isNotBlank() }.joinToString(", ")

internal fun ReviewText.outcome(o: ReviewOutcome, review: ReviewData, action: ReviewAction, linked: Boolean): OutcomeText {
    val before = Records(o.before); val after = Records(o.after)
    val versions = if (action is ReviewAction.Select || action == ReviewAction.CorrectByHand) ordered(review) else emptyList()
    val origins = origins(versions)
    val chosen = (action as? ReviewAction.Select)?.group
    val kept = mutableListOf<String>(); val changed = mutableListOf<String>(); val added = mutableListOf<String>(); val removed = mutableListOf<String>()

    // The two records of a pair can read the same, so each names its origin too.
    val pair = if (review.kind == ReviewKind.DUPLICATE_RECORDS || review.kind == ReviewKind.BAG_NUMBER)
        orderedSubjects(review).let { t -> t.zip(recordOrigins(t, review.loggedOn)).toMap() } else emptyMap()
    fun named(token: String, r: Records) = line(token, r) + pair[token]?.let { " ($it)" }.orEmpty()
    val differing = if (chosen == null) emptyMap() else comparisons(review, o.before).associate { c -> c.token to c.different.map { it.key } }
    val touched = o.changed.mapNotNull { t -> (o.after[t] ?: o.before[t])?.let { subjectOf(it, o.before + o.after) } }
    // A stock movement that changes bags touches both of them.
    val moved = o.changed.filter { it.table == "movements" }.flatMap { t -> listOfNotNull(o.before[t], o.after[t]).mapNotNull { subjectOf(it, o.before + o.after) } }
    for (token in (review.subjects + touched + moved).distinct()) {
        val was = before.row(token); val now = after.row(token)
        val subject = token in review.subjects
        when {
            was == null && now == null -> Unit
            now == null -> removed += named(token, before)
            was == null -> (if (subject) kept else added) += line(token, after)
            subject && chosen != null -> {
                // The chosen version in full: every field the versions disagreed about, with its resulting value.
                val keys = (differing[token].orEmpty() + changedFields(token, before, after).map { it.key }).distinct() - setOf("volume", "total")
                kept += line(token, after)
                kept += fields(token, after).filter { it.key in keys }.map { "  ${it.label}: ${oneLine(it.text)}" }
            }
            else -> {
                val rows = changedFields(token, before, after)
                val text = rows.map { "${it.label}: ${oneLine(it.values[0])} → ${oneLine(it.values[1])}" }
                if (subject) { kept += named(token, after); kept += text.map { "  $it" } }
                else if (text.isNotEmpty()) { changed += line(token, after); changed += text.map { "  $it" } }
            }
        }
    }
    // Ledger entries written by a correction, in words.
    o.changed.filter { it.table == "movements" && it !in o.before }.map { after.row(it)!! }.forEach { m ->
        val bag = before.find("bags", m.getString("bagId")) ?: return@forEach
        val delta = m.getLong("delta")
        if (m.getString("kind") == "CORRECTION") changed += "${amount(delta)} is counted back into ${bag(bag)}. The original withdrawal stays in the history."
        else if (delta < 0) changed += "${amount(-delta)} is taken from ${bag(bag)} instead."
    }
    if (action is ReviewAction.CorrectWithdrawal || action is ReviewAction.CountOnce)
        if (o.changed.none { it.table == "feedings" }) changed += "Feed amounts stay as recorded."

    // What the versions that were not chosen contained, and is not in the result.
    val dropped = mutableListOf<String>(); var losesRecord = false
    versions.forEachIndexed { i, v ->
        if (v.group == chosen) return@forEachIndexed
        val theirs = Records(o.before, v.rows)
        val tokens = (review.subjects + v.rows.values.mapNotNull { subjectOf(it, o.before + v.rows) }).distinct()
        for (token in tokens) {
            val had = theirs.row(token); val has = after.row(token)
            when {
                had == null && has == null -> Unit
                had == null -> if (token in v.rows) dropped += "${origins[i]}: deleting ${line(token, after)}"
                // Deleted by this choice: listed as removed; here only what that version had changed in it.
                has == null && token in o.before && token in review.subjects -> changedFields(token, before, theirs).filter { it.key != "bags" }.let { rows ->
                    if (rows.isNotEmpty()) dropped += "${origins[i]}: " + rows.joinToString("; ") { "${it.label.replaceFirstChar(Char::lowercase)} ${oneLine(it.values[1])}" }
                }
                has == null -> {
                    if (token !in review.subjects || token !in o.before) losesRecord = true
                    dropped += "${origins[i]}: ${line(token, theirs)}"
                }
                else -> changedFields(token, after, theirs).filter { it.key != "bags" && it.key != "remaining" }.let { rows ->
                    if (rows.isNotEmpty()) dropped += "${origins[i]}: ${if (review.subjects == listOf(token)) "" else line(token, after) + ", "}" +
                        rows.joinToString("; ") { "${it.label.replaceFirstChar(Char::lowercase)} ${oneLine(it.values[1])}" }
                }
            }
        }
        // Milk that version took from the Stash for something other than a feed listed above.
        v.rows.values.filter { it.table == "movements" && it.value != null && it.token !in o.after }.map { it.json0()!! }
            .filter { it.getLong("delta") < 0 && it.getString("kind") != "Feeding" }
            .forEach { m -> dropped += "${origins[i]}: ${amount(-m.getLong("delta"))} taken from ${bag(theirs.find("bags", m.getString("bagId")))} · ${kindOfWithdrawal(m.getString("kind"))}" }
    }

    val stash = buildList {
        fun name(id: String) = bag(after.find("bags", id))
        (o.heldBefore - o.heldAfter).filter { recordToken("bags", it) in o.after }.forEach { add("${name(it)} can be used again.") }
        o.heldAfter.intersect(review.bags.toSet()).forEach { add("${name(it)} stays on hold because of another review.") }
        (o.heldAfter - o.heldBefore).forEach { add("${name(it)} is put on hold.") }
    }
    val known = o.reviewsBefore.map { it.id }.toSet()
    val left = o.reviewsAfter.map { it.id }.toSet()
    val also = o.reviewsBefore.count { it.id != review.conflict.id && it.id !in left }
    val fresh = o.reviewsAfter.count { it.id !in known }
    val next = buildList {
        if (review.conflict.id in left) add("This item stays open.")
        if (also > 0) add("$also other ${if (also == 1) "item is" else "items are"} settled too.")
        if (fresh > 0) add("$fresh new ${if (fresh == 1) "item" else "items"} will need a decision, because these records still disagree.")
        if (linked) add("Your paired device gets the same result when it next synchronizes.")
    }
    return OutcomeText(listOf(OutcomeSection("Kept", kept), OutcomeSection("Removed", removed), OutcomeSection("Not kept", dropped),
        OutcomeSection("Added", added), OutcomeSection("Also changes", changed), OutcomeSection("Stash", stash), OutcomeSection("Then", next))
        .filter { it.lines.isNotEmpty() }, removed.isNotEmpty() || losesRecord)
}

/** The engine's refusal in plain words, with the route that works (requirement 7). */
internal fun refusal(reason: String, review: ReviewData, action: ReviewAction): String = when {
    "linked bag allocations" in reason -> "The Stash bags linked to these pumps hold more than the amount you want to keep. Correct that pump's amount first, or keep the other record."
    "originating pumps" in reason -> "These bags come from two different pumps, so they cannot be one bag. Keep both, or give one a new number."
    "exceed available stock" in reason && action is ReviewAction.CorrectWithdrawal ->
        "The bag would still be short. One correction has to cover the whole shortage. If more than one withdrawal is wrong, first correct or delete one of the feeds in the Feeding tab, then come back here."
    "exceed available stock" in reason -> "The bag never held this much milk, so the withdrawals cannot stay as they are."
    "does not have this milk" in reason -> "That bag did not have enough milk at that time. Choose another bag, or correct the amount instead."
    "on hold" in reason -> "That bag is on hold because of another item. Settle that one first, or choose another bag."
    "allocation is unchanged" in reason -> "Nothing would change. Enter a smaller amount or choose another bag."
    "Shared records changed" in reason -> "These records changed after the backup was imported, so its versions are out of date. Import the backup again to use it, or keep what is on this device."
    "lacks the complete change group" in reason -> "This version came from a backup that does not contain all of its changes, so it cannot be chosen. Choose the other version or correct the record by hand."
    "Decide that review first" in reason -> "This version belongs with a record that another item here is about. Settle that item first, then come back to this one."
    "This conflict changed" in reason -> "This item changed or was settled while it was open."
    // The engine's own record checks: true, but not written for people.
    reason.isBlank() || Regex("(?i)invalid|missing|ledger|identity|relationship|audit|mismatch").containsMatchIn(reason) ->
        "With this choice the records would no longer fit together, so it cannot be used. Nothing was changed. Choose another version, or correct the record by hand."
    else -> reason
}
