package app.pumping.ui.review

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.LocalDrink
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import app.pumping.R
import app.pumping.data.Settings
import app.pumping.sync.*
import app.pumping.ui.foundation.*
import app.pumping.ui.shell.LocalSettingsPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the page needs from the repository. [load] and [preview] store nothing. */
class ReviewSource(
    val load: suspend () -> ReviewSet,
    val preview: suspend (review: String, ReviewAction) -> ReviewPreview,
    val resolve: suspend (review: String, ReviewAction, ReviewOutcome) -> Unit,
    /** Records in diagnostics that something unexpected went wrong, without any content. */
    val failed: () -> Unit = {},
    /** Opens the record's editor to settle the review with corrected values. */
    val correct: (table: String, id: String, review: String) -> Unit,
)

internal class LoadedReviews(val set: ReviewSet, val text: ReviewText, val items: List<ReviewItem>)

/**
 * Conflict review (docs/gui/CONFLICT_REVIEW.md): the one implementation behind Settings, the header count, record badges
 * and the return from an editor. In Settings the selected item is the page's nested route; elsewhere the page keeps it.
 * [focus] opens one review directly, and Back then leaves the page.
 */
@Composable
fun ConflictReviewPage(conflicts: List<SyncConflict>, s: Settings, peerName: String?, source: ReviewSource, focus: String?, onBack: (() -> Unit)?) {
    val page = LocalSettingsPage.current
    var local by rememberSaveable(focus) { mutableStateOf(focus) }
    var direct by rememberSaveable(focus) { mutableStateOf(focus != null) }
    val selected = if (page != null) page.sub else local
    fun open(id: String?) { direct = false; if (page != null) { if (id == null) page.finishSub() else page.openSub(id) } else local = id }

    var loaded by remember { mutableStateOf<LoadedReviews?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(conflicts, s, peerName, attempt) {
        try {
            loaded = withContext(Dispatchers.Default) {
                val set = source.load()
                val text = ReviewText(s, set.records, peerName)
                // Every item is worked out here, so one that cannot be shown fails here and not while the page is drawn.
                LoadedReviews(set, text, reviewItems(set, text)).also { l -> l.items.forEach { detailOf(it, l) } }
            }
            unreadable = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { source.failed(); loaded = null; unreadable = true }
    }
    if (unreadable && conflicts.isNotEmpty()) {
        if (page == null && onBack != null) BackHandler { onBack() }
        AppPage("Conflict review", rememberScrollState(), onBack, subtitle = "Synchronization", backTag = "conflicts-back") {
            StatusBanner(StatusKind.WARNING, "These items could not be opened", "Nothing was changed, and your records are safe. Every item still waits for you.",
                "Try again") { attempt++ }
        }
        return
    }
    // Outlives the open item: storing a choice removes the review, which can take its page away before the result is reported.
    val scope = rememberCoroutineScope()
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    // What the open item is about, so a review whose ID changes with its records is followed instead of lost.
    var subjects by rememberSaveable { mutableStateOf("") }
    val state = loaded?.takeIf { l -> conflicts.isEmpty() || l.set.reviews.isNotEmpty() }
    val found = state?.items?.find { selected != null && it.covers(selected) }
    val moved = if (found == null && selected != null && subjects.isNotEmpty()) state?.items?.find { it.review.subjects.toString() == subjects } else null
    LaunchedEffect(found) { if (found != null) subjects = found.review.subjects.toString() }

    val leaveDetail: () -> Unit = { if (direct && onBack != null) onBack() else open(null) }
    if (page == null) BackHandler { if (selected != null && !(direct && onBack != null)) open(null) else onBack?.invoke() }

    if (conflicts.isEmpty() && selected == null) { // nothing to show beside the list
        ReviewList(true, state, null, notice, onBack) {}
        return
    }
    ListDetail(
        showDetail = selected != null,
        list = { twoPane ->
            val shown = if (twoPane) found ?: moved ?: state?.items?.firstOrNull().takeIf { selected == null } else null
            ReviewList(conflicts.isEmpty(), state, shown?.id, notice, onBack) { notice = null; subjects = ""; open(it) }
        },
        detail = { twoPane ->
            val item = found ?: moved ?: if (selected == null) state?.items?.firstOrNull() else null
            val back = if (twoPane) null else leaveDetail
            when {
                state == null && conflicts.isNotEmpty() -> AppPage("Conflict review", rememberScrollState(), back, backTag = "review-back") { AppProgress("Opening…") }
                item != null -> key(item.id) {
                    ReviewDetailPage(item, state!!, source, scope, back, changed = moved != null) { done -> notice = done; subjects = ""; open(null) }
                }
                selected != null -> AppPage("Conflict review", rememberScrollState(), back, backTag = "review-back") {
                    StatusBanner(StatusKind.SUCCESS, "This item is settled", "It was decided here or on your other device. There is nothing to do.")
                }
                else -> AppPage("", rememberScrollState(), null) {}
            }
        },
    )
}

@Composable
private fun ReviewList(empty: Boolean, state: LoadedReviews?, shown: String?, notice: String?, onBack: (() -> Unit)?, onOpen: (String) -> Unit) {
    Box(Modifier.testTag("sync-conflicts")) {
        AppPage("Conflict review", rememberScrollState(), onBack, subtitle = "Synchronization", backTag = "conflicts-back") {
            if (notice != null) StatusBanner(StatusKind.SUCCESS, "Done", notice)
            when {
                empty -> AppGroup { row { InfoRow("No unresolved conflicts", "", Icons.Outlined.CheckCircle, Accent.SUCCESS) } }
                state == null -> AppProgress("Opening…")
                else -> {
                    Text("These records disagree. Nothing is lost while they wait, so you can decide when it suits you.",
                        style = MaterialTheme.typography.bodyMedium, color = LocalAppRoles.current.supporting)
                    AppGroup("${state.items.size} to review") {
                        state.items.forEach { item -> row { ReviewRow(item, item.id == shown) { onOpen(item.id) } } }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewRow(item: ReviewItem, selected: Boolean, onClick: () -> Unit) {
    val lines = listOfNotNull(item.context.ifBlank { null }, item.reason, item.effect)
    NavRow(item.title, lines.joinToString("\n"), item.icon(), if (item.held) Accent.WARNING else item.accent(), tag = "conflict-${item.id}", selected = selected, onClick = onClick)
}

@Composable
internal fun ReviewItem.icon(): ImageVector = when {
    review.kind == ReviewKind.BACKUP || review.kind == ReviewKind.RESTORE -> Icons.Outlined.SettingsBackupRestore
    review.kind == ReviewKind.DUPLICATE_RECORDS -> Icons.Outlined.ContentCopy
    else -> when (review.subjects.firstOrNull()?.substringBefore('/')) {
        "feedings" -> ImageVector.vectorResource(R.drawable.ic_feeding_bottle)
        "bags" -> Icons.Outlined.AcUnit
        "formula_profiles" -> Icons.Outlined.LocalDrink
        "shared_journey" -> Icons.Outlined.Flag
        else -> Icons.Outlined.WaterDrop
    }
}

private fun ReviewItem.accent() = when (review.subjects.firstOrNull()?.substringBefore('/')) {
    "bags" -> Accent.ALT; "formula_profiles", "shared_journey" -> Accent.INFO; else -> Accent.PRIMARY
}
