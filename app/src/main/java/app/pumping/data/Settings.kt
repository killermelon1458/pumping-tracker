package app.pumping.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import app.pumping.sync.SharedJourney
import app.pumping.domain.PumpReference
import app.pumping.domain.TimerState
import app.pumping.domain.EditorKind
import app.pumping.domain.EditorArrangement
import app.pumping.domain.TimePickerStyle
import kotlinx.coroutines.flow.*
import org.json.JSONObject

const val THEME_MODE_KEY = "themeMode"
const val GROUP_LAYOUT_KEY = "groupLayout"
const val LIGHT_SURFACE_KEY = "lightSurface"
const val PALETTE_KEY = "palette"
const val ICON_STYLE_KEY = "iconStyle"
private val APPEARANCE_KEYS = setOf(GROUP_LAYOUT_KEY, LIGHT_SURFACE_KEY, PALETTE_KEY, ICON_STYLE_KEY)

internal val INPUT_UNIT_KEYS = listOf("pumpingInputUnit", "feedingInputUnit", "stashInputUnit")

private val Context.pumpStore by preferencesDataStore("pumping_settings", produceMigrations = { listOf(TrackingPreferencesUpgrade(it)) })

data class Settings(
    val pumpingInputUnit: String = "oz",
    val feedingInputUnit: String = "oz",
    val stashInputUnit: String = "oz",
    val displayUnit: String = "oz",
    val clock24: Boolean = false,
    val dark: Boolean = true,
    val intervals: Boolean = true,
    val deep: Boolean = false,
    val fridgeDays: Int = 4,
    val freezerDays: Int = 180,
    val deepDays: Int = 365,
    val reminderMinutes: Int = 180,
    val nextPump: Long = 0,
    val pumpReference: PumpReference = PumpReference.START,
    val morningHour: Int = 7,
    val child: String = "",
    val goalStart: String = "",
    val goalEnd: String = "",
    val partsAt: Long = 0,
    val partsDays: Int = 30,
    val expiryAlerts: Boolean = false,
    val lastExpiryAlert: Long = 0,
    val savingsPerLiter: String = "0",
    val feedingMinutes: Int = 180,
    val feedingReference: PumpReference = PumpReference.START,
    val feedingAutomatic: Boolean = false,
    val feedingRecordEnd: Boolean = false,
    val timePickerStyle: TimePickerStyle = TimePickerStyle.CLOCK_FACE,
    /**
     * App-local appearance (docs/gui/GUI_STANDARD.md). [dark] keeps its meaning and remains the value exported in
     * backups and read by older versions; "Follow system" is stored separately so a downgrade keeps the last explicit
     * Light/Dark choice. None of these three is exported to backups or synchronized.
     */
    val followSystemTheme: Boolean = false,
    val groupLayout: String = "",
    val lightSurface: String = "",
    /** App-local color palette (stable enum name); empty means the product's build-time default. */
    val palette: String = "",
    val iconStyle: String = "",
) {
    /** Whether the app is dark, given the system's current dark setting. */
    fun darkTheme(systemDark: Boolean) = if (followSystemTheme) systemDark else dark

    fun days(location: String) =
        when (location) {
            "Fridge" -> fridgeDays
            "Freezer" -> freezerDays
            else -> deepDays
        }
}

