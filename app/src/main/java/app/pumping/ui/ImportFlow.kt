package app.pumping.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pumping.data.*
import app.pumping.sync.ImportChanged
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One opened backup file and everything the screen says about it. */
class OpenedBackup(
    internal val text: String,
    internal val plan: LegacyPlan?,
    val preview: ImportPreview,
    /** The file carries preferences that this app can use. */
    val preferences: Boolean,
) {
    val iphone get() = plan != null
    val zone get() = plan?.zone
    /** iPhone stash events that do not say what is left in the bag. */
    val unclearStash get() = plan?.records?.count { it.kind == "stash" && it.projection == "{}" } ?: 0
    val notes get() = plan?.warnings.orEmpty()
}

sealed interface ImportStep {
    data class Busy(val label: String) : ImportStep
    /** [safetySaved]: the safety backup is written, and replacing waits for the last confirmation. */
    data class Ready(val file: OpenedBackup, val notice: String? = null, val safetySaved: Boolean = false) : ImportStep
    data class Done(val file: OpenedBackup, val replaced: Boolean, val effect: ImportEffect) : ImportStep
    /** Nothing was stored. */
    data class Failed(val reason: String?) : ImportStep
}

/** Opening, previewing and importing one backup file. Nothing is stored before [merge] or [replace]. */
class ImportFlow(
    repo: Repository, settings: SettingsStore, private val scope: CoroutineScope,
    private val imported: suspend () -> Unit = {}, private val report: (success: Boolean) -> Unit = {},
) {
    private val backup = Backup(repo, settings)
    private val legacy = LegacyBackup(repo, settings)
    private var job: Job? = null
    var step by mutableStateOf<ImportStep?>(null)
        private set
    /** Preferences to use with a replacement, chosen before the safety backup. */
    private var replacePreferences = false

    fun open(read: suspend () -> String) = work("Reading the backup…") {
        val text = withContext(Dispatchers.IO) { read() }
        ImportStep.Ready(opened(text, ZoneId.systemDefault()))
    }

    /** Reads the open iPhone backup again, with the time zone it was made in. */
    fun useZone(zone: ZoneId) { val file = ready()?.file ?: return; work("Reading the backup…") { ImportStep.Ready(opened(file.text, zone)) } }

    fun merge(approved: Boolean, preferences: Boolean, restoreDeleted: Boolean) {
        val file = ready()?.file ?: return
        val shared = file.preview.shared
        store(file, "Merging…") {
            val stamp = file.preview.stamp
            file.plan?.let { legacy.importMeasured(it, false, preferences, shared && approved, stamp) }
                ?: backup.importMeasured(file.text, false, preferences, shared && approved, restoreDeleted, stamp)
        }
    }

    /** Writes the safety backup. Only then can replacing be confirmed. */
    fun saveSafety(preferences: Boolean, write: suspend (String) -> Unit) {
        val file = ready()?.file ?: return
        replacePreferences = preferences
        work("Saving your safety backup…", { ImportStep.Ready(file, "The safety backup could not be saved. Nothing was changed. Try another place.") }) {
            withContext(Dispatchers.IO) { write(backup.export()) }
            ImportStep.Ready(file, safetySaved = true)
        }
    }
    fun safetyCancelled() { ready()?.let { step = it.copy(notice = "Nothing was changed. Replacing needs a safety backup first.", safetySaved = false) } }
    fun keepRecords() { ready()?.let { step = it.copy(notice = "Nothing was changed.", safetySaved = false) } }

    fun replace() {
        val r = ready()?.takeIf { it.safetySaved } ?: return
        store(r.file, "Replacing your records…", replaced = true) {
            r.file.plan?.let { legacy.importMeasured(it, true, replacePreferences, false, null) }
                ?: backup.importMeasured(r.file.text, true, replacePreferences, false, false, null)
        }
    }

    /** Closes the file. An import that is being stored finishes first. */
    fun close() { if (job?.isActive != true) step = null else if ((step as? ImportStep.Busy)?.label == "Reading the backup…") { job?.cancel(); step = null } }

    private fun ready() = step as? ImportStep.Ready

    private suspend fun opened(text: String, zone: ZoneId): OpenedBackup = withContext(Dispatchers.IO) {
        if (text.trimStart().startsWith("{")) {
            val root = LegacyFormat.parseJson(text)
            require(root.opt("format") == "Pumping") { "This is not a Pumping backup." }
            require(root.optInt("version") in 1..7) { "This backup was made by a newer version of the app. Update the app first." }
            OpenedBackup(text, null, backup.preview(text), root.has("preferences_snapshot") || root.has("legacy_preferences"))
        } else {
            val plan = legacy.prepare(text, zone)
            OpenedBackup(text, plan, legacy.importPreview(plan), org.json.JSONObject(plan.preferences).length() > 0)
        }
    }

    private fun store(file: OpenedBackup, label: String, replaced: Boolean = false, block: suspend () -> ImportEffect) = work(label) {
        val effect = try { withContext(Dispatchers.IO) { block() } }
            catch (_: ImportChanged) {
                return@work ImportStep.Ready(opened(file.text, file.zone?.let(ZoneId::of) ?: ZoneId.systemDefault()),
                    "Your records changed in the meantime. Nothing was imported yet. These are the new numbers.")
            }
        report(true)
        imported()
        ImportStep.Done(file, replaced, effect)
    }

    private fun work(label: String, failed: (Exception) -> ImportStep = { ImportStep.Failed(reason(it)) }, block: suspend () -> ImportStep) {
        if (job?.isActive == true) return
        step = ImportStep.Busy(label)
        job = scope.launch {
            step = try { block() } catch (cancelled: CancellationException) { throw cancelled }
                catch (e: Exception) { report(false); failed(e) }
        }
    }

    /** The importers' own sentences are kept. Anything else is not meant for people. */
    private fun reason(e: Exception) = e.message?.takeIf { (e is IllegalArgumentException || e is IllegalStateException) && ' ' in it && it != "Failed requirement." }
}
