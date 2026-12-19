package app.pumping.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import app.pumping.BuildConfig
import app.pumping.data.Settings
import app.pumping.data.SettingsStore

/**
 * The one implementation of Profile's preference controls (followup 16 CP6). Profile ("OG Profile") and Settings both
 * call it, so both write the same keys the same way and show the same state; there is no second store.
 */
class PreferenceActions(private val store: SettingsStore, private val launch: (suspend () -> Unit) -> Unit) {
    fun inputUnit(key: String, unit: String) {
        require(INPUT_UNITS.any { it.key == key }) { "Not an input unit key: $key" }
        launch { store.string(key, unit) }
    }
    fun displayUnit(unit: String) = launch { store.string("displayUnit", unit) }
    fun clock24(on: Boolean) = launch { store.bool("24h", on) }
    fun deepFreezer(on: Boolean) = launch { store.bool("deep", on) }
    fun intervals(on: Boolean) = launch { store.bool("intervals", on) }

    class InputUnit(val label: String, val key: String, val value: (Settings) -> String)

    companion object {
        val UNITS = listOf("oz", "mL")
        val INPUT_UNITS = listOf(
            InputUnit("Pumping Input Units", "pumpingInputUnit") { it.pumpingInputUnit },
            InputUnit("Feeding Input Units", "feedingInputUnit") { it.feedingInputUnit },
            InputUnit("Stash Input Units", "stashInputUnit") { it.stashInputUnit },
        )
    }
}

/** Share Pumping: the same chooser from Profile and Settings. */
/**
 * The stable "latest release" page of the official public repository (verified 2026-12-19: redirects to the latest
 * public, non-prerelease release). Development and GUI builds are never advertised.
 */
const val PUBLIC_RELEASES_URL = "https://github.com/killermelon1458/pumping-tracker/releases/latest"

fun shareText(): String = "Pumping — a local-first Android pumping and milk inventory tracker. $PUBLIC_RELEASES_URL"

fun shareIntent(): Intent = Intent.createChooser(
    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText()),
    "Share Pumping",
)

fun legalDocumentsIntent(context: Context) = Intent(context, app.pumping.legal.LegalDocumentsActivity::class.java)

/** Debug-only development tools that exist in this build (resolved, so absent activities never show). */
fun developmentLaunchers(context: Context): List<Pair<String, Intent>> = if (!BuildConfig.DEBUG || app.pumping.isScenarioProcess(context)) emptyList() else listOf(
    "Pumping Synthetic Scenarios" to "app.pumping.scenario.ScenarioChooserActivity",
    "Pumping Synthetic Sync" to "app.pumping.sync.preview.SecurePreviewActivity",
    "Pumping Transport Lab" to "app.pumping.sync.transport.TransportLabActivity",
).mapNotNull { (label, className) ->
    val intent = Intent().setComponent(ComponentName(context, className))
    // Ask the package manager: Intent.resolveActivity returns an explicit component without checking it exists (PT-0043).
    if (context.packageManager.resolveActivity(intent, 0) != null) label to intent else null
}

/** Profile's footer lines (version; build track), shown in Profile and under Settings → About. */
fun aboutFooter(): String = "Pumping ${BuildConfig.VERSION_NAME} · Local-first · Free · No ads" +
    if (BuildConfig.BUILD_TRACK.isNotEmpty()) "\n${BuildConfig.BUILD_TRACK} · ${BuildConfig.APPLICATION_ID}" else ""
