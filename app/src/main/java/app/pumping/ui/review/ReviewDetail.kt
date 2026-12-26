package app.pumping.ui.review

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import app.pumping.data.Settings
import app.pumping.sync.*
import app.pumping.ui.foundation.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Everything the page shows about one review, worked out off the main thread. */
internal class ReviewDetail(
    val origins: List<String>, val comparisons: List<RecordComparison>, val companions: List<List<String>>,
    val options: List<ReviewOption>, val identical: Boolean, val routines: List<List<Pair<Boolean, Long>>>,
    val waiting: String?,
)

internal fun detailOf(item: ReviewItem, loaded: LoadedReviews): ReviewDetail {
    val review = item.review; val records = loaded.set.records; val text = loaded.text
    val versions = ordered(review)
    val pair = review.kind == ReviewKind.DUPLICATE_RECORDS || review.kind == ReviewKind.BAG_NUMBER || review.kind == ReviewKind.DUPLICATE_WITHDRAWAL
    val session = review.subjects.singleOrNull()?.takeIf { it.table == "sessions" }
    val identical = sameContent(review, records, text)
    return ReviewDetail(
        if (versions.isNotEmpty()) text.origins(versions) else text.recordOrigins(orderedSubjects(review), review.loggedOn),
        text.comparisons(review, records), text.companions(review, records),
        if (versions.isNotEmpty()) text.versionOptions(review, records) else if (pair) text.pairOptions(review, records) else emptyList(),
        identical,
        if (session == null || versions.isEmpty()) emptyList() else versions.map { v ->
            Records(records, v.rows).phases(recordId(session)).map { (it.getString("kind") == "PUMP") to it.getLong("seconds") } },
        waitingText(review, records, text))
}

/** What the rest of the app shows for the record until a choice is made. */
private fun waitingText(review: ReviewData, records: Map<String, SyncRow>, text: ReviewText): String? {
    if (review.kind == ReviewKind.BACKUP) return "Your ${if (review.subjects.size == 1) "copy stays" else "copies stay"} in use until you choose. The import changed nothing about ${if (review.subjects.size == 1) "it" else "them"}."
    if (review.kind == ReviewKind.RESTORE) return if (review.subjects.size == 1) "It stays deleted unless you restore it." else "They stay deleted unless you restore them."
    val token = review.subjects.singleOrNull() ?: return null
    if (review.kind !in listOf(ReviewKind.EDITS, ReviewKind.EDIT_OR_DELETE, ReviewKind.ROUTINE, ReviewKind.CHOICES)) return null
    val name = noun(token.table)
    val logged = when (token.table) { "pump_profiles" -> "pumps logged with it"; "formula_profiles" -> "feeds logged with it"; else -> null }
    if (token !in records) return if (logged == null) "Until you decide, this $name is not shown in the rest of the app."
        else "Until you decide, this $name and $logged are not shown in the rest of the app. Nothing is lost: they come back with your choice."
    val now = Records(records)
    val matching = ordered(review).filter { v -> text.compare(listOf(token to now, token to Records(records, v.rows)), "").different.isEmpty() && v.rows[token]?.let { it.value == null } != true }
    if (matching.isNotEmpty()) {
        // One of the versions is shown although nothing was decided (followup 24, PT-0053). Say so, and that it is not a choice.
        val shown = matching.singleOrNull()?.let { text.origins(ordered(review))[ordered(review).indexOf(it)] }
        val which = when { shown == null -> "one version of this $name"; shown.startsWith("Version ") -> "$shown of this $name"; else -> recordFrom(name, shown) }
        return "Until you decide, the rest of the app shows $which. Nothing is chosen yet" +
            (logged?.let { ", and $it are not affected" } ?: "") + "."
    }
    val amount = when (token.table) { "sessions" -> "volume"; "feedings" -> "total"; else -> null }
    return "Until you decide, the rest of the app shows the earlier version of this $name" + (amount?.let { " (${text.amount(now.row(token)!!.getLong(it))})" } ?: "") + "."
}

