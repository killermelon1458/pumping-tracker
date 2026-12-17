package app.pumping.ui.foundation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/*
 * Standard form behavior (docs/gui/GUI_STANDARD.md, goal 3).
 *  - The draft is separate from the committed (initial) value; dirty = draft != initial.
 *  - Field messages show after a save attempt or once the field has been edited.
 *  - Cancel/Back on a dirty form asks to discard; on a clean form it closes.
 *  - SaveGuard runs a save once until it finishes.
 *  - Drafts live in saved instance state (rememberSaveable): they survive rotation, resizing, auxiliary pickers,
 *    backgrounding and system-initiated process recreation. No durable store is written by the form layer.
 */

@Stable
class FormDraft<T>(initial: T, draft: T, private val validator: (T) -> Map<String, String>, attempted: Boolean = false,
                   touched: Set<String> = emptySet()) {
    var initial by mutableStateOf(initial); private set
    var draft by mutableStateOf(draft); private set
    var attempted by mutableStateOf(attempted); private set
    private val touchedFields = mutableStateListOf<String>().apply { addAll(touched) }
    val touched: Set<String> get() = touchedFields.toSet()
    val dirty: Boolean get() = draft != initial
    val errors: Map<String, String> get() = validator(draft)
    val valid: Boolean get() = errors.isEmpty()

    /** The message to show for [field] now: only after an attempt to save or once the user has edited it. */
    fun visibleError(field: String): String? = if (attempted || field in touchedFields) errors[field] else null

    fun update(field: String? = null, change: (T) -> T) {
        draft = change(draft)
        if (field != null && field !in touchedFields) touchedFields += field
    }

    /** Marks a save attempt; returns true when the draft is valid and may be committed. */
    fun attemptSave(): Boolean { attempted = true; return valid }

    /** After a successful save the committed value becomes the new initial value (the form is clean again). */
    fun committed(value: T = draft) { initial = value; draft = value; attempted = false; touchedFields.clear() }

    fun discard() { draft = initial; attempted = false; touchedFields.clear() }

    companion object {
        fun <T> saver(value: Saver<T, Any>, validator: (T) -> Map<String, String>): Saver<FormDraft<T>, Any> = listSaver(
            save = { listOf(with(value) { save(it.initial) }, with(value) { save(it.draft) }, it.attempted, ArrayList(it.touchedFields)) },
            restore = {
                @Suppress("UNCHECKED_CAST")
                FormDraft(value.restore(it[0]!!)!!, value.restore(it[1]!!)!!, validator, it[2] as Boolean, (it[3] as List<String>).toSet())
            },
        )
    }
}

/** A draft held in saved instance state. [value] saves T as Bundle-compatible values (no durable storage). */
@Composable
fun <T> rememberFormDraft(initial: T, value: Saver<T, Any>, validate: (T) -> Map<String, String>): FormDraft<T> =
    rememberSaveable(saver = FormDraft.saver(value, validate)) { FormDraft(initial, initial, validate) }

/**
 * Runs a save at most once. While a save runs, and after one succeeds (the form is finished and closing), further
 * taps are ignored. [run]'s block returns true when it committed, false when nothing was saved (invalid input or a
 * handled failure), which unlocks the guard so the user can correct and retry. Asynchronous saves return null and
 * call [completed] later.
 */
@Stable
class SaveGuard {
    var saving by mutableStateOf(false); private set
    var saved by mutableStateOf(false); private set
    fun run(save: () -> Boolean?) {
        if (saving || saved) return
        saving = true
        save()?.let { completed(it) }
    }
    fun completed(success: Boolean) { saving = false; saved = success }
}

@Composable
fun rememberSaveGuard() = remember { SaveGuard() }

/** "Discard changes?" — the standard confirmation for leaving a dirty form. */
@Composable
fun DiscardDialog(onKeepEditing: () -> Unit, onDiscard: () -> Unit, tag: String = "discard-dialog") {
    AppDialog("Discard changes?", onKeepEditing, listOf(
        DialogAction("Keep editing", ActionKind.SECONDARY, onClick = onKeepEditing),
        DialogAction("Discard", ActionKind.DESTRUCTIVE, onClick = onDiscard),
    ), tag = tag) {
        Text("Your changes on this form have not been saved.", style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Standard form frame: Cancel · title · Save in one bar, content below. Back and Cancel confirm before discarding a
 * dirty draft. Save is always reachable while not saving; validation messages explain what is missing.
 */
@Composable
fun <T> FormScaffold(
    title: String,
    draft: FormDraft<T>,
    guard: SaveGuard,
    onClose: () -> Unit,
    /** Commits the draft; true when saved (the caller normally closes the form), false when it could not be saved. */
    onSave: (T) -> Boolean,
    modifier: Modifier = Modifier,
    saveLabel: String = "Save",
    tag: String = "form",
    content: @Composable ColumnScope.() -> Unit,
) {
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val cancel = { if (draft.dirty) confirmDiscard = true else onClose() }
    BackHandler(onBack = cancel)
    Column(modifier.fillMaxWidth().testTag(tag)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            AppTextButton("Cancel", cancel)
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            PrimaryButton(saveLabel, {
                guard.run { if (draft.attemptSave()) onSave(draft.draft).also { ok -> if (ok) draft.committed() } else false }
            }, busy = guard.saving, enabled = !guard.saved)
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
    if (confirmDiscard) DiscardDialog({ confirmDiscard = false }, { confirmDiscard = false; draft.discard(); onClose() }, "$tag-discard")
}
