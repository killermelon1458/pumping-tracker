package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * The adopted component standard (docs/gui/GUI_STANDARD.md §2), read-only. Every sample renders through the shared
 * foundation wrappers the real Settings uses: there is no second implementation to compare against any more.
 * Older exact APKs (1.6.30-gui, 1.6.32-gui) remain the visual history of the Current/Native comparison.
 */
@Composable
internal fun ExpressivePage(lab: LabState, back: () -> Unit) {
    val d = lab.demo
    var choice by remember { mutableStateOf("Week") }
    var surface by remember { mutableStateOf(LightSurface.STANDARD) }
    var long by remember { mutableStateOf(LONG_LABELS[0]) }
    var six by remember { mutableStateOf("2 h") }
    var chips by remember { mutableStateOf(setOf("Pump")) }
    var field by remember { mutableStateOf("4.5") }
    var switch by remember { mutableStateOf(true) }
    var step by remember { mutableIntStateOf(1) }
    LabPage("Component standard", lab.scroll(LabRoute.EXPRESSIVE), back, subtitle = "One implementation per role") {
        StatusBanner(StatusKind.INFO, "Native where practical, custom where preferred",
            "Buttons, connected choices, fields and progress are native Material 3 Expressive through shared wrappers. " +
                "Grouped rows, dialogs and status patterns stay custom by owner preference.")
        Section("Roles", "Wrapper and implementation for each semantic role")
        AppGroup {
            STANDARD.forEach { (role, wrapper, impl) ->
                row(leading = false) { ContentRow {
                    Text(role, style = MaterialTheme.typography.titleSmall)
                    Text(wrapper, style = MaterialTheme.typography.bodyMedium, color = LocalAppRoles.current.accentText)
                    Text(impl, style = MaterialTheme.typography.bodyMedium, color = LocalAppRoles.current.supporting)
                } }
            }
        }
        Section("Live samples", "The shared wrappers, in the current palette, theme and layout")
        AppGroup { row(leading = false) { ContentRow {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                PrimaryButton("Save", { d.lastOutcome = "Save pressed (sample only)." })
                SecondaryButton("Export", { d.lastOutcome = "Export pressed (sample only)." })
                AppTextButton("Details", { d.lastOutcome = "Details pressed (sample only)." })
                AppIconButton(Icons.Outlined.Refresh, "Refresh", { d.lastOutcome = "Refresh pressed (sample only)." })
            }
            Text("Connected choice: three short options", style = MaterialTheme.typography.labelLarge)
            ChoiceGroup(listOf("Day", "Week", "Month"), choice, { it }, { choice = it }, tag = "standard-choice")
            Text("Connected choice: four options (Light surface)", style = MaterialTheme.typography.labelLarge)
            ChoiceGroup(LightSurface.entries, surface, { it.label }, { surface = it }, tag = "standard-light", tagKey = { it.name })
            Text("Connected choice: long translated labels", style = MaterialTheme.typography.labelLarge)
            ChoiceGroup(LONG_LABELS, long, { it }, { long = it }, tag = "standard-long")
            Text("Connected choice: six options", style = MaterialTheme.typography.labelLarge)
            ChoiceGroup(listOf("1 h", "1.5 h", "2 h", "2.5 h", "3 h", "4 h"), six, { it }, { six = it }, tag = "standard-six")
            Text("Several selections", style = MaterialTheme.typography.labelLarge)
            MultiChoice(listOf("Pump", "Feeding", "Stash"), { it in chips }, { c -> chips = if (c in chips) chips - c else chips + c }, tag = "standard-chip")
            AppTextField("Amount (oz)", field, { field = it }, "Exact amounts are kept", keyboard = androidx.compose.ui.text.input.KeyboardType.Decimal,
                error = if (field.toBigDecimalOrNull() == null) "Enter a number such as 4.5" else null)
            AppProgress("Sending changes · $step of 3", step, 3)
            AppTextButton("Advance progress", { step = step % 3 + 1 }, Icons.Outlined.SkipNext)
        } } }
        AppGroup { row { SwitchRow("Switch", switch, { switch = it }, "Native Switch in a custom row, with a check on the thumb", Icons.Outlined.ToggleOn) } }
        Text("Motion follows the system animation setting. LoadingIndicator and MaterialShapes remain experimental in Material 3 1.5.0 and are not used.",
            style = MaterialTheme.typography.bodySmall, color = LocalAppRoles.current.supporting)
    }
}

/** Synthetic long labels (German-length words) for layout stress; not product strings. */
internal val LONG_LABELS = listOf("Standardeinstellung", "Benachrichtigungen", "Automatisch")

/** Role, wrapper, implementation. Kept in step with docs/gui/GUI_STANDARD.md §2. */
internal val STANDARD = listOf(
    Triple("Buttons", "PrimaryButton · SecondaryButton · AppTextButton · DestructiveButton", "Native M3 Expressive buttons (ButtonDefaults.shapes)"),
    Triple("Icon button", "AppIconButton", "Native IconButton (IconButtonDefaults.shapes)"),
    Triple("Single choice", "ChoiceGroup", "Native connected ToggleButtons; measured row → wrapped row → grid → list"),
    Triple("Several selections", "MultiChoice", "Native ToggleButtons in a flow"),
    Triple("Text input", "AppTextField", "Native filled TextField"),
    Triple("Progress", "AppProgress", "Native LinearWavyProgressIndicator"),
    Triple("Switch, radio, checkbox rows", "SwitchRow · RadioRows · AckRow", "Native controls in custom rows"),
    Triple("Groups and rows", "AppGroup · NavRow · ChoiceRow · InfoRow · ContentRow", "Custom: Flow, Mosaic, Harmony (owner preference)"),
    Triple("Dialogs", "AppDialog · DialogAction · DiscardDialog", "Custom hierarchy (owner preference)"),
    Triple("Status", "StatusChip · StatusBanner · PrerequisiteNote", "Custom, fixed semantic status roles"),
    Triple("Forms", "FormDraft · FormScaffold · SaveGuard", "Shared contract (goal 3)"),
    Triple("Adaptive containers", "WindowSpace · AdaptivePane · ListDetail", "Plain Compose constraints (goal 2)"),
)

@Composable
private fun Section(title: String, detail: String) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = LocalAppRoles.current.heading, modifier = Modifier.semantics { heading() })
        Text(detail, style = MaterialTheme.typography.bodySmall, color = LocalAppRoles.current.supporting)
    }
}

@Composable
private fun Caption(text: String) =
    Text(text, style = MaterialTheme.typography.labelMedium, color = LocalAppRoles.current.supporting)
