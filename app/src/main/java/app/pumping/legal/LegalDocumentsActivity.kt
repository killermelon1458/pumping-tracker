package app.pumping.legal

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pumping.PumpingApp
import app.pumping.data.Settings
import app.pumping.ui.PumpingFoundationTheme

/**
 * The documents opened directly from the remote authorization dialog (a "document" extra) or without one. The same
 * reader as Settings → Terms & Privacy (followup 17 CP7): top-left Back; no consent entry here (it is opened from the
 * authorization dialog itself).
 */
internal class LegalDocumentsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val direct = intent.getStringExtra("document")?.let { name -> LegalDocument.entries.find { it.name == name } }
        setContent {
            val settings by (application as PumpingApp).settings.settings.collectAsStateWithLifecycle(Settings())
            var selected by rememberSaveable { mutableStateOf(direct?.name) }
            val document = LegalDocument.entries.find { it.name == selected }
            fun closeDocument() { if (direct == null) selected = null else finish() }
            BackHandler(document != null && direct == null) { closeDocument() }
            PumpingFoundationTheme(settings) {
                LegalReader(document, { selected = it.name }, ::closeDocument, onBack = ::finish)
            }
        }
    }
}
