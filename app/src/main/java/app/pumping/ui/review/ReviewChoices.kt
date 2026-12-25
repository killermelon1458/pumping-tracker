package app.pumping.ui.review

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.pumping.domain.Volume
import app.pumping.sync.*
import app.pumping.ui.QuantityField
import app.pumping.ui.dateTime
import app.pumping.ui.foundation.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/** A choice waiting for confirmation. [open] replaces applying it: the record's editor opens instead. */
internal class PendingChoice(val action: ReviewAction, val title: String, val confirm: String, val intro: String? = null, val open: (() -> Unit)? = null)

/** The choices for one review: only what the engine supports for its kind, and why an expected one is missing. */
@Composable
internal fun ReviewChoices(item: ReviewItem, d: ReviewDetail, loaded: LoadedReviews, source: ReviewSource, scope: CoroutineScope, onLater: (() -> Unit)?, onDone: (String) -> Unit) {
    val review = item.review; val kind = review.kind; val text = loaded.text
    val records = remember(loaded) { Records(loaded.set.records) }
    var pending by remember(item.id) { mutableStateOf<PendingChoice?>(null) }
    var extra by rememberSaveable(item.id) { mutableStateOf(false) }
    val table = review.subjects.firstOrNull()?.substringBefore('/').orEmpty()

    when (kind) {
        ReviewKind.OVERDRAWN -> OverdrawnSummary(review, records, text)
        ReviewKind.ALLOCATION -> AllocationSummary(review, records, text)
        else -> Unit
    }

    AppGroup("Your choice") {
        d.options.forEach { option ->
            row(leading = false) { ContentRow {
                val press = { pending = PendingChoice(option.action, option.label + "?", option.label) }
                if (option.deletes) DestructiveButton(option.label, press, Modifier.fillMaxWidth().testTag("choice"))
                else SecondaryButton(option.label, press, Modifier.fillMaxWidth().testTag("choice"))
                option.detail?.let { Supporting(if (review.versions.isNotEmpty()) versionFrom(it) else it) }
            } }
        }
        if (kind == ReviewKind.OVERDRAWN) row(leading = false) { ContentRow { WithdrawalCorrection(review, records, text) { pending = it } } }
        if (kind == ReviewKind.DUPLICATE_WITHDRAWAL || kind == ReviewKind.BAG_NUMBER) row(leading = false) { ContentRow {
            if (!extra) AppTextButton(if (kind == ReviewKind.BAG_NUMBER) "Give one bag a new number" else "Correct one of them instead", { extra = true })
            else if (kind == ReviewKind.BAG_NUMBER) BagCorrection(review, d, records) { pending = it }
            else WithdrawalCorrection(review, records, text) { pending = it }
        } }
        if (kind == ReviewKind.ALLOCATION) row(leading = false) { ContentRow {
            val id = recordId(review.subjects.first())
            SecondaryButton("Correct the pump's amount", { source.correct("sessions", id, item.id) }, Modifier.fillMaxWidth().testTag("choice"))
            Supporting("Opens this pump. Saving an amount that covers its bags settles this item. Cancel changes nothing.")
        } }
        // Correcting by hand uses the record's own editor, so it needs a record that exists.
        if (table in listOf("sessions", "feedings") && kind != ReviewKind.ALLOCATION) {
            val targets = when {
                kind == ReviewKind.DUPLICATE_RECORDS -> orderedSubjects(review)
                review.subjects.size == 1 -> review.subjects
                else -> emptyList()
            }.filter { records.row(it) != null }
            targets.forEachIndexed { i, token -> row(leading = false) { ContentRow {
                val name = noun(table)
                val label = if (targets.size > 1) "Correct ${recordFrom(name, d.origins[i])}" else "Correct this $name by hand"
                val go = { source.correct(table, recordId(token), item.id) }
                AppTextButton(label, {
                    if (review.versions.isEmpty()) go() else pending = PendingChoice(ReviewAction.CorrectByHand, "$label?", "Open the $name",
                        "Opens the $name with the values the app shows now. When you save, your values are kept instead of the versions above. Cancel in the editor changes nothing.", go)
                })
            } } }
        }
        missingChoice(review, records)?.let { why -> row(leading = false) { ContentRow { Supporting(why, Modifier.testTag("missing-choice")) } } }
        row(leading = false) { ContentRow {
            if (onLater != null) AppTextButton("Decide later", onLater, modifier = Modifier.testTag("decide-later"))
            Supporting("Nothing changes until you confirm a choice.")
        } }
    }
    pending?.let { p -> OutcomeDialog(p, review, loaded, source, scope, { pending = null }) { done -> pending = null; onDone(done) } }
}

