package app.pumping.ui.shell

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Interests
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.WarningAmber
import app.pumping.ui.foundation.Accent
import app.pumping.ui.foundation.ChoiceRow
import app.pumping.ui.foundation.GroupStyleChoice
import app.pumping.ui.foundation.InfoRow
import app.pumping.ui.foundation.LightSurfaceRows
import app.pumping.ui.foundation.PaletteSwatches
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import app.pumping.ui.foundation.DiscardDialog
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.pumping.ui.foundation.AppGroup
import app.pumping.ui.foundation.AppPage
import app.pumping.ui.foundation.AppTheme
import app.pumping.ui.foundation.ChoiceGroup
import app.pumping.ui.foundation.ContentRow
import app.pumping.ui.foundation.GroupLayout
import app.pumping.ui.foundation.SwitchRow
import app.pumping.ui.foundation.IconStyle
import app.pumping.ui.foundation.ProductPalette
import app.pumping.ui.foundation.LightSurface
import app.pumping.ui.foundation.ListDetail
import app.pumping.ui.foundation.NavRow
import app.pumping.ui.foundation.ThemeMode
import app.pumping.ui.foundation.rememberWindowSpace

/**
 * Settings: the list of sections, and the page chosen from it. One pane on phones (list, then page); list and page
 * side by side when the window is wide enough (≥ 700dp measured), opening on Appearance. Opening Settings or any
 * page only reads preferences; only an explicit choice writes one.
 */
