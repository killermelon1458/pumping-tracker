package app.pumping.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pumping.PumpViewModel
import app.pumping.data.Settings
import app.pumping.ui.foundation.*

/*
 * Settings pages for features that previously lived only on Profile (followup 16 CP6). Each page calls the same handler
 * as Profile ("OG Profile"): PreferenceActions for preferences, and the existing BackupControls and
 * ObservabilityControls (unchanged logic, dialogs and confirmations) for data and diagnostics.
 */

/** Units, time format and history display: the same keys Profile writes, through [PreferenceActions]. */
@Composable
fun UnitsPage(s: Settings, prefs: PreferenceActions, onBack: (() -> Unit)?) {
    AppPage("Units & time format", rememberScrollState(), onBack, backTag = "units-back") {
        AppGroup("Entry units", footer = "The unit each form starts in. Stored quantities are not changed.") {
            PreferenceActions.INPUT_UNITS.forEach { unit ->
                row { ChoiceRow(unit.label.removeSuffix(" Input Units"), null, Icons.Outlined.Straighten, Accent.PRIMARY) {
                    ChoiceGroup(PreferenceActions.UNITS, unit.value(s), { it }, { prefs.inputUnit(unit.key, it) },
                        tag = "units-${unit.key}")
                } }
            }
        }
        AppGroup("Display", footer = "Switching display units never changes saved records.") {
            row { ChoiceRow("Display units", null, Icons.Outlined.Visibility, Accent.ALT) {
                ChoiceGroup(PreferenceActions.UNITS, s.displayUnit, { it }, prefs::displayUnit, tag = "units-display")
            } }
            row { ChoiceRow("Time format", null, Icons.Outlined.Schedule, Accent.INFO) {
                ChoiceGroup(listOf("12h", "24h"), if (s.clock24) "24h" else "12h", { it }, { prefs.clock24(it == "24h") }, tag = "units-clock")
            } }
            row { SwitchRow("Time between pumps", s.intervals, prefs::intervals,
                "Show the time since the previous pump or feed in history", Icons.Outlined.Timelapse, Accent.SUCCESS) }
        }
    }
}

/** Backup & restore. Importing is a nested page ([ImportPage]); leaving it closes the file and changes nothing. */
@Composable
fun BackupPage(vm: PumpViewModel, onReviews: () -> Unit, onBack: (() -> Unit)?) {
    val page = app.pumping.ui.shell.LocalSettingsPage.current
    val flow = vm.importFlow
    val context = androidx.compose.ui.platform.LocalContext.current
    val peer by remember(context) { syncDeviceNameSource(context)?.pairedName ?: kotlinx.coroutines.flow.flowOf(null) }.collectAsStateWithLifecycle(null)
    val importing = flow.step != null && (page == null || page.sub == IMPORT_PAGE)
    val close = { flow.close(); page?.finishSub(); Unit }
    if (importing) ImportPage(flow, peer, onReviews = { close(); onReviews() }, onClose = close)
    else {
        LaunchedEffect(Unit) { flow.close() } // left with system Back, or restored without its file
        AppPage("Backup & restore", rememberScrollState(), onBack, backTag = "backup-back") {
            BackupControls(vm) { read -> flow.open(read); page?.openSub(IMPORT_PAGE) }
        }
    }
}
private const val IMPORT_PAGE = "import"

/** Diagnostics: Profile's observability controls, unchanged (debug mode, saving and clearing with confirmation). */
@Composable
fun DiagnosticsPage(vm: PumpViewModel, onBack: (() -> Unit)?) {
    AppPage("Diagnostics", rememberScrollState(), onBack, backTag = "diagnostics-back") {
        ObservabilityControls(vm)
    }
}

/* ---------- Profile (followup 17 CP2) ---------- */

/**
 * Settings → Profile, at the top of Settings: the journey and goal, and this device's synchronization name. The journey
 * editor is a nested detail (it replaces this page, with Back to it); the device name is the existing synchronization
 * setting ([SyncDeviceNameSource]), the same value Settings → Synchronization shows.
 */
@Composable
fun ProfilePage(journey: JourneyActions, s: Settings, deviceName: SyncDeviceNameSource?, onBack: (() -> Unit)?) {
    val page = app.pumping.ui.shell.LocalSettingsPage.current
    if (page?.sub == JOURNEY_SUB) {
        JourneyForm(journey, s, onClose = page::closeSub, onSaved = page::finishSub)
        return
    }
    AppPage("Profile", rememberScrollState(), onBack, backTag = "profile-back") {
        AppGroup("Journey", footer = "A name is optional. Store only information you are comfortable keeping on this device.") {
            row { NavRow(s.child.ifBlank { "Your pumping journey" }, journeySummary(s), Icons.Outlined.Flag, Accent.ALT,
                tag = "profile-journey") { page?.openSub(JOURNEY_SUB) } }
        }
        AppGroup("This device", footer = if (deviceName != null)
            "The same name as Settings → Synchronization → This device. Changing it does not pair, register or turn on synchronization."
            else null) {
            if (deviceName != null) row(leading = false) { ContentRow { DeviceNameField(deviceName) } }
            else row { InfoRow("Device name", "Only in builds with synchronization", Icons.Outlined.Smartphone) }
        }
    }
}