/** Why a choice people expect is not offered, and what works instead (requirement 7). */
internal fun missingChoice(review: ReviewData, records: Records): String? = when (review.kind) {
    ReviewKind.OVERDRAWN -> "Keep both is not possible: the bag never held that much milk. Correct the withdrawal that was wrong. The amounts fed stay as recorded."
    ReviewKind.ALLOCATION -> "Keep both is not possible: these bags hold more milk than this pump produced. If one bag was logged twice, delete that bag in the Stash tab instead."
    ReviewKind.EDITS, ReviewKind.EDIT_OR_DELETE, ReviewKind.ROUTINE, ReviewKind.CHOICES -> {
        val token = review.subjects.singleOrNull()
        val name = token?.let { noun(it.substringBefore('/')) } ?: "record"
        "Keep both is not possible: this is one $name." +
            if (token != null && token.substringBefore('/') in listOf("sessions", "feedings") && records.row(token) == null) " To correct it by hand, choose a version first, then edit it." else ""
    }
    ReviewKind.BACKUP, ReviewKind.RESTORE -> if (review.subjects.size > 1) "The backup's records belong together, so one choice applies to all ${review.subjects.size}." else null
    else -> null
}

@Composable
private fun OverdrawnSummary(review: ReviewData, records: Records, text: ReviewText) {
    val bag = review.data.getString("bagId")
    val takenFrom = records.movements(bag)
    AppGroup("What happened") { row(leading = false) { ContentRow {
        Pair("Stored", text.amount(review.data.getLong("initial")))
        takenFrom.filter { it.getString("kind") != "ADD" }.forEach { Pair(movementLabel(it, text), signed(it.getLong("delta"), text)) }
        val balance = review.data.getLong("balance")
        Pair(if (balance < 0) "Short by" else "Remaining", text.amount(kotlin.math.abs(balance)))
    } } }
}

private fun signed(delta: Long, text: ReviewText) = if (delta < 0) "−${text.amount(-delta)}" else "+${text.amount(delta)}"
private fun movementLabel(m: JSONObject, text: ReviewText) = dateTime(m.getLong("time"), text.s).let { at -> when (m.getString("kind")) {
    "CORRECTION" -> "Corrected $at"; "RETURN" -> "Returned $at"; "TRANSFER" -> "Moved $at"; else -> "${text.kindOfWithdrawal(m.getString("kind"))} · taken $at" } }

@Composable
private fun AllocationSummary(review: ReviewData, records: Records, text: ReviewText) {
    val token = review.subjects.first()
    val pumped = records.row(token)?.getLong("volume") ?: return
    val bags = records.linkedBags(recordId(token))
    val total = bags.sumOf { it.getLong("initial") }
    AppGroup("What happened") { row(leading = false) { ContentRow {
        Pair("Pumped", text.amount(pumped))
        bags.forEach { Pair(text.bag(it), "${text.amount(it.getLong("initial"))} · ${it.getString("location")}") }
        Pair("Total in bags", text.amount(total))
        Pair("Too much by", text.amount(total - pumped))
    } } }
}

