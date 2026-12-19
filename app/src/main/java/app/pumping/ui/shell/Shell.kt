package app.pumping.ui.shell

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.view.WindowCompat
import app.pumping.ui.foundation.Accent
import app.pumping.ui.foundation.GroupLayout
import app.pumping.ui.foundation.IconStyle
import app.pumping.ui.foundation.LocalIconStyle
import app.pumping.ui.foundation.LightSurface
import app.pumping.ui.foundation.LocalAppRoles
import app.pumping.ui.foundation.LocalAppTokens
import app.pumping.ui.foundation.LocalGroupTreatment
import app.pumping.ui.foundation.ProductPalette
import app.pumping.ui.foundation.ProvideWindowSpace
import app.pumping.ui.foundation.ThemeMode
import app.pumping.ui.foundation.UiDensity
import app.pumping.ui.foundation.appRoles
import app.pumping.ui.foundation.appTokens
import app.pumping.ui.foundation.currentScreensColorScheme
import app.pumping.ui.foundation.groupTreatment

/*
 * Reusable application shell (docs/gui/GUI_STANDARD.md, goal 1). It knows nothing about pumping, feeding or stash:
 * a product supplies its identity, palette, destinations and Settings entries; the shell owns navigation between
 * destinations, Back, Settings routing, adaptive Settings layout and application of the appearance preferences.
 */

/**
 * Product identity. [defaultPalette] is the product's build-time default color palette (Pumping: pink). The user may
 * choose another palette in Appearance; with no stored choice, the product default applies.
 */
@Immutable
data class ShellIdentity(val name: String, val defaultPalette: ProductPalette)

enum class DestinationAccent { PRIMARY, SECONDARY }

/**
 * One top-level destination. [id] is a stable identifier: it keys saved navigation and per-destination state and is
 * the key for future visibility and order preferences, so it is never renamed or reused. Order is list order.
 */
@Immutable
class ShellDestination(
    val id: String,
    val label: String,
    val icon: @Composable () -> Unit,
    val accent: DestinationAccent = DestinationAccent.PRIMARY,
    val content: @Composable (ShellScope) -> Unit,
)

