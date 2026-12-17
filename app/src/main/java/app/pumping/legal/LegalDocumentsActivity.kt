package app.pumping.legal

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pumping.PumpingApp
import app.pumping.data.Settings
import app.pumping.ui.Heading
import app.pumping.ui.PumpingTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class LegalDocumentsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val direct = intent.getStringExtra("document")?.let { name -> LegalDocument.entries.find { it.name == name } }
        setContent {
            val settings by (application as PumpingApp).settings.settings.collectAsStateWithLifecycle(Settings())
            var selected by rememberSaveable { mutableStateOf(direct?.name) }
            var exporting by rememberSaveable { mutableStateOf<String?>(null) }
            var notice by rememberSaveable { mutableStateOf<String?>(null) }
            val scope = rememberCoroutineScope()
            val document = LegalDocument.entries.find { it.name == selected }
            val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
                val item = LegalDocument.entries.find { it.name == exporting }
                exporting = null
                if (uri != null && item != null) scope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        runCatching {
                            requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(item.bytes(this@LegalDocumentsActivity)) }
                        }.isSuccess
                    }
                    notice = if (saved) "Copy saved." else "Could not save the copy."
                }
            }
            fun back() {
                if (document != null && direct == null) {
                    selected = null
                    notice = null
                } else finish()
            }
            androidx.activity.compose.BackHandler(document != null && direct == null) { back() }
            PumpingTheme(settings.dark) {
                Surface(Modifier.fillMaxSize().systemBarsPadding()) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                        Heading(document?.title ?: "Terms & Privacy") { TextButton(onClick = ::back) { Text("Back") } }
                        Text("Development drafts · Effective dates pending", style = MaterialTheme.typography.bodySmall)
                        if (document == null) {
                            LegalDocument.entries.forEach { item ->
                                TextButton(onClick = { selected = item.name }) { Text(item.title) }
                            }
                        } else {
                            val body = remember(document) { document.bytes(this@LegalDocumentsActivity).decodeToString() }
                            Button(onClick = { exporting = document.name; save.launch(document.fileName) }) { Text("Save a copy") }
                            notice?.let { Text(it) }
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SelectionContainer { Text(body) }
                            }
                        }
                    }
                }
            }
        }
    }
}