@Composable
internal fun ReviewDetailPage(
    item: ReviewItem, loaded: LoadedReviews, source: ReviewSource, scope: CoroutineScope, onBack: (() -> Unit)?, changed: Boolean,
    onDone: (String) -> Unit,
) {
    val detail by produceState<ReviewDetail?>(null, item, loaded) { value = withContext(Dispatchers.Default) { detailOf(item, loaded) } }
    val review = item.review
    AppPage(item.title, rememberScrollState(), onBack, subtitle = item.context.ifBlank { null }, backTag = "review-back") {
        val d = detail
        if (changed) StatusBanner(StatusKind.INFO, "This item changed while it was open", "Here is what it says now.")
        Column(Modifier.testTag("review-detail-${item.id}"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(item.reason, style = MaterialTheme.typography.bodyLarge)
            d?.waiting?.let { Supporting(it) }
        }
        item.effect?.let { StatusBanner(StatusKind.WARNING, it, "Milk on hold is not counted as available and cannot be used.") }
        if (d == null) { AppProgress("Comparing…"); return@AppPage }
        if (d.identical) StatusBanner(StatusKind.INFO, "No difference found",
            "Both versions have the same values, including everything saved with them. This is a known problem with power pumps after two devices are paired again. Either choice keeps the same record.")
        Comparisons(item, d)
        val together = d.companions.sumOf { it.size }
        if (together > 0) Supporting("A choice also applies to ${if (together == 1) "1 other record" else "$together other records"} saved together with it, listed below.")
        ReviewChoices(item, d, loaded, source, scope, onLater = onBack, onDone)
        // Everything that does not tell the versions apart comes after the choice.
        if (together > 0) AppGroup("Saved together with it") {
            d.companions.forEachIndexed { i, lines -> if (lines.isNotEmpty()) row(leading = false) { ContentRow { Labelled(d.origins[i], lines) } } }
        }
        SameValues(d)
        if (item.linked.isNotEmpty()) Supporting("${item.linked.size + 1} reviews are about this record. A choice above normally settles all of them; the outcome says so before you confirm.")
    }
}

@Composable
internal fun Supporting(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = LocalAppRoles.current.supporting)

@Composable
internal fun Labelled(label: String, lines: List<String>) = Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(label, style = MaterialTheme.typography.labelLarge, color = LocalAppRoles.current.accentText)
    lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun Comparisons(item: ReviewItem, d: ReviewDetail) {
    var all by rememberSaveable(item.id) { mutableStateOf(false) }
    val many = d.comparisons.size > 1
    val shown = if (all) d.comparisons else d.comparisons.take(FEW_RECORDS)
    shown.forEach { c ->
        val absent = c.present.any { !it }
        if (absent) AppGroup(if (many) c.title else "The two versions") {
            c.present.forEachIndexed { i, present -> row(leading = false) { ContentRow {
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Text(d.origins[i], style = MaterialTheme.typography.labelLarge, color = LocalAppRoles.current.accentText)
                    if (!present) Text(if (d.origins[i] == "On this device now") "This ${noun(c.token.substringBefore('/'))} is deleted" else "Deleted this ${noun(c.token.substringBefore('/'))}", style = MaterialTheme.typography.bodyLarge)
                    else (c.different + c.same).filter { it.values[i] != ReviewText.NONE }.take(if (many) Int.MAX_VALUE else KEY_FIELDS).forEach { Text("${it.label}: ${it.values[i].replace("\n", ", ")}", style = MaterialTheme.typography.bodyMedium) }
                }
            } } }
        } else {
            if (c.different.isNotEmpty()) AppGroup(if (many) c.title else "What differs") {
                if (d.routines.size == d.origins.size && !many && c.different.any { it.key.startsWith("phase") })
                    row(leading = false) { ContentRow { RoutineBars(d) } }
                row(leading = false) { ContentRow {
                    CompareTable(d.origins, c.different)
                    if (c.different.any { it.label == ReviewText.IN_LIST }) Supporting("Archived means hidden from the list when you log. Past records keep it.", Modifier.testTag("archive-meaning"))
                } }
            }
            // Without any difference, this is all there is to see.
            if (c.different.isEmpty() && c.same.isNotEmpty()) AppGroup(if (many) c.title else "Both versions") {
                row(leading = false) { ContentRow { c.same.forEach { Pair(it.label, it.values.first()) } } }
            }
        }
    }
    if (shown.size < d.comparisons.size) SecondaryButton("Show all ${d.comparisons.size} records", { all = true }, Modifier.fillMaxWidth())
}