const val JOURNEY_SUB = "journey"

/** How the journey editor saves: the app passes `vm::launch` and the repository's `saveSharedJourney`. */
typealias JourneyActions = FormActions<app.pumping.sync.SharedJourney>

fun journeySummary(s: Settings): String = listOfNotNull(
    s.goalStart.ifBlank { null }?.let { "Start $it" }, s.goalEnd.ifBlank { null }?.let { "Goal $it" },
).joinToString(" · ").ifBlank { "No goal set · your records belong to you" }

@androidx.compose.runtime.Immutable
data class JourneyDraft(val name: String, val start: String, val end: String)

private val JourneyDraftSaver = androidx.compose.runtime.saveable.Saver<JourneyDraft, Any>(
    save = { arrayListOf(it.name, it.start, it.end) },
    restore = { @Suppress("UNCHECKED_CAST") (it as List<String>).let { v -> JourneyDraft(v[0], v[1], v[2]) } },
)

/** The journey editor's validation: the same accepted values as before (ISO dates, goal after start). */
fun journeyErrors(d: JourneyDraft): Map<String, String> = buildMap {
    val start = runCatching { java.time.LocalDate.parse(d.start) }.getOrNull()
    val end = runCatching { java.time.LocalDate.parse(d.end) }.getOrNull()
    if (start == null) put("start", "Enter a date as YYYY-MM-DD")
    if (end == null) put("end", "Enter a date as YYYY-MM-DD")
    if (start != null && end != null && end <= start) put("end", "The goal date must be after the start date")
}

/**
 * Journey & goal, rebuilt on the shared form contract: the same fields, defaults (start: saved or today), validation
 * and save ([app.pumping.data.PumpRepository.saveSharedJourney], a synchronized record) as the former GoalEditor.
 * Used by Settings → Profile and by the Stats goal entry point.
 */
@Composable
fun JourneyForm(journey: JourneyActions, s: Settings, onClose: () -> Unit, onSaved: () -> Unit) {
    val initial = androidx.compose.runtime.remember {
        JourneyDraft(s.child, s.goalStart.ifBlank { java.time.LocalDate.now().toString() }, s.goalEnd)
    }
    val draft = rememberFormDraft(initial, JourneyDraftSaver, ::journeyErrors)
    val guard = rememberSaveGuard()
    val back = app.pumping.ui.shell.guardedLeave(draft.dirty, onClose)
    val d = draft.draft
    AppPage("Journey & goal", rememberScrollState(), back, backTag = "journey-back") {
        AppGroup(footer = "Your journey is shared with a paired device. A name is optional.") {
            row(leading = false) { ContentRow {
                AppTextField("Journey name (optional)", d.name, { v -> draft.update("name") { it.copy(name = v) } }, tag = "journey-name")
                AppTextField("Start date (YYYY-MM-DD)", d.start, { v -> draft.update("start") { it.copy(start = v) } },
                    error = draft.visibleError("start"), tag = "journey-start")
                AppTextField("Goal date (YYYY-MM-DD)", d.end, { v -> draft.update("end") { it.copy(end = v) } },
                    error = draft.visibleError("end"), tag = "journey-end")
            } }
        }
        PrimaryButton("Save", {
            guard.run {
                if (!draft.attemptSave()) false else {
                    val value = draft.draft
                    journey.launch {
                        var ok = false
                        try {
                            journey.save(app.pumping.sync.SharedJourney(name = value.name,
                                start = java.time.LocalDate.parse(value.start).toString(), end = java.time.LocalDate.parse(value.end).toString()))
                            ok = true
                        } finally { guard.completed(ok) }
                        draft.committed(value)
                        onSaved()
                    }
                    null
                }
            }
        }, androidx.compose.ui.Modifier.fillMaxWidth().testTag("journey-save"), busy = guard.saving)
    }
}

/**
 * The synchronization device name, edited exactly as on the Synchronization screen: the runtime's validation, saved
 * automatically after a short pause, and a pending name is saved when leaving (screen stop or closing this page).
 */
