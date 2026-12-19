package app.pumping.scenario

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.pumping.ui.PumpingTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Development → Pumping Synthetic Scenarios (normal process). Lists the scenarios and opens one in the
 * `:scenario` process. It only stops that process, selects a scenario and deletes a scenario's own folder; it never
 * opens a scenario store or any ordinary store.
 */
class ScenarioChooserActivity : ComponentActivity() {
    private var busy by mutableStateOf(false)
    private var refresh by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        setContent {
            PumpingTheme(isSystemInDarkTheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row {
                            IconButton(::finish, Modifier.testTag("scenarios-back")) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back")
                            }
                        }
                        Text("Synthetic scenarios", style = MaterialTheme.typography.headlineSmall)
                        Text("Each scenario opens the real Pump, Feeding, Stash, Stats and Settings screens over its own " +
                            "invented records, in a separate store. Your records, settings and synchronization are never " +
                            "opened or changed. Reminders and notifications are off inside a scenario.",
                            style = MaterialTheme.typography.bodyMedium)
                        key(refresh) {
                            ScenarioCatalog.entries.forEach { spec -> ScenarioCard(spec) }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        refresh++
    }

    private fun handle(intent: Intent?) {
        intent?.getStringExtra(EXTRA_RESET)?.let { id -> ScenarioCatalog.find(id)?.let { open(it, reset = true) } }
    }

    @Composable
    private fun ScenarioCard(spec: ScenarioSpec) {
        val marker = remember(refresh) { ScenarioCatalog.marker(ScenarioFiles.folder(this, spec.id)) }
        ElevatedCard(Modifier.fillMaxWidth().testTag("scenario-${spec.id}")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(spec.title, style = MaterialTheme.typography.titleMedium)
                Text(spec.summary, style = MaterialTheme.typography.bodyMedium)
                Text(marker?.let { "Prepared · anchor day ${it.optString("anchor")} · version ${it.optInt("version")}" }
                    ?: "Not prepared yet · prepared when opened", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.align(androidx.compose.ui.Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (marker != null) OutlinedButton({ open(spec, reset = true) }, enabled = !busy,
                        modifier = Modifier.testTag("scenario-reset-${spec.id}")) { Text("Reset") }
                    Button({ open(spec, reset = false) }, enabled = !busy,
                        modifier = Modifier.testTag("scenario-open-${spec.id}")) { Text("Open") }
                }
            }
        }
    }

    private fun open(spec: ScenarioSpec, reset: Boolean) {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    stopScenarioProcess(this@ScenarioChooserActivity)
                    if (reset) ScenarioFiles.reset(this@ScenarioChooserActivity, spec.id)
                    ScenarioFiles.select(this@ScenarioChooserActivity, spec.id)
                }
                startActivity(Intent(this@ScenarioChooserActivity, ScenarioActivity::class.java)
                    .putExtra(ScenarioActivity.EXTRA_ID, spec.id))
            } finally {
                busy = false
            }
        }
    }

    companion object {
        const val EXTRA_RESET = "reset-scenario"

        private fun scenarioPid(context: Context): Int? =
            context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
                .firstOrNull { it.processName == context.packageName + ScenarioFiles.PROCESS_SUFFIX }?.pid

        /** Ends this package's own scenario process (same UID) and waits, bounded, until it is gone. */
        internal suspend fun stopScenarioProcess(context: Context) {
            repeat(50) { attempt ->
                val pid = scenarioPid(context) ?: return
                if (attempt % 10 == 0) Process.killProcess(pid)
                delay(100)
            }
            error("The scenario process did not stop")
        }
    }
}
