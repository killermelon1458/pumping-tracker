package app.pumping.ui.shell

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.pumping.ui.foundation.AppGroup
import app.pumping.ui.foundation.AppPage
import app.pumping.ui.foundation.AppTheme
import app.pumping.ui.foundation.ChoiceGroup
import app.pumping.ui.foundation.ContentRow
import app.pumping.ui.foundation.GroupLayout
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
) {
    val v = appearance.value
    val all = listOf(SettingsSection("Display", listOf(appearanceEntry(identity, appearance, dark)))) + sections
    val pages = all.flatMap { it.entries }.filter { it.page != null }.associateBy { it.id }
    ShellBackHandler(state, rememberWindowSpace().twoPane)
    AppTheme(v.palette(identity), dark, v.layout, light = v.light, icons = v.icons) {
        // A Surface supplies the page's content color (onBackground) to titles and icons outside group cards.
        Surface(Modifier.fillMaxSize().testTag("settings"), color = MaterialTheme.colorScheme.background) {
            ListDetail(
                showDetail = state.settingsPage != null,
                list = { twoPane ->
                    // Two panes: the page beside the list is the chosen one, else the first (Appearance).
                    val shown = if (twoPane) state.settingsPage ?: APPEARANCE_PAGE else null
                    AppPage("Settings", rememberScrollState(), onBack = { state.closeSettings() }, backTag = "settings-back") {
                        all.forEach { section ->
                            AppGroup(section.title, footer = section.footer) {
                                section.entries.forEach { e ->
                                    row {
                                        NavRow(e.title, e.summary, e.icon, e.accent, tag = "settings-${e.id}", selected = e.id == shown) {
                                            if (e.action != null) e.action.invoke() else state.openPage(e.id)
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                detail = { twoPane ->
                    val entry = pages[state.settingsPage ?: APPEARANCE_PAGE] ?: pages.getValue(APPEARANCE_PAGE)
                    key(entry.id) { entry.page!!.invoke(if (twoPane) null else ({ state.openPage(null) })) }
                },
            )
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

/** The real, functional Appearance page. Every choice applies immediately and is reversible. */
@Composable
fun AppearancePage(identity: ShellIdentity, appearance: AppearanceController, dark: Boolean, onBack: (() -> Unit)?) {
    val v = appearance.value
    AppPage("Appearance", rememberScrollState(), onBack, backTag = "appearance-back") {
        val systemDark = isSystemInDarkTheme()
        AppGroup("Theme", footer = when (v.mode) {
            ThemeMode.SYSTEM -> "Follows Android's dark theme setting (now ${if (systemDark) "dark" else "light"})."
            ThemeMode.LIGHT -> "Always light."
            ThemeMode.DARK -> "Always dark. The default."
        }) {
            row(leading = false) { ContentRow {
                ChoiceGroup(ThemeMode.entries, v.mode, { if (it == ThemeMode.SYSTEM) "Follow system" else it.label }, appearance.setMode,
                    tag = "theme", tagKey = { it.name })
            } }
        }
        AppGroup("Color palette") {
            row(leading = false) { ContentRow {
                ChoiceGroup(ProductPalette.entries, v.palette ?: identity.defaultPalette, { it.label }, appearance.setPalette, tag = "palette", tagKey = { it.name })
            } }
        }
        // Light surfaces only matter while the app is light; the stored choice is kept while dark and returns with light.
        if (!dark) AppGroup("Light surface", footer = v.light.summary + ".") {
            row(leading = false) { ContentRow {
                ChoiceGroup(LightSurface.entries, v.light, { it.label }, appearance.setLight, tag = "light", tagKey = { it.name })
            } }
        }
        AppGroup("Group style", footer = v.layout.summary + ". Used by Settings now; other screens adopt it as they move to the shared components.") {
            row(leading = false) { ContentRow {
                ChoiceGroup(GroupLayout.entries, v.layout, { it.label }, appearance.setLayout, tag = "layout", tagKey = { it.name })
            } }
        }
        AppGroup("Icon style", footer = v.icons.summary + ".") {
            row(leading = false) { ContentRow {
                ChoiceGroup(IconStyle.entries, v.icons, { it.label }, appearance.setIcons, tag = "icons", tagKey = { it.name })
            } }
        }
    }
}

