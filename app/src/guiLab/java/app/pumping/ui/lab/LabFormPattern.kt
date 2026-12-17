package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/** Synthetic record for the form-pattern demonstration (no real pump profiles are read or written). */
data class DemoProfile(val name: String = "", val capacity: String = "", val notes: String = "")

val DemoProfileSaver: Saver<DemoProfile, Any> = listSaver({ listOf(it.name, it.capacity, it.notes) }, { DemoProfile(it[0], it[1], it[2]) })

fun validateDemoProfile(p: DemoProfile): Map<String, String> = buildMap {
    if (p.name.isBlank()) put("name", "Enter a name")
    val c = p.capacity.trim()
    if (c.isNotEmpty() && (c.toBigDecimalOrNull() == null || c.toBigDecimal().signum() <= 0)) put("capacity", "Enter a positive number such as 5")
}

/**
 * The shared form contract (GUI_STANDARD.md goal 3) on a synthetic form: draft separate from saved values, field
 * messages after editing or a save attempt, decimal keyboard, Discard confirmation, single save, saved-state drafts.
 */
@Composable
internal fun FormPatternPage(lab: LabState, back: () -> Unit) {
    val saved = lab.demo.formSaves
    val draft = rememberFormDraft(DemoProfile(), DemoProfileSaver, ::validateDemoProfile)
    val guard = rememberSaveGuard()
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding().testTag("form-pattern")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) { DemoBadge() }
        AdaptivePane {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FormScaffold("Pump profile", draft, guard, onClose = back, onSave = { p -> saved += p; back(); true }, tag = "demo-form") {
                    AppTextField("Name", draft.draft.name, { v -> draft.update("name") { it.copy(name = v) } },
                        error = draft.visibleError("name"), tag = "demo-name")
                    AppTextField("Capacity (oz, optional)", draft.draft.capacity, { v -> draft.update("capacity") { it.copy(capacity = v) } },
                        helper = "Decimal keyboard; validated as you type once edited", error = draft.visibleError("capacity"),
                        keyboard = KeyboardType.Decimal, tag = "demo-capacity")
                    AppTextField("Notes", draft.draft.notes, { v -> draft.update("notes") { it.copy(notes = v) } }, lines = 3, tag = "demo-notes")
                    Text(if (draft.dirty) "Unsaved changes" else "No changes", style = MaterialTheme.typography.bodySmall,
                        color = LocalAppRoles.current.supporting, modifier = Modifier.testTag("demo-dirty"))
                    Text("Saved in this demo: ${saved.size}", style = MaterialTheme.typography.bodySmall,
                        color = LocalAppRoles.current.supporting, modifier = Modifier.testTag("demo-saved-count"))
                }
            }
        }
    }
}