private const val FEW_RECORDS = 6
/** What identifies a record that another version deleted; the rest follows the choice. */
private const val KEY_FIELDS = 5

/** The values that do not help to choose, below the choice. */
@Composable
private fun SameValues(d: ReviewDetail) {
    val c = d.comparisons.singleOrNull() ?: return
    val i = c.present.indexOf(true)
    if (c.present.any { !it }) {
        val rest = (c.different + c.same).filter { i >= 0 && it.values[i] != ReviewText.NONE }.drop(KEY_FIELDS)
        if (rest.isNotEmpty()) AppGroup("More about it") { row(leading = false) { ContentRow { rest.forEach { Pair(it.label, it.values[i]) } } } }
    } else if (c.different.isNotEmpty() && c.same.isNotEmpty()) AppGroup("Same in both") {
        row(leading = false) { ContentRow { c.same.forEach { Pair(it.label, it.values.first()) } } }
    }
}

@Composable
internal fun Pair(label: String, value: String) = Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Supporting(label, Modifier.weight(0.42f))
    Text(value, Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium)
}

/**
 * Fields down, versions across. Columns sit side by side when each has at least 150 dp at this font size; otherwise every
 * value is stacked with its origin. A field is one spoken item: "Amount. This device: 130 mL. Other device: 125 mL".
 */
@Composable
internal fun CompareTable(origins: List<String>, rows: List<CompareRow>) {
    val font = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val side = maxWidth / origins.size >= 150.dp * font
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (side) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                origins.forEach { Text(it, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = LocalAppRoles.current.accentText) }
            }
            rows.forEach { row ->
                val spoken = row.label + ". " + origins.indices.joinToString(". ") { "${origins[it]}: ${oneLine(row.values[it]).replace("—", "none")}" }
                Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken; testTag = "compare-${row.key}" }) {
                    Supporting(row.label)
                    if (side) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.values.forEach { Text(it, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge) }
                    } else row.values.forEachIndexed { i, value ->
                        Text(origins[i], Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelLarge, color = LocalAppRoles.current.accentText)
                        Text(value, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

/** Each routine as a bar of its intervals. The table below says the same in words, so the bars are decorative for speech. */
@Composable
private fun RoutineBars(d: ReviewDetail) = Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(10.dp)) {
    val longest = d.routines.maxOf { r -> r.sumOf { it.second } }.coerceAtLeast(1)
    d.routines.forEachIndexed { i, routine ->
        Text(d.origins[i], style = MaterialTheme.typography.labelLarge, color = LocalAppRoles.current.accentText)
        Row(Modifier.fillMaxWidth(routine.sumOf { it.second }.toFloat().div(longest).coerceIn(0.05f, 1f)).height(18.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            routine.filter { it.second > 0 }.forEach { (pump, seconds) ->
                Box(Modifier.weight(seconds.toFloat()).fillMaxHeight().clip(RoundedCornerShape(4.dp))
                    .background(if (pump) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))
            }
        }
    }
    Supporting("Colored: pumping. Grey: rest.")
}

internal fun JSONObject.id(): String = getString("id")