@Composable
fun DeviceNameField(source: SyncDeviceNameSource) {
    val saved by source.name.collectAsStateWithLifecycle(source.current)
    var text by rememberSaveable { mutableStateOf(source.current) }
    var failed by remember { mutableStateOf(false) }
    val pending = source.clean(text) != saved
    LaunchedEffect(text) {
        if (source.clean(text) == source.current) return@LaunchedEffect
        kotlinx.coroutines.delay(DEVICE_NAME_SAVE_DELAY_MS)
        failed = try { source.save(text); false }
        catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (_: Exception) { true }
    }
    val current by rememberUpdatedState(text)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        fun flush() { if (source.clean(current) != source.current) source.saveDetached(current) }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event -> if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) flush() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); flush() }
    }
    AppTextField("Device name", text, { text = it.take(48) }, tag = "profile-device-name",
        helper = when { failed -> "Could not save the device name. The previous name is kept."
            pending -> "Shown on the paired device. Saving…"
            else -> "Shown on the paired device. Saved automatically." })
}

/** The same pause as the Synchronization screen's device-name autosave. */
const val DEVICE_NAME_SAVE_DELAY_MS = 700L

/* ---------- Storage durations and Savings assumptions (followup 17 CP4) ---------- */

/** How a Settings form saves: the app passes `vm::launch` (which reports failures) and the existing store writes. */
class FormActions<T>(val launch: (suspend () -> Unit) -> Unit, val save: suspend (T) -> Unit)

@androidx.compose.runtime.Immutable
data class StorageDraft(val fridge: String, val freezer: String, val deep: String, val alerts: Boolean)

/** Validated storage durations, written to the same keys as before (fridge, freezer, deepDays, expiryAlerts). */
data class StorageDurations(val fridge: Int, val freezer: Int, val deep: Int, val alerts: Boolean)

private val StorageDraftSaver = androidx.compose.runtime.saveable.Saver<StorageDraft, Any>(
    save = { arrayListOf(it.fridge, it.freezer, it.deep, it.alerts.toString()) },
    restore = { @Suppress("UNCHECKED_CAST") (it as List<String>).let { v -> StorageDraft(v[0], v[1], v[2], v[3].toBoolean()) } },
)

/** The same accepted values as the former sheet: whole days from 1 to 3650 for each location. */
fun storageDays(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..3650 }

fun storageErrors(d: StorageDraft): Map<String, String> = buildMap {
    listOf("fridge" to d.fridge, "freezer" to d.freezer, "deep" to d.deep).forEach { (k, v) ->
        if (storageDays(v) == null) put(k, "Enter whole days from 1 to 3650")
    }
}

/**
 * Settings → Storage durations on the shared form contract. Same fields (the deep freezer duration stays, used when the
 * Deep freezer location is on), validation and save as the former sheet; durations apply to new bags only.
 */
@Composable
fun StoragePage(actions: FormActions<StorageDurations>, s: Settings, onClose: () -> Unit) {
    val initial = remember { StorageDraft(s.fridgeDays.toString(), s.freezerDays.toString(), s.deepDays.toString(), s.expiryAlerts) }
    val draft = rememberFormDraft(initial, StorageDraftSaver, ::storageErrors)
    val guard = rememberSaveGuard()
    val back = app.pumping.ui.shell.guardedLeave(draft.dirty, onClose)
    val d = draft.draft
    AppPage("Storage durations", rememberScrollState(), back, backTag = "storage-back") {
        AppGroup("Estimated storage (days)",
            footer = "Durations apply to new bags. Existing bags keep their saved estimates. These are estimates, not medical or food-safety guarantees.") {
            row(leading = false) { ContentRow {
                AppTextField("Fridge (days)", d.fridge, { v -> draft.update("fridge") { it.copy(fridge = v) } },
                    error = draft.visibleError("fridge"), keyboard = androidx.compose.ui.text.input.KeyboardType.Number, tag = "storage-fridge")
                AppTextField("Freezer (days)", d.freezer, { v -> draft.update("freezer") { it.copy(freezer = v) } },
                    error = draft.visibleError("freezer"), keyboard = androidx.compose.ui.text.input.KeyboardType.Number, tag = "storage-freezer")
                AppTextField("Deep freezer (days)", d.deep, { v -> draft.update("deep") { it.copy(deep = v) } },
                    error = draft.visibleError("deep"), keyboard = androidx.compose.ui.text.input.KeyboardType.Number, tag = "storage-deep",
                    helper = if (s.deep) null else "Used when the Deep freezer location is on (Settings → Stash).")
            } }
        }
        AppGroup("Alerts") {
            row { SwitchRow("Expiry alerts", d.alerts, { v -> draft.update { it.copy(alerts = v) } },
                summary = "Notify before stored milk reaches its estimated date", icon = Icons.Outlined.Notifications, accent = Accent.ALT) }
        }
        PrimaryButton("Save", {
            guard.run {
                if (!draft.attemptSave()) false else {
                    val value = draft.draft
                    actions.launch {
                        var ok = false
                        try {
                            actions.save(StorageDurations(storageDays(value.fridge)!!, storageDays(value.freezer)!!, storageDays(value.deep)!!, value.alerts))
                            ok = true
                        } finally { guard.completed(ok) }
                        draft.committed(value)
                        onClose()
                    }
                    null
                }
            }
        }, androidx.compose.ui.Modifier.fillMaxWidth().testTag("storage-save"), busy = guard.saving)
    }
}

