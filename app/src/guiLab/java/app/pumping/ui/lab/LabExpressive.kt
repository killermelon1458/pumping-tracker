package app.pumping.ui.lab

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
 * Reference for the lab-wide Component style selection. Every sample below renders through the same wrappers the
 * rest of the lab uses, so it changes with the selection. Grouped rows are the one deliberate exception: the
 * owner prefers the lab's own groups, so native list items are shown here for comparison only.
 */
@Composable
internal fun ExpressivePage(lab: LabState, back: () -> Unit) {
    val d = lab.demo
    var choice by remember { mutableStateOf("Week") }
    var chips by remember { mutableStateOf(setOf("Pump")) }
    var field by remember { mutableStateOf("4.5") }
    var switch by remember { mutableStateOf(true) }
    var step by remember { mutableIntStateOf(1) }
    LabPage("Component comparison", lab.scroll(LabRoute.EXPRESSIVE), back, subtitle = "Current versus Native Expressive") {
        StatusBanner(StatusKind.INFO, "One selection for the whole lab",
            "Settings, Synchronization, the gallery, the Pump and Feeding previews, the log forms and the layout editor all " +
                "follow it. Material 3 1.5.0 is in use in both modes; Current keeps the 1.6.30-gui lab components.")
        ComponentStyleChoice(lab, tag = "compare-components")

        Section("What differs", "Native substitutions made by the shared wrappers")
        LabGroup {
            COMPARISON.forEach { (role, current, nativeText) ->
                row(leading = false) { ContentRow {
                    Text(role, style = MaterialTheme.typography.titleSmall)
                    Text("Current: $current", style = MaterialTheme.typography.bodyMedium, color = LocalLabRoles.current.supporting)
                    Text("Native: $nativeText", style = MaterialTheme.typography.bodyMedium,
                        color = if (nativeText.startsWith("Same")) LocalLabRoles.current.supporting else MaterialTheme.colorScheme.primary)
                } }
            }
        }

        Section("Live samples", "Showing: ${lab.components.label}")
        LabGroup { row(leading = false) { ContentRow {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                LabPrimaryButton("Save", { d.lastOutcome = "Save pressed (sample only)." })
                LabSecondaryButton("Export", { d.lastOutcome = "Export pressed (sample only)." })
                LabTextButton("Details", { d.lastOutcome = "Details pressed (sample only)." })
                LabIconButton(Icons.Outlined.Refresh, "Refresh", { d.lastOutcome = "Refresh pressed (sample only)." })
            }
            Text("Connected choice", style = MaterialTheme.typography.labelLarge)
            SegmentedChoice(listOf("Day", "Week", "Month"), choice, { it }, { choice = it }, tag = "compare-choice")
            Text("Several selections", style = MaterialTheme.typography.labelLarge)
            LabChoiceChips(listOf("Pump", "Feeding", "Stash"), { it in chips }, { c -> chips = if (c in chips) chips - c else chips + c }, tag = "compare-chip")
            LabTextField("Amount (oz)", field, { field = it }, "Exact amounts are kept", keyboard = androidx.compose.ui.text.input.KeyboardType.Decimal,
                error = if (field.toBigDecimalOrNull() == null) "Enter a number such as 4.5" else null)
            LabProgress("Sending changes · $step of 3", step, 3)
            LabTextButton("Advance progress", { step = step % 3 + 1 }, Icons.Outlined.SkipNext)
        } } }
        LabGroup { row { SwitchRow("Switch (same in both)", switch, { switch = it }, "Material Switch with a check on the thumb", Icons.Outlined.ToggleOn) } }

        Section("Grouped rows", "Kept custom in both modes: the owner prefers the lab's groups")
        Caption("Native SegmentedListItem, default styling")
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            SAMPLE_ROWS.forEachIndexed { i, (title, summary) ->
                SegmentedListItem(
                    onClick = { d.lastOutcome = "Opened \"$title\" (sample only)." },
                    shapes = ListItemDefaults.segmentedShapes(i, SAMPLE_ROWS.size),
                    modifier = Modifier.fillMaxWidth().testTag("native-row-$i"),
                    supportingContent = { Text(summary) },
                    trailingContent = { Icon(Icons.Outlined.ChevronRight, null) },
                ) { Text(title) }
            }
        }
        Caption("Native SegmentedListItem configured with lab colors, icons and gaps")
        val r = LocalLabRoles.current
        val t = LocalLabTokens.current
        Column(verticalArrangement = Arrangement.spacedBy(t.segmentGap)) {
            SAMPLE_ROWS.forEachIndexed { i, (title, summary) ->
                SegmentedListItem(
                    onClick = { d.lastOutcome = "Opened \"$title\" (sample only)." },
                    shapes = ListItemDefaults.segmentedShapes(i, SAMPLE_ROWS.size),
                    colors = ListItemDefaults.colors(containerColor = r.group),
                    modifier = Modifier.fillMaxWidth().testTag("native-configured-row-$i"),
                    leadingContent = { LeadingIcon(SAMPLE_ICONS[i], SAMPLE_ACCENTS[i]) },
                    supportingContent = { Text(summary, color = r.supporting) },
                    trailingContent = { Icon(Icons.Outlined.ChevronRight, null, tint = r.supporting) },
                ) { Text(title) }
            }
        }
        Caption("Lab group (current ${lab.layout.label} layout), used everywhere in both modes")
        LabGroup {
            SAMPLE_ROWS.forEachIndexed { i, (title, summary) ->
                row { NavRow(title, summary, SAMPLE_ICONS[i], SAMPLE_ACCENTS[i], tag = "lab-row-$i") { d.lastOutcome = "Opened \"$title\" (sample only)." } }
            }
        }
        Text(
            "Native list items fix their own corner radii, minimum heights and padding, and support only the segmented " +
                "arrangement; the continuous Flow and Harmony groups (inset dividers, one surface) have no native equivalent. " +
                "Motion follows the system animation setting. LoadingIndicator and MaterialShapes remain experimental in 1.5.0 and are not used.",
            style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting,
        )
    }
}

