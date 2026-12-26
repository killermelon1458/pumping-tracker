package app.pumping.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WaterDrop
import app.pumping.PumpViewModel
import app.pumping.data.*
import app.pumping.ui.foundation.*

@Composable
fun PumpSelector(profiles: List<PumpProfile>, selected: String?, original: String?, change: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val selectedProfile = profiles.find { it.id == selected }
    val label = selectedProfile?.let { it.nickname + if (it.archived) " (archived)" else "" } ?: "Unspecified"
    Text("Pump", style = MaterialTheme.typography.labelLarge)
    Box {
        OutlinedButton({ expanded = true }, Modifier.fillMaxWidth().testTag("pump-selector").semantics {
            contentDescription = "Pump: $label"
        }) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem(text = { Text("Unspecified") }, onClick = { change(null); expanded = false }, modifier = Modifier.testTag("pump-option-none"))
            profiles.filter { !it.archived || it.id == original }.forEach { p ->
                DropdownMenuItem(text = { Text(p.nickname + if (p.archived) " (archived)" else "") },
                    onClick = { change(p.id); expanded = false }, modifier = Modifier.testTag("pump-option-${p.id}"))
            }
        }
    }
}

/** How the pump manager reads and writes: the repository's existing pump functions. */
class PumpActions(
    val launch: (suspend () -> Unit) -> Unit,
    val save: suspend (PumpProfile) -> Unit,
    val archive: suspend (id: String, archived: Boolean) -> Unit,
)

@Composable
fun PumpManager(vm: PumpViewModel, close: () -> Unit) {
    val profiles by vm.pumps.collectAsStateWithLifecycle()
    val conflicts by vm.syncConflicts.collectAsStateWithLifecycle()
    val undecided = remember(conflicts) { conflicts.recordConflictIds() }
    var review by rememberSaveable { mutableStateOf<String?>(null) }
    PumpManagerContent(profiles, remember(vm) { PumpActions(vm::launch, { vm.repo.savePumpProfile(it) }, { id, a -> vm.repo.archivePumpProfile(id, a) }) }, close, undecided) { review = it }
    review?.let { ProfileReview(vm, it) { review = null } }
}

/**
 * My pumps (followup 17 CP5): compact rows with Edit and Archive, a whole-row "Add new pump", the archive consequence
 * stated beside the action, and the editor as a nested page. Same records and repository calls as before.
 */
@Composable
fun PumpManagerContent(profiles: List<PumpProfile>, actions: PumpActions, close: () -> Unit,
    /** Open reviews by "table/id"; such a pump offers its review instead of changes. */
    undecided: Map<String, String> = emptyMap(), onReview: (String) -> Unit = {}) {
    val nav = rememberManagerNav()
    if (nav.sub != null) {
        val existing = profiles.find { it.id == nav.editing }
        if (nav.adding || existing != null) androidx.compose.runtime.key(nav.sub) { PumpProfileEditor(existing, profiles, actions, nav) }
        else AppPage("Edit pump", rememberScrollState(), nav.finish) { Text("Loading pump…") }
        return
    }
    if (!nav.inSettings) BackHandler(onBack = close)
    AppPage("My pumps", rememberScrollState(), close, backTag = "pumps-back") {
        AppGroup("Active pumps",
            footer = "Choose a pump when logging. Archive hides a pump from new sessions; past sessions keep it, and you can restore it.") {
            row { AddRow("Add new pump", if (profiles.isEmpty()) "Brand and model are optional" else null, "pump-add") { nav.open(ManagerNav.ADD) } }
            profiles.filter { !it.archived }.forEach { p -> row { PumpRow(p, actions, nav, undecided["pump_profiles/${p.id}"], onReview) } }
        }
        val archived = profiles.filter { it.archived }
        if (archived.isNotEmpty()) AppGroup("Archived pumps",
            footer = "Not offered when logging. Past sessions stay linked to them. Restore a pump to offer it again.") {
            archived.forEach { p -> row { PumpRow(p, actions, nav, undecided["pump_profiles/${p.id}"], onReview) } }
        }
    }
}