class SettingsStore(
    internal val context: Context,
    private val dao: PumpDao? = null,
    isolatedStore: DataStore<Preferences>? = null,
    private val sharedJourneyWriter:(suspend(SharedJourney,Boolean)->Unit)? = null,
) {
    private val store = isolatedStore ?: context.pumpStore
    // Layouts are device-local UI preferences, not imported/exported record metadata.
    fun editorLayout(kind: EditorKind): Flow<EditorArrangement> = store.data.map {
        EditorArrangement.decode(kind, it[stringPreferencesKey("editor-layout-${kind.key}")])
    }.distinctUntilChanged()

    suspend fun saveEditorLayout(kind: EditorKind, layout: EditorArrangement) {
        store.edit { it[stringPreferencesKey("editor-layout-${kind.key}")] = layout.normalized(kind).encode() }
    }

    val timePickerStyle: Flow<TimePickerStyle> = store.data.map {
        TimePickerStyle.from(it[stringPreferencesKey("timePickerStyle")])
    }.distinctUntilChanged()

    suspend fun saveTimePickerStyle(style: TimePickerStyle) {
        store.edit { it[stringPreferencesKey("timePickerStyle")] = style.name }
    }

    val settings =
        combine(store.data, dao?.legacyPreferences() ?: flowOf(null), dao?.sharedJourney() ?: flowOf(null)) { stored, imported, journey ->
            val p = stored.toMutablePreferences()
            if (imported != null) {
                val values = normalizedUnitPreferences(JSONObject(imported.json))
                values.keys().forEach { key ->
                    val ack =
                        stored[stringPreferencesKey("legacy-ack-$key")]
                            ?: if (key in INPUT_UNIT_KEYS && !JSONObject(imported.json).has(key))
                                stored[stringPreferencesKey("legacy-ack-inputUnit")] ?: if (JSONObject(imported.json).has("unit")) stored[stringPreferencesKey("legacy-ack-unit")] else null
                            else if (
                                key == "displayUnit" && JSONObject(imported.json).has("unit")
                            )
                                stored[stringPreferencesKey("legacy-ack-unit")]
                            else null
                    if (ack != imported.token) {
                        when (val value = values.get(key)) {
                            is Boolean -> p[booleanPreferencesKey(key)] = value
                            is Int -> p[intPreferencesKey(key)] = value
                            is String -> p[stringPreferencesKey(key)] = value
                        }
                    }
                }
            }
            val previousInput = p[stringPreferencesKey("inputUnit")] ?: p[stringPreferencesKey("unit")] ?: "oz"
            // One-time, atomic fill of missing workflow keys from the effective pre-upgrade preference.
            // Imports still use the existing token overlay; migration never overwrites a retained choice.
            if (INPUT_UNIT_KEYS.any { stored[stringPreferencesKey(it)] == null }) {
                store.edit { target ->
                    INPUT_UNIT_KEYS.forEach { key ->
                        if (target[stringPreferencesKey(key)] == null) {
                            target[stringPreferencesKey(key)] = p[stringPreferencesKey(key)] ?: previousInput
                            if (imported != null) target[stringPreferencesKey("legacy-ack-$key")] = imported.token
                        }
                    }
                }
            }
            if(journey==null && sharedJourneyWriter!=null && listOf("child","goalStart","goalEnd").any{p[stringPreferencesKey(it)]?.isNotBlank()==true})
                sharedJourneyWriter.invoke(SharedJourney(name=p[stringPreferencesKey("child")] ?: "",start=p[stringPreferencesKey("goalStart")] ?: "",end=p[stringPreferencesKey("goalEnd")] ?: ""),true)
            Settings(
                pumpingInputUnit = p[stringPreferencesKey("pumpingInputUnit")] ?: previousInput,
                feedingInputUnit = p[stringPreferencesKey("feedingInputUnit")] ?: previousInput,
                stashInputUnit = p[stringPreferencesKey("stashInputUnit")] ?: previousInput,
                displayUnit =
                    p[stringPreferencesKey("displayUnit")]
                        ?: p[stringPreferencesKey("unit")]
                        ?: "oz",
                clock24 = p[booleanPreferencesKey("24h")] ?: false,
                timePickerStyle = TimePickerStyle.from(stored[stringPreferencesKey("timePickerStyle")]),
                dark = p[booleanPreferencesKey("dark")] ?: true,
                followSystemTheme = p[stringPreferencesKey(THEME_MODE_KEY)] == "system",
                groupLayout = p[stringPreferencesKey(GROUP_LAYOUT_KEY)] ?: "",
                lightSurface = p[stringPreferencesKey(LIGHT_SURFACE_KEY)] ?: "",
                palette = p[stringPreferencesKey(PALETTE_KEY)] ?: "",
                iconStyle = p[stringPreferencesKey(ICON_STYLE_KEY)] ?: "",
                intervals = p[booleanPreferencesKey("intervals")] ?: true,
                deep = p[booleanPreferencesKey("deep")] ?: false,
                fridgeDays = p[intPreferencesKey("fridge")] ?: 4,
                freezerDays = p[intPreferencesKey("freezer")] ?: 180,
                deepDays = p[intPreferencesKey("deepDays")] ?: 365,
                feedingMinutes = p[intPreferencesKey("feedingMinutes")] ?: 180,
                feedingReference = PumpReference.from(p[stringPreferencesKey("feedingReference")]),
                feedingAutomatic = stored[booleanPreferencesKey("feedingAutomatic")] ?: false,
                feedingRecordEnd = stored[booleanPreferencesKey("feedingRecordEnd")] ?: false,
                reminderMinutes = p[intPreferencesKey("reminderMinutes")] ?: 180,
                nextPump = p[longPreferencesKey("nextPump")] ?: 0,
                pumpReference = PumpReference.from(p[stringPreferencesKey("pumpReference")]),
                morningHour = p[intPreferencesKey("morningHour")] ?: 7,
                child = journey?.name ?: p[stringPreferencesKey("child")] ?: "",
                goalStart = journey?.start ?: p[stringPreferencesKey("goalStart")] ?: "",
                goalEnd = journey?.end ?: p[stringPreferencesKey("goalEnd")] ?: "",
                partsAt = p[longPreferencesKey("partsAt")] ?: 0,
                partsDays = p[intPreferencesKey("partsDays")] ?: 30,
                expiryAlerts = p[booleanPreferencesKey("expiryAlerts")] ?: false,
                lastExpiryAlert = p[longPreferencesKey("lastExpiryAlert")] ?: 0,
                savingsPerLiter = p[stringPreferencesKey("savings")] ?: "0",
            )
        }
    val pumpAlarm =
        store.data.map { p ->
            val due = p[longPreferencesKey("nextPump")] ?: 0
            PumpAlarmState(
                enabled = p[booleanPreferencesKey("pumpEnabled")] ?: (due > 0),
                due = due,
                token = p[stringPreferencesKey("pumpToken")] ?: "",
                basis = p[stringPreferencesKey("pumpBasis")] ?: "",
                snoozeAt = p[longPreferencesKey("pumpSnoozeAt")] ?: 0,
                snoozeToken = p[stringPreferencesKey("pumpSnoozeToken")] ?: "",
                visibleToken = p[stringPreferencesKey("pumpVisibleToken")] ?: "",
            )
        }

    suspend fun savePumpAlarm(state: PumpAlarmState) {
        store.edit { p ->
            p[booleanPreferencesKey("pumpEnabled")] = state.enabled
            p[longPreferencesKey("nextPump")] = state.due
            p[stringPreferencesKey("pumpToken")] = state.token
            p[stringPreferencesKey("pumpBasis")] = state.basis
            p[longPreferencesKey("pumpSnoozeAt")] = state.snoozeAt
            p[stringPreferencesKey("pumpSnoozeToken")] = state.snoozeToken
            p[stringPreferencesKey("pumpVisibleToken")] = state.visibleToken
        }
    }

    suspend fun reminderOptions(minutes: Int, reference: PumpReference, morning: Int) {
        require(minutes in 1..10080 && morning in 0..23)
        store.edit {
            it[intPreferencesKey("reminderMinutes")] = minutes
            it[stringPreferencesKey("pumpReference")] = reference.name
            it[intPreferencesKey("morningHour")] = morning
        }
    }

    val feedingAlarm = store.data.map { p ->
        FeedingAlarmState(version=p[intPreferencesKey("feedingAlarmVersion")] ?: 0,handledEvents=p[stringSetPreferencesKey("feedingHandledEvents")] ?: emptySet(),enabled=p[booleanPreferencesKey("feedingEnabled")] ?: false,
            automatic=p[booleanPreferencesKey("feedingAlarmAutomatic")] ?: false,
            due=p[longPreferencesKey("feedingDue")] ?: 0, token=p[stringPreferencesKey("feedingToken")] ?: "",
            basis=p[stringPreferencesKey("feedingBasis")] ?: "", snoozeAt=p[longPreferencesKey("feedingSnoozeAt")] ?: 0,
            snoozeToken=p[stringPreferencesKey("feedingSnoozeToken")] ?: "", visibleToken=p[stringPreferencesKey("feedingVisibleToken")] ?: "")
    }
    suspend fun saveFeedingAlarm(s: FeedingAlarmState) { store.edit { p ->
        p[intPreferencesKey("feedingAlarmVersion")]=s.version;p[stringSetPreferencesKey("feedingHandledEvents")]=s.handledEvents
        p[booleanPreferencesKey("feedingEnabled")]=s.enabled;p[booleanPreferencesKey("feedingAlarmAutomatic")]=s.automatic
        p[longPreferencesKey("feedingDue")]=s.due;p[stringPreferencesKey("feedingToken")]=s.token;p[stringPreferencesKey("feedingBasis")]=s.basis
        p[longPreferencesKey("feedingSnoozeAt")]=s.snoozeAt;p[stringPreferencesKey("feedingSnoozeToken")]=s.snoozeToken;p[stringPreferencesKey("feedingVisibleToken")]=s.visibleToken
    } }
    suspend fun feedingOptions(minutes: Int, reference: PumpReference, automatic: Boolean) {
        require(minutes in 1..10080) { "Choose a feeding interval from 1 to 10080 minutes" }
        val token=dao?.currentLegacyPreferences()?.token
        store.edit {
            it[intPreferencesKey("feedingMinutes")]=minutes;it[stringPreferencesKey("feedingReference")]=reference.name
            it[booleanPreferencesKey("feedingAutomatic")]=automatic
            if(token!=null) {it[stringPreferencesKey("legacy-ack-feedingMinutes")]=token;it[stringPreferencesKey("legacy-ack-feedingReference")]=token}
        }
    }

    val timer =
        store.data.map { p ->
            TimerState(
                id = p[stringPreferencesKey("timerId")] ?: "",
                start = p[longPreferencesKey("timerStart")] ?: 0,
                accumulated = p[longPreferencesKey("timerAccumulated")] ?: 0,
                tick = p[longPreferencesKey("timerTick")] ?: 0,
                boot = p[intPreferencesKey("timerBoot")] ?: -1,
                running = p[booleanPreferencesKey("timerRunning")] ?: false,
                targetMinutes = p[intPreferencesKey("timerTarget")] ?: 15,
                draftEnd = p[longPreferencesKey("timerEnd")] ?: 0,
            )
        }

    suspend fun string(key: String, value: String) {
        if(key in listOf("child","goalStart","goalEnd") && sharedJourneyWriter!=null) {
            val current=settings.first();sharedJourneyWriter.invoke(SharedJourney(name=if(key=="child")value else current.child,start=if(key=="goalStart")value else current.goalStart,end=if(key=="goalEnd")value else current.goalEnd),false);return
        }

        // Legacy setters are retained for explicit older callers/test fixtures, never used by editors.
        val keys = when (key) {
            "unit" -> INPUT_UNIT_KEYS + "displayUnit"
            "inputUnit" -> INPUT_UNIT_KEYS
            else -> listOf(key)
        }
        val units = keys.any { it in INPUT_UNIT_KEYS || it == "displayUnit" }
        if (units) require(value in listOf("oz", "mL"))
        val current = if (units) settings.first() else null // Finish migration before changing one key.
        val token = dao?.currentLegacyPreferences()?.token
        store.edit { p ->
            if (current != null && p[stringPreferencesKey("displayUnit")] == null)
                p[stringPreferencesKey("displayUnit")] = current.displayUnit
            keys.forEach { k ->
                p[stringPreferencesKey(k)] = value
                if (token != null) p[stringPreferencesKey("legacy-ack-$k")] = token
            }
        }
    }

    /**
     * Theme mode: "system", "light" or "dark". Light and Dark write the existing [Settings.dark] key (exactly as the
     * Profile toggle did) and clear "Follow system"; "system" leaves [Settings.dark] unchanged.
     */
    suspend fun saveThemeMode(mode: String) {
        require(mode in listOf("system", "light", "dark"))
        val token = if (mode == "system") null else dao?.currentLegacyPreferences()?.token
        store.edit { p ->
            if (mode == "system") p[stringPreferencesKey(THEME_MODE_KEY)] = "system"
            else {
                p.remove(stringPreferencesKey(THEME_MODE_KEY))
                p[booleanPreferencesKey("dark")] = mode == "dark"
                if (token != null) p[stringPreferencesKey("legacy-ack-dark")] = token
            }
        }
    }

    /** Group layout or light surface, stored by the UI's stable enum name. Unknown names read as the default. */
    suspend fun saveAppearance(key: String, value: String) {
        require(key in APPEARANCE_KEYS) { "not an appearance key: $key" }
        require(value.isNotBlank() && value.length <= 32)
        store.edit { it[stringPreferencesKey(key)] = value }
    }

    suspend fun bool(key: String, value: Boolean) {
        val token = dao?.currentLegacyPreferences()?.token
        store.edit {
            it[booleanPreferencesKey(key)] = value
            if (token != null) it[stringPreferencesKey("legacy-ack-$key")] = token
        }
    }

    suspend fun int(key: String, value: Int) {
        val token = dao?.currentLegacyPreferences()?.token
        store.edit {
            it[intPreferencesKey(key)] = value
            if (token != null) it[stringPreferencesKey("legacy-ack-$key")] = token
        }
    }

    suspend fun long(key: String, value: Long) {
        store.edit { it[longPreferencesKey(key)] = value }
    }

    suspend fun deliveryHandled(kind: String, identity: String): Boolean =
        store.data.first()[stringPreferencesKey("delivered-$kind")] == identity

    suspend fun claimDelivery(kind: String, identity: String): Boolean {
        var claimed = false
        store.edit { p ->
            val key = stringPreferencesKey("delivered-$kind")
            if (p[key] != identity) {
                p[key] = identity
                claimed = true
            }
        }
        return claimed
    }

    suspend fun saveTimer(t: TimerState) {
        store.edit { p ->
            p[stringPreferencesKey("timerId")] = t.id
            p[longPreferencesKey("timerStart")] = t.start
            p[longPreferencesKey("timerAccumulated")] = t.accumulated
            p[longPreferencesKey("timerTick")] = t.tick
            p[intPreferencesKey("timerBoot")] = t.boot
            p[booleanPreferencesKey("timerRunning")] = t.running
            p[intPreferencesKey("timerTarget")] = t.targetMinutes
            p[longPreferencesKey("timerEnd")] = t.draftEnd
        }
    }
}
