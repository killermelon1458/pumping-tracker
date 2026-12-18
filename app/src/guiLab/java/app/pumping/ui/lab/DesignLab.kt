package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/** The two development surfaces opened from Settings → Development (GUI development build only). */
enum class LabEntry(val root: LabRoute) { GALLERY(LabRoute.GALLERY), PLAYGROUND(LabRoute.PLAYGROUND) }

/** The app's real appearance, read only. The gallery and playground render in it, so real changes show here too. */
@Immutable
data class LabAppearance(
    val palette: ProductPalette, val dark: Boolean, val layout: GroupLayout, val light: LightSurface, val icons: IconStyle,
)

/**
 * Development gallery and tracking playground. Everything shown is simulated: no control reads or writes the app's
 * settings, records, synchronization runtime, authorization, relay, reminders or files. Each opens at its own root and
 * Back from that root closes it, returning to Settings: there is no nested Settings inside.
 */
@Composable
fun DesignLab(appearance: LabAppearance, entry: LabEntry, close: () -> Unit) {
    val lab = remember(entry) { LabState.get().also { it.enter(entry.root) } }
    AppTheme(appearance.palette, appearance.dark, appearance.layout, lab.density, appearance.light, appearance.icons) {
        // The lab is a full-screen dialog window: give its system bars icons that contrast with the theme.
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !appearance.dark
                    isAppearanceLightNavigationBars = !appearance.dark
                }
            }
        }
        Surface(Modifier.fillMaxSize().testTag("design-lab"), color = MaterialTheme.colorScheme.background) {
            BackHandler { if (!lab.back()) close() }
            val back = { if (!lab.back()) close() }
            when (lab.route) {
                LabRoute.GALLERY -> GalleryPage(lab, back)
                LabRoute.FORM_DEMO -> FormPatternPage(lab, back)
                LabRoute.PLAYGROUND -> PlaygroundPage(lab, back)
                LabRoute.PUMP_PREVIEW -> TrackingPreviewPage(lab, feeding = false, back)
                LabRoute.FEEDING_PREVIEW -> TrackingPreviewPage(lab, feeding = true, back)
                LabRoute.PUMP_LOG -> PumpLogPage(lab, back)
                LabRoute.FEEDING_LOG -> FeedingLogPage(lab, back)
                LabRoute.PUMP_TIMER -> PumpTimerPage(lab, back)
                LabRoute.PUMP_REMINDER -> PumpReminderPage(lab, back)
                LabRoute.FEEDING_REMINDER -> FeedingReminderPage(lab, back)
            }
            OutcomeDialog(lab)
        }
    }
}

/** Simulated outcome of a demo action: makes clear nothing real happened. */
@Composable
private fun OutcomeDialog(lab: LabState) {
    val outcome = lab.demo.lastOutcome ?: return
    AppDialog("Demo only", { lab.demo.lastOutcome = null },
        listOf(DialogAction("OK", ActionKind.PRIMARY) { lab.demo.lastOutcome = null }),
        icon = Icons.Outlined.Science, tag = "demo-outcome") {
        Text(outcome)
        Text("Nothing in the app, its records, keys or the relay was changed.", style = MaterialTheme.typography.bodySmall,
            color = LocalAppRoles.current.supporting)
    }
}

/** Tracking playground root: the app's real Pump and Feeding screens over synthetic records, with working demo forms. */
@Composable
private fun PlaygroundPage(lab: LabState, close: () -> Unit) {
    LabPage("Tracking playground", lab.scroll(LabRoute.PLAYGROUND), close, subtitle = "Synthetic records · simulated") {
        StatusBanner(StatusKind.INFO, "Simulation",
            "Real tracking screens over synthetic records. Nothing reaches the app's records, reminders, notifications, sync or settings.")
        AppGroup("Screens") {
            row { NavRow("Pump preview", "Real Pump screen, demo timer, log and reminder", Icons.Outlined.WaterDrop, Accent.PRIMARY,
                tag = "nav-Pump preview") { lab.open(LabRoute.PUMP_PREVIEW) } }
            row { NavRow("Feeding preview", "Real Feeding screen, demo log and reminder", Icons.Outlined.ChildCare, Accent.PRIMARY,
                tag = "nav-Feeding preview") { lab.open(LabRoute.FEEDING_PREVIEW) } }
        }
        AppGroup("Not yet on the shared components", footer = "The real tracking screens and log editors still use their earlier " +
            "cards and colors; group and icon styles reach them when they migrate (a later, separately approved step).") {
            row { InfoRow("Tracking screens and editors", "Legacy", Icons.Outlined.Info, Accent.NEUTRAL) }
        }
        AppGroup { row(leading = false) { ContentRow {
            SecondaryButton("Reset demo records", { lab.resetDemo() }, Modifier.fillMaxWidth(), icon = Icons.Outlined.RestartAlt)
        } } }
    }
}
