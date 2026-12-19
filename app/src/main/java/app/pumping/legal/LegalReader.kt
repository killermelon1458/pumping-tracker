package app.pumping.legal

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import app.pumping.ui.foundation.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Remote synchronization authorization as Terms & Privacy shows it: the existing grant, read for display only. */
data class SyncConsentState(
    val origin: String,
    /** The existing grant ([RemoteAuthorizationStore.allows]) for [origin]. */
    val authorized: Boolean,
    /** Grants are possible in this build (development review builds only). */
    val available: Boolean,
    /** Remote is turned on and waiting for authorization; accepting lets it resume (as the updated-terms prompt does). */
    val waiting: Boolean,
)

/**
 * The synchronization runtime's authorization, for the Terms & Privacy entry (followup 17 CP7). [state] only reads;
 * [reviewIntent] opens the existing authorization dialog alone (no other synchronization screen, foreground pass or
 * configuration). Null in builds without synchronization.
 */
interface SyncConsentSource {
    fun state(): SyncConsentState
    fun reviewIntent(context: Context): Intent
}

fun syncConsentSource(context: Context): SyncConsentSource? {
    if (!app.pumping.BuildConfig.TRACKING_SYNC || app.pumping.isScenarioProcess(context)) return null
    return runCatching {
        Class.forName("app.pumping.sync.preview.SyncConsentBridge").getMethod("create", Context::class.java)
            .invoke(null, context.applicationContext) as SyncConsentSource
    }.getOrNull()
}

/**
 * Terms & Privacy: document chooser and reader (followup 17 CP7). Wide: chooser on the left, the selected document on
 * the right (two panes); compact: chooser, then the reader with top-left Back. Exact document contents; "Download"
 * saves a copy as before. [consent] adds the remote authorization entry (Settings only).
 */
@Composable
internal fun LegalReader(
    selected: LegalDocument?,
    onSelect: (LegalDocument) -> Unit,
    onCloseDocument: () -> Unit,
    onBack: (() -> Unit)?,
    consent: SyncConsentSource? = null,
) {
    ListDetail(
        showDetail = selected != null,
        list = { twoPane -> LegalChooser(if (twoPane) selected ?: LegalDocument.TERMS else null, onSelect, onBack, consent) },
        detail = { twoPane -> LegalDocumentView(selected ?: LegalDocument.TERMS, if (twoPane) null else onCloseDocument) },
    )
}

@Composable
private fun LegalChooser(shown: LegalDocument?, onSelect: (LegalDocument) -> Unit, onBack: (() -> Unit)?, consent: SyncConsentSource?) {
    AppPage("Terms & Privacy", rememberScrollState(), onBack, subtitle = "Development drafts · Effective dates pending", backTag = "legal-back") {
        AppGroup("Documents") {
            LegalDocument.entries.forEach { d ->
                row { NavRow(d.title, null, Icons.Outlined.Description, Accent.NEUTRAL, tag = "legal-doc-${d.name}", selected = d == shown) { onSelect(d) } }
            }
        }
        if (consent != null) ConsentGroup(consent)
    }
}

@Composable
private fun ConsentGroup(consent: SyncConsentSource) {
    val context = LocalContext.current
    var state by remember { mutableStateOf(consent.state()) }
    // Re-read after returning from the authorization dialog (another activity).
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) state = consent.state() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val host = state.origin.removePrefix("https://")
    AppGroup("Remote synchronization", footer = when {
        !state.available -> null
        state.waiting -> "Remote is turned on and waiting for this authorization. Accepting lets it resume with your paired device."
        else -> "Uses the same authorization as Synchronization. Reading or downloading these documents authorizes nothing. Accepting does not turn on Remote, register this device or contact the server; turn on Remote in Synchronization when you want it."
    }) {
        row { InfoRow("Authorization", when {
            state.authorized -> "Accepted for $host"
            !state.available -> "Not available in this build"
            else -> "Not accepted"
        }, Icons.Outlined.VerifiedUser, if (state.authorized) Accent.SUCCESS else Accent.NEUTRAL) }
        if (!state.available) row(leading = false) {
            PrerequisiteNote("Remote remains unavailable in this build pending approval of the service disclosures.", null, null, indented = false)
        } else row(leading = false) { ContentRow {
            SecondaryButton(if (state.authorized) "Review authorization" else "Review and accept…",
                { context.startActivity(consent.reviewIntent(context)) }, Modifier.fillMaxWidth().testTag("legal-consent"),
                icon = Icons.Outlined.CloudSync)
        } }
    }
}

@Composable
private fun LegalDocumentView(document: LegalDocument, onBack: (() -> Unit)?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var notice by rememberSaveable(document) { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(document.bytes(context)) }
                }.isSuccess
            }
            notice = if (saved) "Copy saved." else "Could not save the copy."
        }
    }
    val body = remember(document) { document.bytes(context).decodeToString() }
    AppPage(document.title, rememberScrollState(), onBack, subtitle = "Development draft · Effective date pending", backTag = "legal-reader-back",
        trailing = { AppTextButton("Download", { notice = null; save.launch(document.fileName) }, Icons.Outlined.Download,
            modifier = Modifier.testTag("legal-download")) }) {
        notice?.let { StatusBanner(if (it == "Copy saved.") StatusKind.SUCCESS else StatusKind.ERROR, it) }
        SelectionContainer { Text(body, Modifier.testTag("legal-body"), style = MaterialTheme.typography.bodyMedium) }
    }
}

/**
 * Settings → Terms & Privacy. The selected document is the page's nested route (saved with Settings; compact Back
 * returns to the chooser). On wide windows the page owns both panes ([app.pumping.ui.shell.SettingsEntry.ownsPanes]).
 */
@Composable
fun LegalPage(onBack: (() -> Unit)?, consent: SyncConsentSource?) {
    val page = app.pumping.ui.shell.LocalSettingsPage.current
    var local by rememberSaveable { mutableStateOf<String?>(null) }
    val sub = if (page != null) page.sub else local
    val selected = sub?.let { s -> LegalDocument.entries.find { it.name == s } }
    LegalReader(selected,
        onSelect = { d -> if (page != null) page.openSub(d.name) else local = d.name },
        onCloseDocument = { if (page != null) page.closeSub() else local = null },
        onBack = onBack, consent = consent)
}