/** The same accepted values as the former sheet: a decimal cost from 0 to 1,000,000 (stored as plain text). */
fun savingsRate(text: String): java.math.BigDecimal? = text.trim().toBigDecimalOrNull()
    ?.takeIf { it >= java.math.BigDecimal.ZERO && it <= java.math.BigDecimal("1000000") }

private val StringSaver = androidx.compose.runtime.saveable.Saver<String, Any>(save = { it }, restore = { it as String })

/** Settings → Savings assumptions on the shared form contract; the savings calculation is unchanged. */
@Composable
fun SavingsPage(actions: FormActions<java.math.BigDecimal>, s: Settings, onClose: () -> Unit) {
    val draft = rememberFormDraft(remember { s.savingsPerLiter }, StringSaver) { v ->
        if (savingsRate(v) == null) mapOf("rate" to "Enter a cost from 0 to 1,000,000") else emptyMap()
    }
    val guard = rememberSaveGuard()
    val back = app.pumping.ui.shell.guardedLeave(draft.dirty, onClose)
    AppPage("Savings assumptions", rememberScrollState(), back, backTag = "savings-back") {
        AppGroup(footer = "Use your own local currency consistently. Savings use only inventory withdrawals marked Feeding, excluding donation, other use and discards.") {
            row(leading = false) { ContentRow {
                AppTextField("Estimated formula cost per liter", draft.draft, { v -> draft.update("rate") { v } },
                    error = draft.visibleError("rate"), keyboard = androidx.compose.ui.text.input.KeyboardType.Decimal, tag = "savings-rate")
            } }
        }
        PrimaryButton("Save", {
            guard.run {
                if (!draft.attemptSave()) false else {
                    val value = draft.draft
                    actions.launch {
                        var ok = false
                        try { actions.save(savingsRate(value)!!); ok = true } finally { guard.completed(ok) }
                        draft.committed(value)
                        onClose()
                    }
                    null
                }
            }
        }, androidx.compose.ui.Modifier.fillMaxWidth().testTag("savings-save"), busy = guard.saving)
    }
}


/* ---------- Privacy & About (followup 17 CP6) ---------- */

/**
 * Privacy & About: read-only, no Save, top-left Back. The same privacy statements as before. The former sentence about
 * the screenshot reference application was removed: it is not a license, attribution or legal notice (Pumping uses
 * original artwork and no third-party assets that require one); the legal documents live in Terms & Privacy.
 */
@Composable
fun AboutPage(onBack: (() -> Unit)?, version: String = app.pumping.BuildConfig.VERSION_NAME) {
    AppPage("Privacy & About", rememberScrollState(), onBack, backTag = "about-back") {
        AppGroup("Privacy") {
            row(leading = false) { ContentRow {
                androidx.compose.material3.Text(if (app.pumping.BuildConfig.TRACKING_SYNC)
                    "Tracking stays on this device until you choose to synchronize or export it. Synchronization sends end-to-end encrypted tracking records to the device you approve. Device settings, timers and reminders stay local. Android system backups are disabled."
                else
                    "Pumping stores your sessions, milk inventory and settings locally. No account, advertisements or automatic telemetry. Android system backups are disabled for these sensitive records.")
                if (app.pumping.BuildConfig.TRACKING_SYNC) {
                    androidx.compose.material3.Text("The optional remote relay temporarily holds end-to-end encrypted updates until the paired device collects them. The relay can see network addresses, routing identifiers, timing and message sizes. Use only the local network (IP) connection to avoid the relay.")
                    androidx.compose.material3.Text("Unpairing stops further sharing from this device. Copies already received can remain on the other device. If a device's long-term key is stolen, earlier encrypted messages retained elsewhere may be exposed.")
                }
            } }
        }
        AppGroup("Your files") {
            row(leading = false) { ContentRow {
                androidx.compose.material3.Text("You control backup files. Exported JSON and CSV files contain private records and are not encrypted by Pumping. Store them securely.")
                androidx.compose.material3.Text("Uninstalling removes local data. Export a backup before switching devices. Reminders and storage estimates are organizational aids.")
            } }
        }
        AppGroup("About Pumping") {
            row { InfoRow("Version", version, Icons.Outlined.Info) }
        }
    }
}
