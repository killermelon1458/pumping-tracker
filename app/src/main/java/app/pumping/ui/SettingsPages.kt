package app.pumping.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.Composable
import app.pumping.PumpViewModel
import app.pumping.data.Settings
import app.pumping.ui.foundation.*

/*
 * Settings pages for features that previously lived only on Profile (followup 16 CP6). Each page calls the same handler
 * as Profile ("OG Profile"): PreferenceActions for preferences, and the existing BackupControls and
 * ObservabilityControls (unchanged logic, dialogs and confirmations) for data and diagnostics.
 */

/** Units, time format and history display: the same keys Profile writes, through [PreferenceActions]. */
@Composable
fun UnitsPage(s: Settings, prefs: PreferenceActions, onBack: (() -> Unit)?) {
    AppPage("Units & time format", rememberScrollState(), onBack, backTag = "units-back") {
        AppGroup("Entry units", footer = "The unit each form starts in. Stored quantities are not changed.") {
            PreferenceActions.INPUT_UNITS.forEach { unit ->
                row { ChoiceRow(unit.label.removeSuffix(" Input Units"), null, Icons.Outlined.Straighten, Accent.PRIMARY) {
                    ChoiceGroup(PreferenceActions.UNITS, unit.value(s), { it }, { prefs.inputUnit(unit.key, it) },
                        tag = "units-${unit.key}")
                } }
            }
        }
        AppGroup("Display", footer = "Switching display units never changes saved records.") {
            row { ChoiceRow("Display units", null, Icons.Outlined.Visibility, Accent.ALT) {
                ChoiceGroup(PreferenceActions.UNITS, s.displayUnit, { it }, prefs::displayUnit, tag = "units-display")
            } }
            row { ChoiceRow("Time format", null, Icons.Outlined.Schedule, Accent.INFO) {
                ChoiceGroup(listOf("12h", "24h"), if (s.clock24) "24h" else "12h", { it }, { prefs.clock24(it == "24h") }, tag = "units-clock")
            } }
            row { SwitchRow("Time between pumps", s.intervals, prefs::intervals,
                "Show the time since the previous pump or feed in history", Icons.Outlined.Timelapse, Accent.SUCCESS) }
        }
    }
}

/** Backup & restore: Profile's backup controls, unchanged (import preview, Merge/Replace safety, exports). */
@Composable
fun BackupPage(vm: PumpViewModel, onBack: (() -> Unit)?) {
    AppPage("Backup & restore", rememberScrollState(), onBack, backTag = "backup-back") {
        BackupControls(vm)
    }
}

/** Diagnostics: Profile's observability controls, unchanged (debug mode, saving and clearing with confirmation). */
@Composable
fun DiagnosticsPage(vm: PumpViewModel, onBack: (() -> Unit)?) {
    AppPage("Diagnostics", rememberScrollState(), onBack, backTag = "diagnostics-back") {
        ObservabilityControls(vm)
    }
}