private val SAMPLE_ROWS = listOf("Synchronization" to "3 changes waiting", "Backup & data" to "Last backup today", "About" to "Version and licenses")
private val SAMPLE_ICONS = listOf(Icons.Outlined.Sync, Icons.Outlined.Backup, Icons.Outlined.Info)
private val SAMPLE_ACCENTS = listOf(Accent.INFO, Accent.SUCCESS, Accent.NEUTRAL)

/** Role, Current implementation, Native implementation. Kept in step with docs/gui/EXPRESSIVE_MIGRATION.md. */
internal val COMPARISON = listOf(
    Triple("Filled, outlined and text buttons", "Material buttons with fixed pill shapes", "Same buttons with Expressive shape morphing (ButtonDefaults.shapes) and motion"),
    Triple("Icon buttons", "Material IconButton", "IconButton with Expressive press shapes (IconButtonDefaults.shapes)"),
    Triple("Connected single choice", "SegmentedButton row", "Connected ToggleButtons (button group shapes); short labels show a check when selected"),
    Triple("Several selections", "FilterChips", "Separate ToggleButtons"),
    Triple("Text fields", "Outlined field, 16dp corners", "Filled TextField, Material default shape"),
    Triple("Progress", "LinearProgressIndicator", "LinearWavyProgressIndicator"),
    Triple("Theme and motion", "MaterialTheme, standard motion", "Same MaterialTheme with the expressive motion scheme (MotionScheme.expressive); same colors, type and shapes"),
    Triple("Switches, radio rows, checkboxes", "Material controls", "Same in both"),
    Triple("Grouped rows and settings rows", "Lab groups (Flow, Mosaic, Harmony)", "Same in both (owner preference; see below)"),
    Triple("Dialogs, acknowledgments, status chips and banners", "Shared lab wrappers", "Same wrappers; buttons inside them follow the selection"),
)

@Composable
private fun Section(title: String, detail: String) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = LocalLabRoles.current.heading, modifier = Modifier.semantics { heading() })
        Text(detail, style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
    }
}

@Composable
private fun Caption(text: String) =
    Text(text, style = MaterialTheme.typography.labelMedium, color = LocalLabRoles.current.supporting)
