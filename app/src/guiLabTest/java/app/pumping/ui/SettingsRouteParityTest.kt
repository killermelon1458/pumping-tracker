package app.pumping.ui

import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.pumping.BuildConfig
import app.pumping.data.Settings
import app.pumping.ui.shell.AppShell
import app.pumping.ui.shell.AppearanceChoice
import app.pumping.ui.shell.AppearanceController
import app.pumping.ui.shell.ShellDestination
import app.pumping.ui.shell.rememberShellState
import java.io.File
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Followup 16: features reachable from Settings use the same handlers as Profile (OG Profile). Settings duplicates
 * access only: no second store, controller or activity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsRouteParityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val opened = mutableListOf<String>()
    private var activityStarts = 0

    private fun settings(sync: SettingsSyncRows) = shell { pumpingSettingsSections(Settings(), { opened += it }, null, sync) }

    private fun shell(lead: @androidx.compose.runtime.Composable () -> List<app.pumping.ui.shell.SettingsSection> = { emptyList() },
                      sections: @androidx.compose.runtime.Composable () -> List<app.pumping.ui.shell.SettingsSection>) {
        compose.setContent {
            val state = rememberShellState("only")
            AppShell(PUMPING_IDENTITY, listOf(ShellDestination("only", "Only", { Icon(Icons.Outlined.Star, "Only") }) { scope ->
                Text("content"); scope.SettingsAction()
            }), state, AppearanceController(AppearanceChoice(), {}, {}, {}), sections(), leadSettings = lead())
        }
        compose.onNodeWithTag("settings-entry").performClick()
    }

    // ---------- CP6: every Profile feature through Settings, with Profile's own handlers ----------

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val file = File.createTempFile("parity", ".preferences_pb").also { it.delete() }
    private val store by lazy {
        app.pumping.data.SettingsStore(compose.activity,
            isolatedStore = androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(scope = scope) { file })
    }
    @org.junit.After fun cleanUp() { scope.cancel(); file.delete() }
    private fun kotlinx.coroutines.CoroutineScope.cancel() = coroutineContext[kotlinx.coroutines.Job]?.cancel()
    private fun stored() = kotlinx.coroutines.runBlocking { store.settings.first() }
    private val actions = mutableListOf<String>()

    private fun fullSettings() {
        val prefs = PreferenceActions(store) { block -> kotlinx.coroutines.runBlocking { block() } }
        val hooks = PumpingSettingsHooks(
                open = { opened += it }, prefs = prefs,
                backupPage = { Text("backup page body") }, diagnosticsPage = { Text("diagnostics page body") },
                share = { actions += "share" }, legal = { actions += "legal" },
                devTools = listOf("Pumping Synthetic Sync" to { actions += "synthetic" }),
                sync = SettingsSyncRows(true, null, 0) { actions += "sync-activity" },
            )
        shell({ val s by store.settings.collectAsState(Settings()); pumpingLeadSections(s, hooks) }) {
            val s by store.settings.collectAsState(Settings())
            pumpingSettingsSections(s, hooks)
        }
    }

    /** Parity matrix (docs/gui/SETTINGS_MIGRATION.md §2): each Profile item reaches the same sheet or handler. */
    @Test fun everyProfileFeatureIsReachableFromSettings() {
        fullSettings()
        val sheets = listOf("profile" to "goal", "reminders" to "reminderSettings", "feeding-reminders" to "feedingReminder",
            "storage" to "storage", "pumps" to "pumps", "formulas" to "formulas", "parts" to "parts", "savings" to "savings",
            "sync-review" to "sync")
        sheets.forEach { (row, _) -> tap("settings-$row") }
        assertEquals(sheets.map { it.second }, opened)
        listOf("legal", "share", "sync", "dev-pumping-synthetic-sync").forEach { tap("settings-$it") }
        assertEquals(listOf("legal", "share", "sync-activity", "synthetic"), actions)
        compose.onNodeWithTag("settings-og-profile").assertDoesNotExist() // retired comparison shortcut (followup 17 CP3)
        tap("settings-privacy"); compose.onNodeWithTag("about-back").assertExists() // read-only page (followup 17 CP6)
        compose.onNodeWithTag("about-back").performClick()
        tap("settings-backup"); compose.onNodeWithText("backup page body").assertExists()
    }

    @Test fun inlinePreferencesWriteTheSameKeysAsProfile() {
        fullSettings()
        assertFalse(stored().deep)
        tap("settings-deep")
        compose.waitUntil(5_000) { stored().deep }
        tap("settings-units")
        tap("units-pumpingInputUnit-mL"); tap("units-display-mL"); tap("units-clock-24h"); tap("switch-Time between pumps")
        compose.waitUntil(5_000) { stored().let { it.pumpingInputUnit == "mL" && it.displayUnit == "mL" && it.clock24 } }
        val after = stored()
        assertEquals("oz", after.feedingInputUnit) // untouched keys stay
        assertNotEquals(Settings().intervals, after.intervals)
    }

    /**
     * Followup 17 CP3: the Profile tab is retired. The frozen inventory of what it offered (SETTINGS_MIGRATION.md §2,
     * taken from ProfileScreen at 94046ee/bb667a4) must stay reachable from Settings with the same handlers; no Delete-all.
     */
    @Test fun formerProfileInventoryRemainsInSettingsWithTheSameHandlers() {
        val ui = listOf(File("src/main/java/app/pumping/ui"), File("app/src/main/java/app/pumping/ui")).first { it.isDirectory }
        val root = File(ui, "Root.kt").readText()
        val pages = File(ui, "SettingsPages.kt").readText()
        val settings = root.substringAfter("fun pumpingSettingsSections(s: Settings, h: PumpingSettingsHooks)").substringBefore("/** Pumping's product identity") +
            // Followup 17 CP8: the Conflict review row is built by a helper (a page, or the review sheet as before).
            root.substringAfter("private fun reviewEntry(").substringBefore("internal fun trackingSyncIntent")
        // Handlers the Profile tab called, now called by Settings (Root wiring or the Settings pages).
        listOf("prefs.inputUnit", "prefs::displayUnit", "prefs.clock24", "prefs::intervals", "BackupControls(vm) {", "ObservabilityControls(vm)")
            .forEach { assertTrue("Settings pages use $it", it in pages) }
        listOf("it::deepFreezer", "shareIntent()", "legalDocumentsIntent(context)", "developmentLaunchers(context)", "BackupPage(vm",
            "DiagnosticsPage(vm", "PreferenceActions(vm.store, vm::launch)", "trackingSyncIntent(context)", "JourneyForm(", "ProfilePage(")
            .forEach { assertTrue("Settings uses $it", it in root) }
        // Every sheet the Profile tab opened.
        val formerProfileSheets = setOf("goal", "reminderSettings", "feedingReminder", "storage", "pumps", "formulas", "parts", "savings", "sync")
        val settingsSheets = (Regex("""open\("(\w+)"\)""").findAll(settings) + Regex("""sheetRow\("[\w-]+", "(\w+)"""").findAll(settings) +
            Regex("""formRow\("(\w+)"""").findAll(settings))
            .map { it.groupValues[1] }.toSet()
        assertEquals("former Profile sheets missing from Settings", emptySet<String>(), formerProfileSheets - settingsSheets)
        assertTrue("journey is a nested Profile page", "JOURNEY_SUB" in pages)
        // Followup 17 CP4: Storage and Savings are shared pages with the former sheets' writes (same keys).
        val writes = root.substringAfter("fun storageActions").substringBefore("const val DESTINATION_PUMP")
        listOf("int(\"fridge\"", "int(\"freezer\"", "int(\"deepDays\"", "bool(\"expiryAlerts\"", "if (v.alerts) notification()",
            "reminders.restore(vm.app)", "string(\"savings\", it.toPlainString())").forEach { assertTrue("storage/savings write $it", it in writes) }
        assertTrue("Privacy & About is the read-only page (former privacy sheet)", "page = { onBack -> AboutPage(onBack, h.version) }" in root)
        assertTrue("StoragePage(storageActions" in root && "SavingsPage(savingsActions" in root)
        assertFalse("the Profile tab is gone", Regex("""ShellDestination\(\s*\w*PROFILE""").containsMatchIn(root))
        assertFalse(Regex("(?i)delete (all|every)").containsMatchIn(settings + pages))
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    /** Followup 17 CP1 (PT-0040): with the app's sheet host, every sheet row is a page in the detail pane beside the list. */
    @Test @Config(qualifiers = "w1138dp-h712dp")
    fun hostedSheetsRenderBesideTheListOnWideWindows() {
        val rows = listOf("reminders" to "reminderSettings", "feeding-reminders" to "feedingReminder",
            "storage" to "storage", "pumps" to "pumps", "formulas" to "formulas", "parts" to "parts", "savings" to "savings",
        )
        shell { pumpingSettingsSections(Settings(), PumpingSettingsHooks(open = { opened += it },
            sheet = { id, close -> androidx.compose.material3.TextButton(close, Modifier.testTag("sheet-body-$id")) { Text("Sheet $id") } })) }
        compose.onNodeWithTag("list-detail-two-pane").assertExists()
        rows.forEach { (row, sheet) ->
            tap("settings-$row")
            compose.onNodeWithTag("hosted-$sheet").assertExists()
            compose.onNodeWithTag("sheet-body-$sheet").assertExists()
            compose.onNodeWithTag("list-pane").assertExists()
        }
        assertEquals("no sheet opened as a full-window overlay", emptyList<String>(), opened)
    }

    @Test fun synchronizationRowsOpenTheSameActivityAndReviewSheet() {
        settings(SettingsSyncRows(true, "Sync off", 2) { activityStarts++ })
        tap("settings-sync")
        assertEquals(1, activityStarts)
        tap("settings-sync-review")
        assertEquals(listOf("sync"), opened)
    }

    @Test fun withoutTheRuntimeOnlyConflictReviewIsOffered() {
        settings(SettingsSyncRows(false, null, 0) { activityStarts++ })
        compose.onNodeWithTag("settings-sync").assertDoesNotExist()
        tap("settings-sync-review")
        assertEquals(listOf("sync"), opened)
        assertEquals(0, activityStarts)
    }

    /** Both routes build the intent with the one function, and in this build it resolves to the declared activity. */
    @Test fun settingsUsesTheOneIntentThatResolvesToTheSynchronizationActivity() {
        val context = compose.activity
        val intent = trackingSyncIntent(context)
        assertEquals("app.pumping.sync.preview.TrackingSynchronizationActivity", intent.component?.className)
        if (BuildConfig.TRACKING_SYNC) assertNotNull(context.packageManager.resolveActivity(intent, 0))
        val ui = listOf(File("src/main/java/app/pumping/ui"), File("app/src/main/java/app/pumping/ui")).first { it.isDirectory }
        val root = File(ui, "Root.kt").readText()
        // The Profile tab (the second route) is retired in followup 17; Settings is now the only entry point.
        assertFalse(File(ui, "SettingsDetail.kt").readText().contains("trackingSyncIntent"))
        assertTrue(root.contains("SettingsSyncRows(BuildConfig.TRACKING_SYNC") && root.contains("startActivity(trackingSyncIntent(context))"))
        assertEquals("no second synchronization activity", 1, Regex("TrackingSynchronizationActivity").findAll(root).count())
    }
}
