package app.pumping.ui

import app.pumping.data.*

/* The words of the import screen. No Compose here, so every sentence is unit tested. */

internal fun ImportItem.words(count: Int): String = when (this) {
    ImportItem.PUMP -> "pump"; ImportItem.FEED -> "feed"; ImportItem.BAG -> "bag"
    ImportItem.SAVED_PUMP -> "saved pump"; ImportItem.FORMULA -> "formula"; ImportItem.JOURNEY -> "journey goal"
}.let { if (count == 1) "1 $it" else "$count ${it}s" }

internal fun ImportItem.title(): String = when (this) {
    ImportItem.PUMP -> "Pumps"; ImportItem.FEED -> "Feeds"; ImportItem.BAG -> "Bags"
    ImportItem.SAVED_PUMP -> "Saved pumps"; ImportItem.FORMULA -> "Formulas"; ImportItem.JOURNEY -> "Journey goal"
}

internal fun joined(parts: List<String>): String = when (parts.size) {
    0 -> ""; 1 -> parts[0]; else -> parts.dropLast(1).joinToString(", ") + " and " + parts.last()
}
internal fun Map<ImportItem, Int>.words(): String = joined(filterValues { it > 0 }.map { (i, n) -> i.words(n) })
private fun records(n: Int) = if (n == 1) "1 record" else "$n records"
private fun it(n: Int, one: String, more: String) = if (n == 1) one else more

/** One kind of record in the file: "90 new · 2 already here". [done]: the import has happened. */
internal fun ImportCounts.words(done: Boolean = false, restoring: Boolean = false): String = listOfNotNull(
    added.takeIf { it > 0 }?.let { if (done) "$it added" else "$it new" },
    here.takeIf { it > 0 }?.let { "$it already here" },
    differs.takeIf { it > 0 }?.let { if (done) "$it left for review" else "$it to review" },
    deleted.takeIf { it > 0 }?.let { if (restoring) "$it deleted here, to review" else if (done) "$it stayed deleted" else "$it deleted here before" },
).joinToString(" · ")

/** What Merge does, in the order a person cares about it. */
internal fun mergeLines(e: ImportEffect, shared: Boolean, peer: String, restoring: Boolean = false): List<String> = buildList {
    val differs = e.sum(ImportCounts::differs); val deleted = e.sum(ImportCounts::deleted)
    if (e.added > 0) add("Adds ${e.counts.mapValues { it.value.added }.words()}.")
    else add("Adds nothing: every record in this backup is already here${if (differs + deleted + e.settled > 0) ", in some form" else ""}.")
    add("Your existing records stay exactly as they are.")
    if (differs > 0) add("${records(differs)} ${it(differs, "differs", "differ")} from your copy. Your copy stays in use, and you choose later in Conflict review.")
    if (e.settled > 0) add("${records(e.settled)} ${it(e.settled, "differs", "differ")} from your copy, but you already decided about ${it(e.settled, "it", "them")}. Nothing changes.")
    if (deleted > 0) add("${records(deleted)} you deleted ${it(deleted, "stays", "stay")} deleted" + if (restoring) " until you decide in Conflict review." else ".")
    val questions = e.questions.map { (q, n) -> when (q) {
        ImportQuestion.SAME_NUMBER -> if (n == 1) "two bags have the same number" else "bags share a number ($n times)"
        ImportQuestion.MAYBE_TWICE -> if (n == 1) "one event may be recorded twice" else "$n events may be recorded twice"
        ImportQuestion.STOCK -> if (n == 1) "the milk in one bag does not add up" else "the milk does not add up in $n places"
        ImportQuestion.FROM_FILE -> if (n == 1) "the backup holds 1 undecided review" else "the backup holds $n undecided reviews"
    } }
    if (questions.isNotEmpty()) add("Opens ${if (e.reviews == 1) "1 review" else "${e.reviews} reviews"}" + ": ${joined(questions)}${if (differs > 0) ", besides the differing records" else ""}.")
    if (e.held > 0) add("${records(e.held)} ${it(e.held, "waits", "wait")} for a review that is already open.")
    if (shared && (e.added > 0 || e.reviews > 0)) add("$peer receives the same additions and reviews.")
}

/** Why Merge is impossible without shared history, in terms of the records. */
internal fun refusalLines(r: MergeRefused): List<String> = buildList {
    if (r.differs.isNotEmpty()) add("${r.differs.words()} here ${it(r.differs.values.sum(), "differs", "differ")} from the backup's copy.")
    if (r.names.isNotEmpty()) add("Another saved pump or formula here is already called ${joined(r.names.map { "“$it”" })}.")
    if (r.numbers.isNotEmpty()) add("Another bag here already has the number ${joined(r.numbers.map { "#$it" })}.")
    if (r.deletedThere > 0) add("${records(r.deletedThere)} here ${it(r.deletedThere, "was", "were")} deleted in the backup.")
    if (isEmpty()) add("Some records in the backup do not fit with the records here.")
}

/** "Pumps: 120 now, 92 afterwards", for every kind that is or was there. */
internal fun replaceLines(e: ImportEffect): List<String> = ImportItem.entries.filter { it != ImportItem.JOURNEY && (e.before[it] ?: 0) + (e.after[it] ?: 0) > 0 }
    .map { "${it.title()}: ${e.before[it] ?: 0} now, ${e.after[it] ?: 0} afterwards" }

internal fun doneTitle(d: ImportStep.Done): String = when {
    d.replaced -> "Your records were replaced"
    d.effect.added == 0 -> "Nothing was added"
    else -> "${records(d.effect.added)} added"
}
