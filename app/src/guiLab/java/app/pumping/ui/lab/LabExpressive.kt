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
 * Material 3 Expressive qualification sample (material3 1.5.0, stable APIs only; no opt-in). Each section shows a
 * native Expressive component next to the lab component it could later replace. Values are local demo state:
 * nothing here changes the lab's own layout/palette selection or any app state.
 */
@Composable
internal fun ExpressivePage(lab: LabState, back: () -> Unit) {
    var expressiveTheme by remember { mutableStateOf(true) }
    LabPage("Material 3 Expressive", lab.scroll(LabRoute.EXPRESSIVE), back, subtitle = "Native components next to lab components") {
        StatusBanner(StatusKind.INFO, "Qualification sample",
            "material3 1.5.0 stable APIs. Nothing here replaces the lab's own components yet.")
        LabGroup("Theme wrapper") {
            row {
                SwitchRow("Expressive theme", expressiveTheme, { expressiveTheme = it },
                    summary = "Wrap the native samples in MaterialExpressiveTheme (same palette, expressive motion)",
                    icon = Icons.Outlined.AutoAwesome)
            }
        }
        // The current lab color scheme is kept, so only shapes, motion and component styling differ.
        val scheme = MaterialTheme.colorScheme
        val native: @Composable (@Composable () -> Unit) -> Unit = { content ->
            if (expressiveTheme) MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(),
                typography = MaterialTheme.typography, content = content)
            else MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, content = content)
        }

        Section("Connected choice", "Native connected toggle buttons vs the lab's segmented control")
        var choice by remember { mutableIntStateOf(0) }
        val options = listOf("Day", "Week", "Month")
        native { ConnectedToggleRow(options, choice) { choice = it } }
        Caption("Lab: SegmentedChoice (SingleChoiceSegmentedButtonRow)")
        SegmentedChoice(options, options[choice], { it }, { choice = options.indexOf(it) }, tag = "lab-choice")

        Section("Grouped rows", "Native SegmentedListItem vs the lab's segmented group (layout B)")
        native {
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                listOf("Synchronization" to "3 changes waiting", "Backup & data" to "Last backup today", "About" to "Version and licenses")
                    .forEachIndexed { i, (title, summary) ->
                        SegmentedListItem(
                            onClick = { lab.demo.lastOutcome = "Opened \"$title\" (sample only)." },
                            shapes = ListItemDefaults.segmentedShapes(i, 3),
                            modifier = Modifier.fillMaxWidth().testTag("native-row-$i"),
                            supportingContent = { Text(summary) },
                            trailingContent = { Icon(Icons.Outlined.ChevronRight, null) },
                        ) { Text(title) }
                    }
            }
        }
        Caption("Lab: LabGroup + NavRow, segmented style")
        CompositionLocalProvider(LocalLabStyle provides labStyle(LabLayout.SEGMENTED)) {
            LabGroup {
                row { NavRow("Synchronization", "3 changes waiting", Icons.Outlined.Sync, Accent.INFO) { lab.demo.lastOutcome = "Opened \"Synchronization\" (sample only)." } }
                row { NavRow("Backup & data", "Last backup today", Icons.Outlined.Backup, Accent.PRIMARY) { lab.demo.lastOutcome = "Opened \"Backup & data\" (sample only)." } }
                row { NavRow("About", "Version and licenses", Icons.Outlined.Info, Accent.NEUTRAL) { lab.demo.lastOutcome = "Opened \"About\" (sample only)." } }
            }
        }

        Section("Buttons", "Native shape-morphing buttons (press to see the shape change) vs lab buttons")
        native {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { lab.demo.lastOutcome = "Saved (sample only)." }, shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("native-primary")) { Text("Save") }
                OutlinedButton(onClick = { lab.demo.lastOutcome = "Exported (sample only)." }, shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp)) { Text("Export") }
            }
        }
        Caption("Lab: LabPrimaryButton / LabSecondaryButton")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LabPrimaryButton("Save", { lab.demo.lastOutcome = "Saved (sample only)." })
            LabSecondaryButton("Export", { lab.demo.lastOutcome = "Exported (sample only)." })
        }

        Section("Progress", "Native wavy indicator vs the lab's linear progress")
        var step by remember { mutableIntStateOf(1) }
        native {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sending changes · $step of 3", style = MaterialTheme.typography.bodyMedium)
                LinearWavyProgressIndicator(progress = { step / 3f }, modifier = Modifier.fillMaxWidth().testTag("native-wavy"))
            }
        }
        Caption("Lab: LabProgress")
        LabProgress("Sending changes · $step of 3", step, 3)
        LabTextButton("Advance demo progress", { step = step % 3 + 1 }, Icons.Outlined.SkipNext)

        Text(
            "Motion follows the system animation setting (Developer options / Remove animations). LoadingIndicator " +
                "and MaterialShapes are still experimental in 1.5.0 and are not used.",
            style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting,
        )
    }
}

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

/** Connected toggle buttons (ButtonGroupDefaults connected shapes), single selection. */
@Composable
private fun ConnectedToggleRow(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        options.forEachIndexed { i, label ->
            ToggleButton(
                checked = i == selected,
                onCheckedChange = { onSelect(i) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("native-toggle-$label"),
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
            ) {
                if (i == selected) { Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)) }
                Text(label, maxLines = 1)
            }
        }
    }
}
