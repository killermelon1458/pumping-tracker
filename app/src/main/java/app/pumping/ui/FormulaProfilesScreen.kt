package app.pumping.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocalDrink
import app.pumping.PumpViewModel
import app.pumping.data.*
import app.pumping.ui.foundation.*

@Composable
fun FormulaSelector(profiles: List<FormulaProfile>, selected: String?, original: String?, change: (String?) -> Unit) {
    var menu by remember {mutableStateOf(false)}
    val profile=profiles.find{it.id==selected}
    Box {
        OutlinedButton({menu=true},Modifier.fillMaxWidth().testTag("formula-selector"),enabled=LocalEditorInteraction.current) {
            Text(profile?.let{it.name+if(it.archived)" (archived)" else ""} ?: "Unspecified formula")
        }
        DropdownMenu(menu,{menu=false}) {
            DropdownMenuItem(text={Text("Unspecified formula")},onClick={change(null);menu=false},modifier=Modifier.testTag("formula-none"))
            profiles.filter{!it.archived || it.id==original}.forEach { p ->
                DropdownMenuItem(text={Text(p.name+if(p.archived)" (archived)" else "")},onClick={change(p.id);menu=false},modifier=Modifier.testTag("formula-option-${p.id}"))
            }
        }
    }
}

/** How the formula manager reads and writes: the repository's existing formula functions. */
class FormulaActions(
    val launch: (suspend () -> Unit) -> Unit,
    val save: suspend (FormulaProfile) -> Unit,
    val archive: suspend (id: String, archived: Boolean) -> Unit,
    val delete: suspend (id: String) -> Unit,
)

@Composable
fun FormulaManager(vm: PumpViewModel, close: () -> Unit, choose: ((String) -> Unit)? = null) {
    val profiles by vm.formulas.collectAsStateWithLifecycle()
    val conflicts by vm.syncConflicts.collectAsStateWithLifecycle()
    val undecided = remember(conflicts) { conflicts.recordConflictIds() }
    var review by rememberSaveable { mutableStateOf<String?>(null) }
    FormulaManagerContent(profiles, remember(vm) {
        FormulaActions(vm::launch, { vm.repo.saveFormula(it) }, { id, a -> vm.repo.archiveFormula(id, a) }, { vm.repo.deleteFormula(it) })
    }, close, undecided, { review = it }, choose)
    review?.let { ProfileReview(vm, it) { review = null } }
}

/**
 * My formulas (followup 17 CP5): the same structure as My pumps. [choose] (from a feeding editor) adds "Use" to active
 * formulas. Same records and repository calls as before; names recorded on feedings never change.
 */
@Composable
fun FormulaManagerContent(profiles: List<FormulaProfile>, actions: FormulaActions, close: () -> Unit,
    undecided: Map<String, String> = emptyMap(), onReview: (String) -> Unit = {}, choose: ((String) -> Unit)? = null) {
    val nav = rememberManagerNav()
    if (nav.sub != null) {
        val existing = profiles.find { it.id == nav.editing }
        if (nav.adding || existing != null) key(nav.sub) { FormulaProfileEditor(existing, actions, nav) }
        else AppPage("Edit formula", rememberScrollState(), nav.finish) { Text("Loading formula…") }
        return
    }
    if (!nav.inSettings) BackHandler(onBack = close)
    AppPage("My formulas", rememberScrollState(), close, backTag = "formulas-back") {
        AppGroup("Active formulas",
            footer = "Archive hides a formula from new feedings. Feedings keep their recorded formula names, and you can restore it.") {
            row { AddRow("Add new formula", if (profiles.isEmpty()) "Only a name is required" else null, "formula-add") { nav.open(ManagerNav.ADD) } }
            profiles.filter { !it.archived }.forEach { p -> row { FormulaRow(p, actions, nav, undecided["formula_profiles/${p.id}"], onReview, choose) } }
        }
        val archived = profiles.filter { it.archived }
        if (archived.isNotEmpty()) AppGroup("Archived formulas",
            footer = "Not offered for new feedings. Names recorded on feedings stay unchanged. Restore a formula to offer it again.") {
            archived.forEach { p -> row { FormulaRow(p, actions, nav, undecided["formula_profiles/${p.id}"], onReview, null) } }
        }
    }
}