@Composable
private fun PumpRow(p: PumpProfile, actions: PumpActions, nav: ManagerNav, review: String?, onReview: (String) -> Unit) {
    if (review != null) {
        val open = { onReview(review) }
        ItemRow(p.nickname, UNDECIDED_IN_LIST, Icons.Outlined.WaterDrop, Accent.WARNING, "pump-profile-${p.id}",
            listOf(RowAction("Review", "pump-review-${p.id}", "Review ${p.nickname}", open)), "Review", open)
        return
    }
    val edit = { nav.open(ManagerNav.EDIT + p.id) }
    val toggle = RowAction(if (p.archived) "Restore" else "Archive", "pump-archive-${p.id}",
        if (p.archived) "Restore ${p.nickname}" else "Archive ${p.nickname}. Past sessions keep it.") {
        actions.launch { actions.archive(p.id, !p.archived) }
    }
    ItemRow(p.nickname, listOf(p.type.label, p.customType, p.brand, p.model).filter { it.isNotBlank() }.joinToString(" · "),
        Icons.Outlined.WaterDrop, if (p.archived) Accent.NEUTRAL else Accent.PRIMARY, "pump-profile-${p.id}",
        listOf(RowAction("Edit", "pump-edit-${p.id}", "Edit ${p.nickname}", edit), toggle), onClick = edit)
}

@androidx.compose.runtime.Immutable
data class PumpDraft(val type: PumpType, val customType: String, val nickname: String, val customized: Boolean,
                     val brand: String, val model: String, val notes: String)

private val PumpDraftSaver = androidx.compose.runtime.saveable.Saver<PumpDraft, Any>(
    save = { arrayListOf(it.type.name, it.customType, it.nickname, it.customized.toString(), it.brand, it.model, it.notes) },
    restore = { @Suppress("UNCHECKED_CAST") (it as List<String>).let { v ->
        PumpDraft(PumpType.valueOf(v[0]), v[1], v[2], v[3].toBoolean(), v[4], v[5], v[6]) } },
)

/** A typed nickname may not be blank; the suggested one never is. */
fun pumpErrors(d: PumpDraft): Map<String, String> =
    if (d.customized && d.nickname.isBlank()) mapOf("nickname" to "Enter a nickname") else emptyMap()

@Composable
private fun PumpProfileEditor(existing: PumpProfile?, profiles: List<PumpProfile>, actions: PumpActions, nav: ManagerNav) {
    val id = rememberSaveable { existing?.id ?: newId() }
    val initial = remember {
        PumpDraft(existing?.type ?: PumpType.STATIONARY, existing?.customType ?: "", existing?.nickname ?: "", existing != null,
            existing?.brand ?: "", existing?.model ?: "", existing?.notes ?: "")
    }
    val draft = rememberFormDraft(initial, PumpDraftSaver, ::pumpErrors)
    val guard = rememberSaveGuard()
    val back = app.pumping.ui.shell.guardedLeave(draft.dirty, nav.close)
    val d = draft.draft
    val displayName = if (d.customized) d.nickname else suggestedPumpNickname(d.type, d.brand, d.customType, profiles.filter { it.id != id })
    AppPage(if (existing == null) "New pump" else "Edit pump", rememberScrollState(), back, backTag = "pump-editor-back") {
        AppGroup("Pump") {
            row(leading = false) { ChoiceRow("Pump type") {
                ChoiceGroup(PumpType.entries, d.type, { it.label }, { v -> draft.update { it.copy(type = v) } }, tag = "pump-type", tagKey = { it.name })
            } }
            row(leading = false) { ContentRow {
                if (d.type == PumpType.OTHER) AppTextField("Custom type (optional)", d.customType, { v -> draft.update { it.copy(customType = v) } },
                    tag = "Custom type (optional)")
                AppTextField("Nickname", displayName, { v -> draft.update("nickname") { it.copy(nickname = v, customized = true) } },
                    error = draft.visibleError("nickname"), helper = if (d.customized) null else "Suggested from the type and brand",
                    tag = "Nickname")
            } }
        }
        AppGroup("Optional details") {
            row(leading = false) { ContentRow {
                AppTextField("Brand (optional)", d.brand, { v -> draft.update { it.copy(brand = v) } }, tag = "Brand (optional)")
                AppTextField("Model (optional)", d.model, { v -> draft.update { it.copy(model = v) } }, tag = "Model (optional)")
                AppTextField("Pump notes (optional)", d.notes, { v -> draft.update { it.copy(notes = v) } }, lines = 3, tag = "Pump notes (optional)")
            } }
        }
        PrimaryButton("Save", {
            guard.run {
                if (!draft.attemptSave()) false else {
                    val value = draft.draft
                    val name = displayName.trim()
                    actions.launch {
                        var ok = false
                        try {
                            actions.save(PumpProfile(id, value.type, name, if (value.type == PumpType.OTHER) value.customType.trim() else "",
                                value.brand.trim(), value.model.trim(), value.notes, existing?.archived ?: false))
                            ok = true
                        } finally { guard.completed(ok) }
                        draft.committed(value)
                        nav.finish()
                    }
                    null
                }
            }
        }, Modifier.fillMaxWidth().testTag("pump-save"), busy = guard.saving)
    }
}
