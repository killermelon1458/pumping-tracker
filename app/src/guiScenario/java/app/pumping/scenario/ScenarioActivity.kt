package app.pumping.scenario

import android.content.Intent
import android.os.Bundle
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.pumping.PumpViewModel
import app.pumping.PumpingApp
import app.pumping.ui.PumpingRoot
import app.pumping.ui.PumpingTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Runs in the `:scenario` process only (src/guiScenario/AndroidManifest.xml). Hosts the real application root over the
 * scenario's isolated stores, under a banner that names the scenario and offers Reset and Exit. Leaving the activity
 * ends the process, so every entry starts from a fresh process with only the selected scenario's stores.
 */
class ScenarioActivity : ComponentActivity() {
    private val model: PumpViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as PumpingApp
        val stores = app.scenario
        val spec = ScenarioCatalog.find(intent.getStringExtra(EXTRA_ID))
        if (stores == null || spec == null || stores.id != spec.id) {
            finish()
            return
        }
        enableEdgeToEdge()
        setContent {
            var ready by remember { mutableStateOf(ScenarioCatalog.marker(stores.folder) != null) }
            var failure by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(Unit) {
                if (!ready) runCatching { withContext(Dispatchers.IO) { ScenarioCatalog.prepare(app, spec) } }
                    .onSuccess { ready = true }
                    .onFailure { failure = it.message ?: it.javaClass.simpleName }
            }
            PumpingTheme(isSystemInDarkTheme()) {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    ScenarioBanner(spec.title, reset = ::reset, exit = ::finish)
                    Box(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(WindowInsets.statusBars)) {
                        when {
                            ready -> PumpingRoot(model)
                            failure != null -> Message("Preparing this scenario failed: $failure\nUse Reset to start it again.")
                            else -> Message("Preparing synthetic records…", progress = true)
                        }
                    }
                }
            }
        }
    }

    /** The chooser (normal process) waits for this process to end, deletes the scenario's folder and reopens it. */
    private fun reset() {
        startActivity(Intent().setClassName(packageName, ScenarioChooserActivity::class.java.name)
            .putExtra(ScenarioChooserActivity.EXTRA_RESET, intent.getStringExtra(EXTRA_ID))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Not on rotation: only when the scenario is left, so no scenario store stays open in a live process.
        if (isFinishing) Process.killProcess(Process.myPid())
    }

    companion object {
        const val EXTRA_ID = "scenario"
    }
}

@Composable
private fun ScenarioBanner(title: String, reset: () -> Unit, exit: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier.testTag("scenario-banner")) {
        // Stacked, so the text never competes with the buttons for width (GUI_STANDARD reflow rule).
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 8.dp, top = 6.dp)) {
            Text("Synthetic scenario · $title", style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() })
            Text("Invented records in a separate store. Your records are not shown or changed.",
                style = MaterialTheme.typography.bodySmall)
            Row(Modifier.align(Alignment.End)) {
                TextButton(reset, Modifier.testTag("scenario-reset")) { Text("Reset") }
                TextButton(exit, Modifier.testTag("scenario-exit")) { Text("Exit") }
            }
        }
    }
}

@Composable
private fun Message(text: String, progress: Boolean = false) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (progress) CircularProgressIndicator(Modifier.padding(bottom = 16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}
