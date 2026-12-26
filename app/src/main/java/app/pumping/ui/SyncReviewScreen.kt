package app.pumping.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pumping.PumpViewModel
import app.pumping.data.*
import app.pumping.sync.*
import app.pumping.ui.review.ConflictReviewPage
import app.pumping.ui.review.ReviewSource
import kotlinx.coroutines.flow.flowOf
import org.json.JSONArray
import org.json.JSONObject

fun bagLabel(bag:Bag,all:List<Bag>):String {
    if(all.count{it.number==bag.number}<2)return "#${bag.number}"
    val origin=bag.originId.ifEmpty{historicalOrigin(bag.id)}
    val suffix=if(all.count{it.number==bag.number && it.originId.ifEmpty{historicalOrigin(it.id)}==origin}>1)" · ${syncHash(bag.id).take(6)}" else ""
    return "#${bag.number} · ${if(origin.startsWith("history-"))"History" else "Device"} ${syncHash(origin).take(6)}$suffix"
}
/**
 * Conflict review for every entry point (docs/gui/CONFLICT_REVIEW.md): Settings, the header count, a record's badge
 * ([focus]) and the return from a correction. [manualRecord] opens the record's editor to settle the review there.
 */
@Composable
fun SyncReviewScreen(vm:PumpViewModel,s:Settings,focus: String? = null, onBack: (() -> Unit)?, manualRecord:(String,String,String)->Unit) {
    val conflicts by vm.syncConflicts.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val peer by remember(context) { syncDeviceNameSource(context)?.pairedName ?: flowOf(null) }.collectAsStateWithLifecycle(null)
    val correct by rememberUpdatedState(manualRecord)
    val source = remember(vm) {
        ReviewSource(vm.repo::readReviews, vm.repo::previewReview, vm.repo::resolveReview, vm.repo::reportReviewFailure) { table, id, review -> correct(table, id, review) }
    }
    ConflictReviewPage(conflicts, s, peer, source, focus, onBack)
}

internal fun List<SyncConflict>.recordConflictIds(): Map<String, String> = buildMap {
    this@recordConflictIds.forEach { conflict ->
        val affected = JSONArray(conflict.bags)
        for (index in 0 until affected.length()) {
            putIfAbsent("bags/${affected.getString(index)}", conflict.id)
        }
        val rows = JSONObject(conflict.data).optJSONArray("rows") ?: return@forEach
        for (index in 0 until rows.length()) {
            val entry = rows.getJSONObject(index)
            val row = SyncRow.from(entry.optJSONObject("change") ?: entry)
            val (_, values) = SyncRows.clauses(row.table, row.key)
            if (values.size == 1) putIfAbsent("${row.table}/${values[0]}", conflict.id)
        }
    }
}

/** Said wherever a saved pump or formula with an open review is listed or chosen (followup 24, PT-0053). */
internal const val UNDECIDED_IN_LIST = "Needs review. One version is shown until you decide."
internal const val UNDECIDED_IN_EDITOR = "This one has a review waiting. You can use it meanwhile."

/** Opens the review of a saved pump or formula over its list. */
@Composable
internal fun ProfileReview(vm: PumpViewModel, focus: String, close: () -> Unit) {
    val s by vm.settings.collectAsStateWithLifecycle()
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PumpingFoundationTheme(s) { Surface(Modifier.fillMaxSize().systemBarsPadding()) {
            SyncReviewScreen(vm, s, focus, close) { _, _, _ -> close(); vm.error.value = "Open Settings, then Conflict review, to correct a pump or feed by hand." }
        } }
    }
}

@Composable
internal fun RecordConflictWarning(onReview: () -> Unit) {
    IconButton(onReview) {
        Icon(Icons.Outlined.Warning, contentDescription = "Review synchronization conflict",
            tint = MaterialTheme.colorScheme.error)
    }
}