/** Corrects one withdrawal: how much was taken, or from which bag. One correction settles the review or is refused. */
@Composable
private fun WithdrawalCorrection(review: ReviewData, records: Records, text: ReviewText, onReview: (PendingChoice) -> Unit) {
    val id = review.conflict.id
    val s = text.s
    // The amount still counted for a withdrawal, after earlier corrections of the same one.
    val claims = remember(review) { withdrawals(review).sortedBy { it.getLong("time") } }
    val counted = review.data.optString("extra").takeIf { it.isNotBlank() }?.let(::JSONObject)
    fun current(m: JSONObject) = counted?.optLong(m.id(), -m.getLong("delta")) ?: -m.getLong("delta")
    fun name(m: JSONObject, exact: Boolean) = "${text.amount(current(m))} · taken ${if (exact) text.exactTime(m.getLong("time")) else dateTime(m.getLong("time"), s)}"
    val names = claims.map { name(it, false) }.let { l -> if (l.distinct().size == l.size) l else claims.map { name(it, true) } }
        .let { l -> if (l.distinct().size == l.size) l else l.mapIndexed { i, n -> "$n (${i + 1})" } }
    var chosen by rememberSaveable(id) { mutableIntStateOf(claims.lastIndex) }
    var wrongBag by rememberSaveable(id) { mutableStateOf(false) }
    val claim = claims.getOrNull(chosen) ?: return
    val spare = if (review.kind == ReviewKind.OVERDRAWN) review.data.getLong("balance") + current(claim) else current(claim)
    val most = spare.coerceIn(0, current(claim))
    var amount by rememberSaveable(id, chosen) { mutableStateOf(Volume.format(most, s.stashInputUnit, 5)) }
    var target by rememberSaveable(id, chosen) { mutableStateOf("") }

    Text("Which withdrawal was wrong?", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    RadioRows(names.zip(claims.map { text.kindOfWithdrawal(it.getString("kind")) }), names[chosen]) { chosen = names.indexOf(it) }
    ChoiceGroup(listOf(false, true), wrongBag, { if (it) "Wrong bag" else "Wrong amount" }, { wrongBag = it }, tag = "correction")
    if (!wrongBag) {
        QuantityField("Amount really taken (${s.stashInputUnit})", amount) { amount = it }
        if (review.kind == ReviewKind.OVERDRAWN && spare >= 0) Supporting("At most ${text.amount(most)} fits what the bag held.")
        val parsed = runCatching { Volume.parse(amount, s.stashInputUnit) }.getOrNull()
        SecondaryButton("See what this changes", {
            parsed?.let { onReview(PendingChoice(ReviewAction.CorrectWithdrawal(claim.id(), it, claim.getString("bagId")), "Correct this withdrawal to ${text.amount(it)}?", "Save the correction")) }
        }, Modifier.fillMaxWidth().testTag("review-correction"), enabled = parsed != null)
        if (parsed == null) Supporting("Enter an amount in ${s.stashInputUnit}.")
    } else {
        val bags = records.allBags().filter { it.id() != claim.getString("bagId") && it.getLong("stored") <= claim.getLong("time") && records.remaining(it.id()) >= current(claim) }
        if (bags.isEmpty()) Supporting("No other bag had ${text.amount(current(claim))} at that time. Correct the amount instead.")
        else {
            Text("Which bag did it come from?", style = MaterialTheme.typography.titleSmall)
            val labels = bags.map { text.bag(it) }
            RadioRows(labels.zip(bags.map { "${text.amount(records.remaining(it.id()))} remaining · ${it.getString("location")}" }),
                bags.indexOfFirst { it.id() == target }.let { labels.getOrElse(it) { "" } }) { target = bags[labels.indexOf(it)].id() }
            SecondaryButton("See what this changes", {
                onReview(PendingChoice(ReviewAction.CorrectWithdrawal(claim.id(), current(claim), target), "Take this withdrawal from ${labels[bags.indexOfFirst { it.id() == target }]}?", "Save the correction"))
            }, Modifier.fillMaxWidth().testTag("review-correction"), enabled = bags.any { it.id() == target })
            if (bags.none { it.id() == target }) Supporting("Choose a bag first.")
        }
    }
}

/** A new number (and notes) for one of two bags. */
@Composable
private fun BagCorrection(review: ReviewData, d: ReviewDetail, records: Records, onReview: (PendingChoice) -> Unit) {
    val id = review.conflict.id
    val tokens = orderedSubjects(review); val rows = tokens.map { records.row(it) ?: return }
    var chosen by rememberSaveable(id) { mutableIntStateOf(rows.lastIndex) }
    val row = rows[chosen]
    var number by rememberSaveable(id, chosen) { mutableStateOf((records.allBags().maxOf { it.getInt("number") } + 1).toString()) }
    var notes by rememberSaveable(id, chosen) { mutableStateOf(row.getString("notes")) }
    Text("Which bag gets a new number?", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    RadioRows(rows.indices.map { d.origins[it] to rows[it].getString("location") }, d.origins[chosen]) { chosen = d.origins.indexOf(it) }
    val value = number.trim().toIntOrNull()?.takeIf { it > 0 }
    AppTextField("New number", number, { number = it }, keyboard = KeyboardType.Number, error = if (value == null) "Enter a whole number above 0" else null, tag = "bag-number")
    AppTextField("Notes", notes, { notes = it }, tag = "bag-notes")
    Supporting("Write the new number on the bag too. The app cannot change the label on it.")
    SecondaryButton("See what this changes", {
        value?.let { onReview(PendingChoice(ReviewAction.EditBag(row.id(), it, notes), "Change this bag to #$it?", "Save the new number")) }
    }, Modifier.fillMaxWidth().testTag("review-correction"), enabled = value != null)
}

private const val FEW_LINES = 12
private const val UNEXPECTED = "Something went wrong while working out this choice. Nothing was changed, and the item stays here. You can choose another version or decide later."

/**
 * The complete outcome before anything is stored. It is the engine's own result (`previewReview`), and confirming applies
 * the choice only if that is still the result (`resolveReview`).
 */
@Composable
private fun OutcomeDialog(p: PendingChoice, review: ReviewData, loaded: LoadedReviews, source: ReviewSource, scope: CoroutineScope, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val result by produceState<Pair<ReviewPreview, OutcomeText?>?>(null, p, attempt) {
        value = null
        val preview = source.preview(review.conflict.id, p.action)
        val shown = (preview as? ReviewPreview.Ready)?.outcome
        value = try {
            preview to shown?.let { ReviewText(loaded.text.s, it.before, loaded.text.peerName).outcome(it, review, p.action, loaded.set.linked) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { source.failed(); ReviewPreview.Failed to null }
    }
    val ready = result?.first as? ReviewPreview.Ready
    val words = result?.second
    val refused = failure ?: when (val r = result?.first) {
        is ReviewPreview.Refused -> refusal(r.reason, review, p.action)
        ReviewPreview.Failed -> UNEXPECTED
        else -> null
    }
    val cancel = DialogAction(if (refused != null) "Close" else "Not now", ActionKind.TEXT, enabled = !busy, onClick = onDismiss)
    val confirm = DialogAction(p.confirm, if (words?.removes == true && p.open == null) ActionKind.DESTRUCTIVE else ActionKind.PRIMARY, enabled = ready != null && !busy) {
        if (p.open != null) { onDismiss(); p.open.invoke() } else {
            busy = true
            scope.launch {
                try {
                    source.resolve(review.conflict.id, p.action, ready!!.outcome)
                    onDone(p.confirm)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (stale: ReviewChanged) { changed = true; busy = false; attempt++ }
                catch (_: ReviewFailed) { failure = UNEXPECTED; busy = false }
                catch (e: Exception) { failure = refusal(e.message.orEmpty(), review, p.action); busy = false }
            }
        }
    }
    AppDialog(if (refused != null) "This choice is not possible" else p.title, { if (!busy) onDismiss() }, if (refused != null) listOf(cancel) else listOf(confirm, cancel), tag = "outcome-dialog") {
        when {
            refused != null -> Text(refused, style = MaterialTheme.typography.bodyLarge)
            words == null -> AppProgress("Working out what this changes…")
            else -> {
                p.intro?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (changed) StatusBanner(StatusKind.WARNING, "The records changed", "Nothing was saved. This is the updated result.")
                words.sections.filter { p.open == null || it.heading in listOf("Not kept", "Stash") }.forEach { OutcomeLines(it) }
            }
        }
    }
}

@Composable
private fun OutcomeLines(section: OutcomeSection) {
    var all by remember(section) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("outcome-${section.heading}")) {
        Text(section.heading, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall,
            color = if (section.heading == "Removed") LocalAppRoles.current.destructive else LocalAppRoles.current.accentText)
        (if (all) section.lines else section.lines.take(FEW_LINES)).forEach { line ->
            Text(line.trim(), Modifier.padding(start = if (line.startsWith("  ")) 12.dp else 0.dp, top = 2.dp), style = MaterialTheme.typography.bodyMedium)
        }
        if (!all && section.lines.size > FEW_LINES) AppTextButton("Show all ${section.lines.size} lines", { all = true })
    }
}
