package app.pumping.ui.visual

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import app.pumping.data.Settings
import app.pumping.ui.foundation.GroupLayout
import app.pumping.ui.foundation.IconStyle
import app.pumping.ui.foundation.LightSurface
import app.pumping.ui.foundation.ProductPalette
import app.pumping.ui.foundation.ThemeMode
import app.pumping.ui.pumpingSettingsSections
import app.pumping.ui.PumpingSettingsHooks
import app.pumping.ui.PreferenceActions
import app.pumping.ui.SettingsSyncRows
import app.pumping.ui.shell.*
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Visual cases for the real Settings (shell + Pumping's rows) with default synthetic settings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class SettingsVisualTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var zone: TimeZone
    private lateinit var locale: Locale

    @Before fun fixtures() {
        zone = TimeZone.getDefault(); locale = Locale.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC")); Locale.setDefault(Locale.US)
    }

    @After fun restore() { TimeZone.setDefault(zone); Locale.setDefault(locale) }

    /** Every real section (synthetic handlers; nothing runs in a capture). Fixed footer: no version in references. */
    private val hooks by lazy {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        PumpingSettingsHooks(
            prefs = PreferenceActions(app.pumping.data.SettingsStore(context)) {},
            backupPage = { onBack -> app.pumping.ui.foundation.AppPage("Backup & restore", androidx.compose.foundation.rememberScrollState(), onBack) {
                app.pumping.ui.BackupActions(false, "", {}, {}, {}, {}) } },
            diagnosticsPage = {}, designLab = { _ -> },
            legalPage = { onBack -> app.pumping.legal.LegalPage(onBack, app.pumping.ui.FakeConsent()) },
            sync = SettingsSyncRows(true, "Sync off", 0) {},
            footer = "Pumping 0.0.0 · Local-first · Free · No ads", version = "0.0.0",
            profilePage = { onBack -> app.pumping.ui.ProfilePage(app.pumping.ui.JourneyActions({}, {}), journeySettings,
                app.pumping.ui.FakeDeviceName("Synthetic tablet"), onBack) },
            storagePage = { close -> app.pumping.ui.StoragePage(app.pumping.ui.FormActions({}, {}), Settings(), close) },
            savingsPage = { close -> app.pumping.ui.SavingsPage(app.pumping.ui.FormActions({}, {}), Settings(savingsPerLiter = "12.50"), close) },
        )
    }

    /** Followup 17 CP5: the managers hosted as Settings pages, over synthetic items (nothing is written). */
    private val managerHooks by lazy {
        val pumps = listOf(
            app.pumping.data.PumpProfile(id = "p1", nickname = "Synthetic home pump", brand = "BrandA", model = "Model 1"),
            app.pumping.data.PumpProfile(id = "p2", type = app.pumping.data.PumpType.MOBILE_OR_WEARABLE, nickname = "Synthetic travel pump"),
            app.pumping.data.PumpProfile(id = "p3", type = app.pumping.data.PumpType.MANUAL, nickname = "Synthetic old pump", archived = true))
        val formulas = listOf(app.pumping.data.FormulaProfile(id = "f1", name = "Synthetic formula", brand = "BrandF", variant = "Sensitive"))
        PumpingSettingsHooks(footer = "Pumping 0.0.0 · Local-first · Free · No ads", sheet = { id, close ->
            when (id) {
                "pumps" -> app.pumping.ui.PumpManagerContent(pumps, app.pumping.ui.PumpActions({}, {}, { _, _ -> }), close)
                "formulas" -> app.pumping.ui.FormulaManagerContent(formulas, app.pumping.ui.FormulaActions({}, {}, { _, _ -> }, {}), close)
                else -> androidx.compose.material3.Text(id)
            }
        })
    }

    private fun managers(choice: AppearanceChoice, page: String, sub: String? = null, scale: Float = 1f) = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) {
            val state = remember { ShellState("pump", settingsOpen = true, page = page, sub = sub) }
            AppShell(ShellIdentity("Pumping", ProductPalette.PINK),
                listOf(ShellDestination("pump", "Pump", { Icon(Icons.Outlined.Star, "Pump") }) {}),
                state, AppearanceController(choice, {}, {}, {}), pumpingSettingsSections(Settings(), managerHooks))
        }
    }

    /** Synthetic journey (no owner data). */
    private val journeySettings = Settings(child = "Synthetic journey", goalStart = "2026-01-05", goalEnd = "2026-07-05")

    private fun settings(choice: AppearanceChoice, page: String? = null, scale: Float = 1f, sub: String? = null) = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) {
            val state = remember { ShellState("pump", settingsOpen = true, page = page, sub = sub) }
            AppShell(ShellIdentity("Pumping", ProductPalette.PINK),
                listOf(ShellDestination("pump", "Pump", { Icon(Icons.Outlined.Star, "Pump") }) {}),
                state, AppearanceController(choice, {}, {}, {}),
                pumpingSettingsSections(Settings(), hooks), leadSettings = app.pumping.ui.pumpingLeadSections(journeySettings, hooks))
        }
    }

    @Test fun rootDark() {
        settings(AppearanceChoice())
        compose.verifyVisual("settings-root-dark")
    }

    /** The whole Settings list: every section after the Profile migration (followup 16 CP6). */
    @Config(qualifiers = "w411dp-h2600dp-xhdpi")
    @Test fun rootFullDark() {
        settings(AppearanceChoice())
        compose.verifyVisual("settings-root-full-dark")
    }

    @Test fun unitsPageLightMosaic() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.SEGMENTED, LightSurface.LINEN), page = "units")
        compose.verifyVisual("settings-units-light-mosaic")
    }

    @Test fun appearanceLightPaperMosaic() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.SEGMENTED, LightSurface.PAPER), page = APPEARANCE_PAGE)
        compose.verifyVisual("settings-appearance-light-paper-mosaic")
    }

    @Config(qualifiers = "w320dp-h800dp-xhdpi")
    @Test fun appearanceNarrowLargestFont() {
        settings(AppearanceChoice(), page = APPEARANCE_PAGE, scale = 2f)
        compose.verifyVisual("settings-appearance-w320-font20-dark")
    }

    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun expandedTwoPaneLightStandardFlow() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.CONTINUOUS, LightSurface.STANDARD))
        compose.verifyVisual("settings-expanded-light-standard-flow")
    }

    // Followup 16: the self-demonstrating Appearance page across palette, icon style, group style and effective mode.
    @Config(qualifiers = "w411dp-h1500dp-xhdpi")
    @Test fun appearanceFullDarkTealMonochromeHarmony() {
        settings(AppearanceChoice(ThemeMode.DARK, GroupLayout.HYBRID, LightSurface.PAPER, ProductPalette.TEAL, IconStyle.MONOCHROME), page = APPEARANCE_PAGE)
        compose.verifyVisual("settings-appearance-full-dark-teal-mono-harmony")
    }

    @Config(qualifiers = "w411dp-h1500dp-xhdpi")
    @Test fun appearanceFullLightBlueColorfulFlow() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.CONTINUOUS, LightSurface.MIST, ProductPalette.BLUE, IconStyle.COLORFUL), page = APPEARANCE_PAGE)
        compose.verifyVisual("settings-appearance-full-light-blue-colorful-flow")
    }

    @Config(qualifiers = "w411dp-h1500dp-xhdpi")
    @Test fun appearanceFullLightPinkMonochromeMosaic() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.SEGMENTED, LightSurface.LINEN, null, IconStyle.MONOCHROME), page = APPEARANCE_PAGE)
        compose.verifyVisual("settings-appearance-full-light-pink-mono-mosaic")
    }

    @Config(qualifiers = "w711dp-h1100dp-xhdpi")
    @Test fun tabletPortraitFont15SinglePane() {
        settings(AppearanceChoice(), scale = 1.5f)
        compose.verifyVisual("settings-w711-font15-dark")
    }

    // Followup 17 CP2: Profile at the top of Settings, its page and the nested journey editor beside the list.
    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun profileExpandedDark() {
        settings(AppearanceChoice(), page = "profile")
        compose.verifyVisual("settings-profile-expanded-dark")
    }

    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun journeyNestedExpandedLightHarmony() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.HYBRID, LightSurface.LINEN), page = "profile", sub = "journey")
        compose.verifyVisual("settings-journey-expanded-light-linen")
    }

    // Followup 17 CP4: Storage durations and Savings assumptions as shared pages (expanded beside the list; compact).
    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun storageExpandedDark() {
        settings(AppearanceChoice(), page = "storage")
        compose.verifyVisual("settings-storage-expanded-dark")
    }

    @Test fun savingsCompactLightStandard() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.HYBRID, LightSurface.STANDARD), page = "savings")
        compose.verifyVisual("settings-savings-compact-light")
    }

    @Config(qualifiers = "w411dp-h891dp-xhdpi")
    @Test fun storageCompactLargestFont() {
        settings(AppearanceChoice(), page = "storage", scale = 1.5f)
        compose.verifyVisual("settings-storage-compact-font15-dark")
    }

    // Followup 17 CP5: My pumps beside the list, the nested editor, and the compact list at font 1.5 (stacked actions).
    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun pumpsExpandedDark() {
        managers(AppearanceChoice(), "pumps")
        compose.verifyVisual("settings-pumps-expanded-dark")
    }

    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun pumpEditorNestedExpandedLight() {
        managers(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.HYBRID, LightSurface.STANDARD), "pumps", sub = "edit:p1")
        compose.verifyVisual("settings-pump-editor-expanded-light")
    }

    @Config(qualifiers = "w411dp-h891dp-xhdpi")
    @Test fun pumpsCompactLargestFont() {
        managers(AppearanceChoice(), "pumps", scale = 1.5f)
        compose.verifyVisual("settings-pumps-compact-font15-dark")
    }

    @Test fun formulasCompactLightMosaic() {
        managers(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.SEGMENTED, LightSurface.STANDARD), "formulas")
        compose.verifyVisual("settings-formulas-compact-light-mosaic")
    }

    // Followup 17 CP6: Backup & restore (primary and secondary actions) and the read-only Privacy & About page.
    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun backupExpandedDark() {
        settings(AppearanceChoice(), page = "backup")
        compose.verifyVisual("settings-backup-expanded-dark")
    }

    @Config(qualifiers = "w411dp-h891dp-xhdpi")
    @Test fun backupCompactLargestFontLight() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.HYBRID, LightSurface.STANDARD), page = "backup", scale = 1.5f)
        compose.verifyVisual("settings-backup-compact-font15-light")
    }

    @Test fun aboutCompactLight() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.HYBRID, LightSurface.STANDARD), page = "privacy")
        compose.verifyVisual("settings-about-compact-light")
    }

    // Followup 17 CP7: Terms & Privacy owns both panes when wide (chooser | reader); compact reader with top-left Back.
    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun legalExpandedDark() {
        settings(AppearanceChoice(), page = "legal", sub = "PRIVACY")
        compose.verifyVisual("settings-legal-expanded-dark")
    }

    @Test fun legalReaderCompactLight() {
        settings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.HYBRID, LightSurface.STANDARD), page = "legal", sub = "TERMS")
        compose.verifyVisual("settings-legal-reader-compact-light")
    }

    @Test fun legalChooserCompactDark() {
        settings(AppearanceChoice(), page = "legal")
        compose.verifyVisual("settings-legal-chooser-compact-dark")
    }

    /** Followup 17 CP8: the real Synchronization screen (sync off, sandboxed) and Conflict review as Settings pages. */
    private fun syncSettings(choice: AppearanceChoice, page: String) {
        org.junit.Assume.assumeTrue(app.pumping.BuildConfig.TRACKING_SYNC)
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val source = app.pumping.ui.syncSettingsPageSource(context)!!
        val vm = app.pumping.PumpViewModel(context)
        val rows = SettingsSyncRows(true, "Sync off", 0,
            page = { onBack -> source.Page(onBack) { false } },
            reviewPage = { onBack -> app.pumping.ui.SyncReviewScreen(vm, Settings(), onBack ?: {}, null, onBack = onBack, ownBack = false) { _, _, _ -> } }) {}
        compose.setContent {
            val state = remember { ShellState("pump", settingsOpen = true, page = page) }
            AppShell(ShellIdentity("Pumping", ProductPalette.PINK),
                listOf(ShellDestination("pump", "Pump", { Icon(Icons.Outlined.Star, "Pump") }) {}),
                state, AppearanceController(choice, {}, {}, {}),
                pumpingSettingsSections(Settings(), PumpingSettingsHooks(sync = rows, footer = "Pumping 0.0.0 · Local-first · Free · No ads")))
        }
        val ready = if (page == "sync") "Sync between caregivers" else "No unresolved conflicts"
        compose.waitUntil(10_000) { compose.onAllNodesWithText(ready).fetchSemanticsNodes().isNotEmpty() }
    }

    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun syncExpandedDark() {
        syncSettings(AppearanceChoice(), "sync")
        compose.verifyVisual("settings-sync-expanded-dark")
    }

    @Test fun syncCompactLight() {
        syncSettings(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.HYBRID, LightSurface.STANDARD), "sync")
        compose.verifyVisual("settings-sync-compact-light")
    }

    @Test fun conflictReviewCompactDark() {
        syncSettings(AppearanceChoice(), "sync-review")
        compose.verifyVisual("settings-conflicts-compact-dark")
    }
}
