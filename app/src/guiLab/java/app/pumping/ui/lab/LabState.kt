package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class LabRoute(val title: String) {
    ROOT("Settings"),
    APPEARANCE("Appearance"),
    TRACKING("Tracking & units"),
    REMINDERS("Reminders"),
    SYNC("Synchronization"),
    BACKUP("Backup & data"),
    LEGAL("Terms & Privacy"),
    DOC_TERMS("Terms of Service"),
    DOC_PRIVACY("Privacy Policy"),
    DOC_HEALTH("Consumer Health Data Privacy Policy"),
    ABOUT("About"),
    GALLERY("Component gallery"),
    PUMP_PREVIEW("Pump preview"),
    FEEDING_PREVIEW("Feeding preview"),
    PUMP_LOG("Log pump"),
    FEEDING_LOG("Log feeding"),
    PUMP_TIMER("Pump timer"),
    PUMP_REMINDER("Next pump reminder"),
    FEEDING_REMINDER("Next feeding reminder"),
    EXPRESSIVE("Component standard"),
    FORM_DEMO("Form pattern"),
}

enum class Authorization { NONE, PENDING, GRANTED }
enum class CheckResult { IDLE, BUSY, PASSED, FAILED }

/**
 * Simulated settings content. Nothing here is read from or written to the real app: it exists only in memory
 * and every action on it is a demonstration.
 */
class LabDemo {
    /** Synthetic pump profiles saved through the form-pattern demonstration. */
    val formSaves = mutableStateListOf<DemoProfile>()
    // Tracking & units
    var displayUnit by mutableStateOf("oz")
    var pumpingInput by mutableStateOf("oz")
    var clock24 by mutableStateOf(false)
    var reference by mutableStateOf("Start")
    var deepFreezer by mutableStateOf(true)
    var intervals by mutableStateOf(true)

    // Reminders
    var reminders by mutableStateOf(true)
    var reminderHours by mutableStateOf("3 h")
    var exactAlarms by mutableStateOf(false)
    var feedingReminders by mutableStateOf(false)

    // Synchronization
    var syncEnabled by mutableStateOf(true)
    var paused by mutableStateOf(false)
    var ip by mutableStateOf(true)
    var remote by mutableStateOf(false)
    var cellular by mutableStateOf(false)
    var authorization by mutableStateOf(Authorization.NONE)
    var server by mutableStateOf(DEFAULT_SERVER)
    var serverDraft by mutableStateOf(DEFAULT_SERVER)
    var serverCheck by mutableStateOf(CheckResult.IDLE)
    var localCheck by mutableStateOf(CheckResult.IDLE)
    var remoteCheck by mutableStateOf(CheckResult.IDLE)
    var checksRun by mutableIntStateOf(0)
    var pending by mutableIntStateOf(3)
    var conflicts by mutableIntStateOf(1)
    var lastSyncedAgoMinutes by mutableIntStateOf(2)
    var syncing by mutableStateOf(false)
    var syncProgress by mutableIntStateOf(0)
    var unpaired by mutableStateOf(false)
    var identityResets by mutableIntStateOf(0)

    // Backup & data
    var autoBackup by mutableStateOf(true)
    var lastBackupDays by mutableIntStateOf(3)
    var deleteRequests by mutableIntStateOf(0)

    // Disclosure (Remote authorization) — demo choices only, never recorded as real acceptance
    var disclosureOpen by mutableStateOf(false)
    var reopenDisclosure by mutableStateOf(false)
    var ackDocuments by mutableStateOf(false)
    var ackHosted by mutableStateOf(false)

    // Gallery
    var galleryField by mutableStateOf("Kitchen tablet")
    var galleryChips by mutableStateOf(setOf("Pump"))
    var gallerySegment by mutableStateOf("Week")
    var galleryRadio by mutableStateOf("Start")
    var gallerySwitch by mutableStateOf(true)
    var lastOutcome by mutableStateOf<String?>(null)

    companion object { const val DEFAULT_SERVER = "https://arqs.voidpoint.us" }
}

/** Laboratory state. In memory for the process only; never persisted, never shared with the real app. */
class LabState(initialDark: Boolean) {
    var layout by mutableStateOf(GroupLayout.HYBRID)
    var palette by mutableStateOf(LabProductTheme.DEFAULT)
    var mode by mutableStateOf(if (initialDark) ThemeMode.DARK else ThemeMode.LIGHT)
    var density by mutableStateOf(UiDensity.COMFORTABLE)
    /** One shared value for the whole lab; process lifetime (survives navigation, rotation and closing the lab). */
    var lightSurface by mutableStateOf(LightSurface.STANDARD)
    var moreStyles by mutableStateOf(false)
    var demo by mutableStateOf(LabDemo())
        private set
    /** Synthetic tracking records, drafts and form layouts shared by every preview, form and style. */
    val tracking = LabTracking()
    /** Lab-only preview option: show the tracking screens' empty state without deleting demo records. */
    var previewEmpty by mutableStateOf(false)
    var resets by mutableLongStateOf(0L)
        private set
    val stack = mutableStateListOf(LabRoute.ROOT)
    private val scrolls = mutableMapOf<LabRoute, ScrollState>()

    val route get() = stack.last()
    fun open(route: LabRoute) { stack.add(route) }

    /** Returns false at the root, so the caller closes the laboratory. */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        val left = stack.removeAt(stack.lastIndex)
        scrolls.remove(left)
        if (demo.reopenDisclosure && left in DOCUMENTS) { demo.reopenDisclosure = false; demo.disclosureOpen = true }
        return true
    }

    fun scroll(route: LabRoute) = scrolls.getOrPut(route) { ScrollState(0) }

    /**
     * Restores every demo example, including the synthetic tracking records, drafts, timer and reminders. Style
     * choices (component style, layout, palette, mode, light surface, density) and form layouts are kept.
     */
    fun resetDemo() { demo = LabDemo(); tracking.resetRecords(LabClock.now()); previewEmpty = false; resets++ }

    /** Replaces the top route (used when one flow hands over to another, such as Timer → Log pump). */
    fun replace(route: LabRoute) { stack[stack.lastIndex] = route }

    companion object {
        val DOCUMENTS = setOf(LabRoute.DOC_TERMS, LabRoute.DOC_PRIVACY, LabRoute.DOC_HEALTH)
        private var instance: LabState? = null

        /** One process-wide instance so choices survive closing and reopening the lab, and rotation. */
        fun get(initialDark: Boolean): LabState = instance ?: LabState(initialDark).also { instance = it }
        internal fun resetForTest() { instance = null }
    }
}