@Composable
internal fun SettingsHost(
    identity: ShellIdentity,
    state: ShellState,
    appearance: AppearanceController,
    dark: Boolean,
    sections: List<SettingsSection>,
    lead: List<SettingsSection> = emptyList(),
) {
    val v = appearance.value
    val all = lead + listOf(SettingsSection("Display", listOf(appearanceEntry(identity, appearance, dark)))) + sections
    val pages = all.flatMap { it.entries }.filter { it.page != null }.associateBy { it.id }
    ShellBackHandler(state, rememberWindowSpace().twoPane)
    AppTheme(v.palette(identity), dark, v.layout, light = v.light, icons = v.icons) {
        // A Surface supplies the page's content color (onBackground) to titles and icons outside group cards.
        Surface(Modifier.fillMaxSize().testTag("settings"), color = MaterialTheme.colorScheme.background) {
          androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val selected = state.settingsPage?.let { pages[it] }
            val whole = selected?.ownsPanes == true &&
                app.pumping.ui.foundation.twoPaneFits(maxWidth, androidx.compose.ui.platform.LocalDensity.current.fontScale)
            if (whole) {
                // The page shows its own list and detail across the Settings area; its Back returns to the Settings list.
                val scope = remember(state) { SettingsPageScope(state, true) }
                // System Back matches the page's Back: to the Settings list (its own selection is not a history).
                androidx.activity.compose.BackHandler { state.leave { state.openPage(null) } }
                CompositionLocalProvider(LocalSettingsPage provides scope) {
                    Box(Modifier.fillMaxSize().testTag("settings-whole-page")) {
                        key(selected!!.id) { selected.page!!.invoke { state.leave { state.openPage(null) } } }
                    }
                }
            } else ListDetail(
                showDetail = state.settingsPage != null,
                list = { twoPane ->
                    // Two panes: the page beside the list is the chosen one, else the first (Appearance).
                    val shown = if (twoPane) state.settingsPage ?: APPEARANCE_PAGE else null
                    AppPage("Settings", rememberScrollState(), onBack = { state.leave { state.closeSettings() } }, backTag = "settings-back") {
                        all.forEach { section ->
                            AppGroup(section.title, footer = section.footer) {
                                section.entries.forEach { e ->
                                    row {
                                        val change = e.onCheckedChange
                                        if (change != null) Box(Modifier.testTag("settings-${e.id}")) {
                                            SwitchRow(e.title, e.checked, change, e.summary, e.icon, e.accent)
                                        } else NavRow(e.title, e.summary, e.icon, e.accent, tag = "settings-${e.id}", selected = e.id == shown) {
                                            // Re-choosing the shown page keeps it (and any nested detail) as it is.
                                            if (e.action != null) state.leave(e.action)
                                            else if (e.id != shown) state.leave { state.openPage(e.id) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                detail = { twoPane ->
                    val entry = pages[state.settingsPage ?: APPEARANCE_PAGE] ?: pages.getValue(APPEARANCE_PAGE)
                    val scope = remember(state, twoPane) { SettingsPageScope(state, twoPane) }
                    // Every page, legacy-hosted or new, renders here: beside the list on two panes, alone on one.
                    CompositionLocalProvider(LocalSettingsPage provides scope) {
                        key(entry.id) { entry.page!!.invoke(if (twoPane) null else ({ state.leave { state.openPage(null) } })) }
                    }
                },
            )
          }
            if (state.pendingLeave != null) DiscardDialog({ state.keepEditing() }, { state.confirmLeave() }, tag = "settings-discard")
        }
    }
}

private fun appearanceEntry(identity: ShellIdentity, appearance: AppearanceController, dark: Boolean) = SettingsEntry(
    APPEARANCE_PAGE, "Appearance",
    listOf(
        when (appearance.value.mode) { ThemeMode.SYSTEM -> "Follow system"; ThemeMode.LIGHT -> "Light"; ThemeMode.DARK -> "Dark" },
        appearance.value.palette(identity).label,
        if (dark) null else appearance.value.light.label + " surface",
        appearance.value.layout.label + " groups",
    ).filterNotNull().joinToString(" · "),
    Icons.Outlined.Palette,
    page = { onBack -> AppearancePage(identity, appearance, dark, onBack) },
)

/**
 * The real, functional Appearance page. Every choice applies immediately and is reversible, and the page demonstrates
 * itself: its own groups, icons and controls take the chosen mode, palette, surface, group style and icon style. The
 * Preview group holds example rows only; they do nothing and are labelled as such.
 */
@Composable
fun AppearancePage(identity: ShellIdentity, appearance: AppearanceController, dark: Boolean, onBack: (() -> Unit)?) {
    val v = appearance.value
    val palette = v.palette(identity)
    AppPage("Appearance", rememberScrollState(), onBack, backTag = "appearance-back") {
        val systemDark = isSystemInDarkTheme()
        AppGroup("Display") {
            row { ChoiceRow("Display mode", when (v.mode) {
                ThemeMode.SYSTEM -> "Follows Android's dark theme setting (now ${if (systemDark) "dark" else "light"})"
                ThemeMode.LIGHT -> "Always light"
                ThemeMode.DARK -> "Always dark"
            }, Icons.Outlined.DarkMode, Accent.PRIMARY) {
                ChoiceGroup(ThemeMode.entries, v.mode, { if (it == ThemeMode.SYSTEM) "Follow system" else it.label }, appearance.setMode,
                    tag = "theme", tagKey = { it.name })
            } }
            row { ChoiceRow("Color palette", "Accent colors for the whole app" +
                if (v.palette == null) " · ${identity.defaultPalette.label} is ${identity.name}'s default" else "",
                Icons.Outlined.Palette, Accent.ALT) {
                PaletteSwatches(palette, dark, appearance.setPalette)
            } }
        }
        // Light surfaces only matter while the app is light; the stored choice is kept while dark and returns with light.
        if (!dark) AppGroup("Light surface", footer = "Shown while the app is light.") {
            row(leading = false) { ContentRow { LightSurfaceRows(v.light, palette, appearance.setLight) } }
        }
        AppGroup("Layout", footer = v.layout.summary + ". Settings uses it now; other screens adopt it as they move to the shared components.") {
            row { ChoiceRow("Group style", "How rows are grouped on a page", Icons.Outlined.Dashboard, Accent.INFO) {
                GroupStyleChoice(v.layout, appearance.setLayout)
            } }
            row { ChoiceRow("Icon style", v.icons.summary, Icons.Outlined.Interests, Accent.SUCCESS) {
                ChoiceGroup(IconStyle.entries, v.icons, { it.label }, appearance.setIcons, tag = "icons", tagKey = { it.name })
            } }
        }
        AppGroup("Preview", footer = "Example rows only. They show the current choices and do nothing.") {
            row { InfoRow("Example · reminder", "Every 3 h", Icons.Outlined.Notifications, Accent.PRIMARY) }
            row { InfoRow("Example · storage", "Fridge 4 d", Icons.Outlined.AcUnit, Accent.ALT) }
            row { InfoRow("Example · backup", "Saved", Icons.Outlined.CheckCircle, Accent.SUCCESS) }
            row { InfoRow("Example · warning", "Due soon", Icons.Outlined.WarningAmber, Accent.WARNING) }
        }
    }
}

/**
 * Hosts an existing full-screen sheet (its own header, form and Back handling) as a Settings page, so it renders in
 * the detail pane beside the list instead of covering the window (PT-0040). [content] receives the close callback:
 * on one pane it returns to the list, on two panes to the default page. Readable width is capped.
 */
@Composable
fun HostedSheetPage(tag: String, content: @Composable (close: () -> Unit) -> Unit) {
    val page = LocalSettingsPage.current
    val close: () -> Unit = { page?.done() }
    Surface(Modifier.fillMaxSize().testTag("hosted-$tag"), color = MaterialTheme.colorScheme.background) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = androidx.compose.ui.Alignment.TopCenter,
        ) {
            androidx.compose.foundation.layout.Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) { content(close) }
        }
    }
}