@Composable
private fun FormulaRow(p: FormulaProfile, actions: FormulaActions, nav: ManagerNav, review: String?, onReview: (String) -> Unit, choose: ((String) -> Unit)?) {
    if (review != null) {
        val open = { onReview(review) }
        ItemRow(p.name, UNDECIDED_IN_LIST, Icons.Outlined.LocalDrink, Accent.WARNING, "formula-profile-${p.id}",
            listOfNotNull(choose?.let { RowAction("Use", "formula-use-${p.id}", "Use ${p.name}") { it(p.id) } },
                RowAction("Review", "formula-review-${p.id}", "Review ${p.name}", open)), "Review", open)
        return
    }
    val edit = { nav.open(ManagerNav.EDIT + p.id) }
    ItemRow(p.name, listOf(p.brand, p.variant).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { null },
        Icons.Outlined.LocalDrink, if (p.archived) Accent.NEUTRAL else Accent.PRIMARY, "formula-profile-${p.id}",
        listOfNotNull(
            choose?.let { RowAction("Use", "formula-use-${p.id}", "Use ${p.name}") { it(p.id) } },
            RowAction("Edit", "formula-edit-${p.id}", "Edit ${p.name}", edit),
            RowAction(if (p.archived) "Restore" else "Archive", "formula-archive-${p.id}",
                if (p.archived) "Restore ${p.name}" else "Archive ${p.name}. Feedings keep its name.") {
                actions.launch { actions.archive(p.id, !p.archived) }
            },
        ), onClick = edit)
}

@androidx.compose.runtime.Immutable
data class FormulaDraft(val name: String, val brand: String, val variant: String, val notes: String)

private val FormulaDraftSaver = androidx.compose.runtime.saveable.Saver<FormulaDraft, Any>(
    save = { arrayListOf(it.name, it.brand, it.variant, it.notes) },
    restore = { @Suppress("UNCHECKED_CAST") (it as List<String>).let { v -> FormulaDraft(v[0], v[1], v[2], v[3]) } },
)

fun formulaErrors(d: FormulaDraft): Map<String, String> =
    if (d.name.isBlank()) mapOf("name" to "Enter a formula name") else emptyMap()

@Composable
private fun FormulaProfileEditor(existing: FormulaProfile?, actions: FormulaActions, nav: ManagerNav) {
    val id = rememberSaveable { existing?.id ?: newId() }
    val initial = remember { FormulaDraft(existing?.name ?: "", existing?.brand ?: "", existing?.variant ?: "", existing?.notes ?: "") }
    val draft = rememberFormDraft(initial, FormulaDraftSaver, ::formulaErrors)
    val guard = rememberSaveGuard()
    val back = app.pumping.ui.shell.guardedLeave(draft.dirty, nav.close)
    var deleting by rememberSaveable { mutableStateOf(false) }
    val d = draft.draft
    AppPage(if (existing == null) "New formula" else "Edit formula", rememberScrollState(), back, backTag = "formula-editor-back") {
        AppGroup("Formula") {
            row(leading = false) { ContentRow {
                AppTextField("Formula name", d.name, { v -> draft.update("name") { it.copy(name = v) } },
                    error = draft.visibleError("name"), tag = "Formula name")
            } }
        }
        AppGroup("Optional details") {
            row(leading = false) { ContentRow {
                AppTextField("Formula brand (optional)", d.brand, { v -> draft.update { it.copy(brand = v) } }, tag = "Formula brand (optional)")
                AppTextField("Variant (optional)", d.variant, { v -> draft.update { it.copy(variant = v) } }, tag = "Variant (optional)")
                AppTextField("Formula notes (optional)", d.notes, { v -> draft.update { it.copy(notes = v) } }, lines = 3, tag = "Formula notes (optional)")
            } }
        }
        PrimaryButton("Save", {
            guard.run {
                if (!draft.attemptSave()) false else {
                    val value = draft.draft
                    actions.launch {
                        var ok = false
                        try {
                            actions.save((existing ?: FormulaProfile(id = id, name = value.name.trim()))
                                .copy(name = value.name.trim(), brand = value.brand.trim(), variant = value.variant.trim(), notes = value.notes))
                            ok = true
                        } finally { guard.completed(ok) }
                        draft.committed(value)
                        nav.finish()
                    }
                    null
                }
            }
        }, Modifier.fillMaxWidth().testTag("formula-save"), busy = guard.saving)
        if (existing != null) DangerZone {
            row(leading = false) { ContentRow {
                DestructiveButton("Delete formula profile", { deleting = true }, Modifier.fillMaxWidth().testTag("formula-delete"))
            } }
        }
    }
    if (deleting) AppDialog("Delete formula profile?", { deleting = false }, listOf(
        DialogAction("Keep", ActionKind.SECONDARY) { deleting = false },
        DialogAction("Delete", ActionKind.DESTRUCTIVE) { deleting = false; actions.launch { actions.delete(id); nav.finish() } },
    ), tag = "formula-delete-dialog") {
        Text("Historical feedings keep their recorded formula names and consumed amounts. The profile will not be offered for new feedings.")
    }
}
