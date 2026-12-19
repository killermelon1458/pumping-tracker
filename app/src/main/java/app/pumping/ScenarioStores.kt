package app.pumping

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import java.io.File

/**
 * The stores of a synthetic scenario process (followup 18, docs/gui/SYNTHETIC_SCENARIOS.md). Only the GUI debug
 * identity can create one, and only in its separate `:scenario` process; every other build compiles a stub that
 * returns null, and the normal process always uses its ordinary stores.
 *
 * [context] redirects files and shared preferences into the scenario's own folder; [database] and [settings] replace
 * `pumping.db` and `pumping_settings`. Nothing else in that process may open the ordinary stores.
 */
class ScenarioStores(
    val id: String,
    val folder: File,
    val context: Context,
    val database: File,
    val settings: DataStore<Preferences>,
)

/** True in the synthetic scenario process: no synchronization runtime, development tools or system reminders. */
fun isScenarioProcess(context: Context): Boolean = (context.applicationContext as? PumpingApp)?.scenario != null