/** The user's appearance choices, from the product's one authoritative store. */
@Immutable
data class AppearanceChoice(
    val mode: ThemeMode = ThemeMode.DARK,
    val layout: GroupLayout = GroupLayout.HYBRID,
    val light: LightSurface = LightSurface.STANDARD,
    /** Null: no stored choice, so the product's default palette applies. */
    val palette: ProductPalette? = null,
    val icons: IconStyle = IconStyle.COLORFUL,
) {
    fun dark(systemDark: Boolean) = when (mode) { ThemeMode.SYSTEM -> systemDark; ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    fun palette(identity: ShellIdentity) = palette ?: identity.defaultPalette
}

/** Reads and writes appearance through the product's store. The shell never keeps a second copy. */
@Immutable
class AppearanceController(
    val value: AppearanceChoice,
    val setMode: (ThemeMode) -> Unit,
    val setLayout: (GroupLayout) -> Unit,
    val setLight: (LightSurface) -> Unit,
    val setPalette: (ProductPalette) -> Unit = {},
    val setIcons: (IconStyle) -> Unit = {},
)

/**
 * A Settings row supplied by the product. Exactly one of [page] (a page the shell shows, beside the list on wide
 * windows), [action] (opens an existing feature) or [onCheckedChange] (an inline on/off preference showing [checked])
 * is set. Rows must lead somewhere real: no placeholders.
 */
@Immutable
class SettingsEntry(
    val id: String,
    val title: String,
    val summary: String?,
    val icon: ImageVector,
    val accent: Accent = Accent.PRIMARY,
    val action: (() -> Unit)? = null,
    val page: (@Composable (onBack: (() -> Unit)?) -> Unit)? = null,
    val checked: Boolean = false,
    val onCheckedChange: ((Boolean) -> Unit)? = null,
    /**
     * A page with its own list and detail (Terms & Privacy: document chooser and reader). On wide windows it takes the
     * whole Settings area (two panes, never three) and its Back returns to the Settings list; compact as usual.
     */
    val ownsPanes: Boolean = false,
) {
    init {
        require(listOfNotNull(action, page, onCheckedChange).size == 1) { "Settings entry $id needs exactly one of page, action or switch" }
    }
}

@Immutable
class SettingsSection(val title: String, val entries: List<SettingsEntry>, val footer: String? = null)

/**
 * Navigation state: the current destination and the Settings route (page and the nested detail inside it). The route
 * survives rotation and process death. A page with unsaved changes sets a leave guard; navigation away from it then
 * waits for "Discard changes?" (docs/gui/ADAPTIVE_SETTINGS.md §1.2).
 */
@Stable
class ShellState(initial: String, settingsOpen: Boolean = false, page: String? = null, sub: String? = null) {
    var current by mutableStateOf(initial); private set
    var settingsOpen by mutableStateOf(settingsOpen); private set
    /** Settings page shown; null is the Settings list (or, beside it, the first page on wide windows). */
    var settingsPage by mutableStateOf(page); private set
    /** Nested detail inside [settingsPage] (for example one pump's editor); null shows the page itself. */
    var settingsSub by mutableStateOf(sub); private set
    /** Set while the shown page or nested detail holds unsaved changes. Not saved: the page sets it again on recreation. */
    internal var leaveGuarded by mutableStateOf(false)
    /** Navigation waiting for the user to confirm discarding unsaved changes. */
    internal var pendingLeave by mutableStateOf<(() -> Unit)?>(null)

    fun select(id: String) { current = id; closeSettings() }
    fun openSettings(page: String? = null, sub: String? = null) { settingsOpen = true; settingsPage = page; settingsSub = sub }
    fun openPage(page: String?) { settingsPage = page; settingsSub = null }
    fun openSub(sub: String?) { settingsSub = sub }
    fun closeSettings() { settingsOpen = false; settingsPage = null; settingsSub = null }

    /** Runs [navigation] now, or after "Discard changes?" when the shown form has unsaved changes. */
    fun leave(navigation: () -> Unit) {
        if (leaveGuarded) pendingLeave = navigation else navigation()
    }

    internal fun confirmLeave() { val go = pendingLeave; pendingLeave = null; leaveGuarded = false; go?.invoke() }
    internal fun keepEditing() { pendingLeave = null }

    /**
     * Back inside Settings: a nested detail returns to its page; on one pane a page returns to the list; the list (or
     * the two-pane view) closes Settings, returning to the destination it was opened from. Unsaved changes are
     * confirmed first. Returns false when Settings is closed: Back then leaves the destinations to the system, exactly
     * as before the shell existed.
     */
    fun back(twoPane: Boolean): Boolean {
        if (!settingsOpen) return false
        leave {
            when {
                settingsSub != null -> settingsSub = null
                settingsPage != null && !twoPane -> settingsPage = null
                else -> closeSettings()
            }
        }
        return true
    }

    companion object {
        val Saver = listSaver<ShellState, Any?>(
            save = { listOf(it.current, it.settingsOpen, it.settingsPage, it.settingsSub) },
            restore = { ShellState(it[0] as String, it[1] as Boolean, it[2] as String?, it.getOrNull(3) as String?) },
        )
    }
}

/**
 * What a Settings page may ask of the shell, provided as [LocalSettingsPage] while the page is shown. One page
 * implementation serves both layouts: [twoPane] only says whether the list is beside it.
 */
@Stable
class SettingsPageScope internal constructor(private val state: ShellState, val twoPane: Boolean) {
    /** The nested detail shown inside this page, or null for the page itself. */
    val sub: String? get() = state.settingsSub
    /** Shows a nested detail in place of the page (never a third pane); Back returns to the page. */
    fun openSub(id: String) = state.leave { state.openSub(id) }
    /** Returns from a nested detail to its page (confirming unsaved changes). */
    fun closeSub() = state.leave { state.openSub(null) }
    /** A finished nested form returns to its page without asking (its changes were saved or discarded). */
    fun finishSub() { state.leaveGuarded = false; state.openSub(null) }
    /**
     * The page is finished (a form saved or was cancelled): one pane returns to the list; two panes show the
     * default page beside the list. Never asks: the caller has already saved or discarded.
     */
    fun done() { state.leaveGuarded = false; state.openPage(null) }
}

val LocalSettingsPage = staticCompositionLocalOf<SettingsPageScope?> { null }

/**
 * Marks the shown Settings page or nested detail as holding unsaved changes while [dirty]: Back, choosing another
 * Settings row or closing Settings then asks "Discard changes?" first. Outside Settings it does nothing.
 */
@Composable
fun SettingsLeaveGuard(dirty: Boolean) {
    val state = LocalShellState.current ?: return
    SideEffect { state.leaveGuarded = dirty }
    DisposableEffect(state) { onDispose { state.leaveGuarded = false } }
}

internal val LocalShellState = staticCompositionLocalOf<ShellState?> { null }

/**
 * Leaving a form: returns the callback for its Back/Cancel. Inside Settings the shell confirms unsaved changes
 * (through [SettingsLeaveGuard]) for every way of leaving; elsewhere (an overlay opened from a tracking tab) the form
 * confirms itself, for its Back control and system Back.
 */
@Composable
fun guardedLeave(dirty: Boolean, leave: () -> Unit): () -> Unit {
    val shell = LocalShellState.current
    if (shell != null && LocalSettingsPage.current != null) {
        SettingsLeaveGuard(dirty)
        // The page's own Back/Cancel asks too (the caller's [leave] may be unguarded, such as SettingsPageScope.done).
        return { shell.leave(leave) }
    }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val request = { if (dirty) confirm = true else leave() }
    BackHandler(onBack = request)
    if (confirm) app.pumping.ui.foundation.DiscardDialog({ confirm = false }, { confirm = false; leave() })
    return request
}

@Composable
fun rememberShellState(initial: String): ShellState = rememberSaveable(saver = ShellState.Saver) { ShellState(initial) }

/** What destination content may ask of the shell. */
@Stable
class ShellScope internal constructor(private val state: ShellState) {
    fun openSettings(page: String? = null) = state.openSettings(page)
    fun select(id: String) = state.select(id)

    /** The Settings entry for a destination's existing header row (no separate row is added). */
    @Composable
    fun SettingsAction() {
        IconButton({ state.openSettings() }, Modifier.testTag("settings-entry")) { Icon(Icons.Outlined.Settings, "Settings") }
    }
}

const val APPEARANCE_PAGE = "appearance"

/**
 * The application shell. [overlays] (the product's sheets and dialogs) are composed above both the destinations and
 * Settings, in the same theme, so an existing feature opened from Settings returns to Settings when it closes.
 */
@Composable
fun AppShell(
    identity: ShellIdentity,
    destinations: List<ShellDestination>,
    state: ShellState,
    appearance: AppearanceController,
    settings: List<SettingsSection>,
    /** Sections listed before the shell's Display section (Pumping: Profile, at the very top). */
    leadSettings: List<SettingsSection> = emptyList(),
    overlays: @Composable () -> Unit = {},
) {
    require(destinations.map { it.id }.toSet().size == destinations.size) { "destination IDs must be unique" }
    val dark = appearance.value.dark(isSystemInDarkTheme())
    val context = LocalContext.current
    SideEffect {
        (context as? Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    val scope = remember(state) { ShellScope(state) }
    val saved = rememberSaveableStateHolder()
    val current = destinations.firstOrNull { it.id == state.current } ?: destinations.first()
    // Destinations not yet migrated keep their 1.6.32 colors (light surface applied); shared components get roles.
    val palette = appearance.value.palette(identity)
    MaterialTheme(colorScheme = currentScreensColorScheme(palette, dark, appearance.value.light)) {
        CompositionLocalProvider(
            LocalAppRoles provides appRoles(palette, dark, appearance.value.light),
            LocalAppTokens provides appTokens(UiDensity.COMFORTABLE),
            LocalGroupTreatment provides groupTreatment(appearance.value.layout),
            LocalIconStyle provides appearance.value.icons,
        ) {
            ProvideWindowSpace(Modifier.fillMaxSize()) {
                if (state.settingsOpen) CompositionLocalProvider(LocalShellState provides state) {
                    SettingsHost(identity, state, appearance, dark, settings, leadSettings)
                }
                else Scaffold(bottomBar = { DestinationBar(destinations, current.id) { state.select(it) } }) { padding ->
                    Box(Modifier.padding(padding)) {
                        saved.SaveableStateProvider(current.id) { current.content(scope) }
                    }
                }
            }
            overlays()
        }
    }
}

@Composable
private fun DestinationBar(destinations: List<ShellDestination>, current: String, select: (String) -> Unit) {
    NavigationBar {
        destinations.forEach { d ->
            val accent = if (d.accent == DestinationAccent.SECONDARY) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
            NavigationBarItem(
                modifier = Modifier.testTag("tab-${d.id}"),
                selected = d.id == current,
                onClick = { select(d.id) },
                icon = d.icon,
                label = { Text(d.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = accent.copy(alpha = 0.15f), selectedIconColor = accent, selectedTextColor = accent,
                ),
            )
        }
    }
}

@Composable
internal fun ShellBackHandler(state: ShellState, twoPane: Boolean) {
    BackHandler(enabled = state.settingsOpen) { state.back(twoPane) }
}
