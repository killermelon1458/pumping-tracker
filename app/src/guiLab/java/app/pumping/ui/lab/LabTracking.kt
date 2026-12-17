package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pumping.data.BreastfeedingStatus
import app.pumping.data.Feeding
import app.pumping.data.FeedingSource
import app.pumping.data.FormulaProfile
import app.pumping.data.PhaseKind
import app.pumping.data.PowerPumpStatus
import app.pumping.data.PumpProfile
import app.pumping.data.PumpType
import app.pumping.data.Session
import app.pumping.data.SessionPhase
import app.pumping.data.Settings
import app.pumping.domain.TimePickerStyle
import app.pumping.data.validateFeeding
import app.pumping.domain.BottleAmounts
import app.pumping.domain.BottleField
import app.pumping.domain.EditorArrangement
import app.pumping.domain.EditorKind
import app.pumping.domain.FeedingSelection
import app.pumping.domain.FeedingTiming
import app.pumping.domain.PumpReference
import app.pumping.domain.QuickLogTiming
import app.pumping.domain.TimeField
import app.pumping.domain.Volume
import app.pumping.domain.durationMinutes
import app.pumping.domain.durationSeconds
import app.pumping.domain.expiry
import app.pumping.domain.nextReminder
import app.pumping.domain.phaseTotals
import app.pumping.domain.pumpReferenceTime
import app.pumping.domain.validateSession
import app.pumping.domain.validateSessionPhases
import java.time.ZoneId

/*
 * In-memory tracking model for the design laboratory. Uses the real record classes and pure domain helpers so the
 * previews and forms behave like the app, but nothing here touches the database, repository, settings storage, synchronization,
 * the relay, alarms, jobs or notifications. Lifetime: the process (held by LabState); never persisted.
 */

/** A demo stash bag (the real Bag entity is not used: no inventory movements are simulated). */
data class LabBag(val id: String, val number: Int, val volume: Long, val remaining: Long, val location: String,
                  val stored: Long, val expires: Long, val sourceSession: String?)

/** A demo withdrawal from a bag for a feeding. Deleting a feeding keeps it, as in the app (no implicit refund). */
data class LabWithdrawal(val id: String, val feedingId: String?, val bagId: String, val amount: Long)

/** One hoisted layout per editor kind, so each form keeps its own arrangement across navigation and style changes. */
class LabLayoutStore {
    val saved = EditorKind.entries.associateWith { mutableStateOf<String?>(EditorArrangement.default(it).encode()) }
    val draft = EditorKind.entries.associateWith { mutableStateOf("") }
    val mode = EditorKind.entries.associateWith { mutableStateOf(false) }
    fun arrangement(kind: EditorKind) = EditorArrangement.decode(kind, saved.getValue(kind).value)
}

/** Simulated foreground timer. Time is computed from the clock, so leaving the page does not lose it. */
data class LabTimer(val startedAt: Long = 0, val accumulated: Long = 0, val runningSince: Long = 0, val targetMinutes: Int = 15) {
    val started get() = startedAt > 0
    val running get() = runningSince > 0
    fun elapsed(now: Long) = accumulated + if (running) (now - runningSince).coerceAtLeast(0) else 0
}

class LabTracking(seedNow: Long = LabClock.now(), private val zone: ZoneId = ZoneId.systemDefault()) {
    private var counter = 0
    private fun id(prefix: String) = "lab-$prefix-${++counter}"

    val pumps = listOf(
        PumpProfile(id = "lab-pump-a", type = PumpType.STATIONARY, nickname = "Double electric (demo)"),
        PumpProfile(id = "lab-pump-b", type = PumpType.MANUAL, nickname = "Hand pump (demo)"),
    )
    val formulas = listOf(
        FormulaProfile(id = "lab-formula-a", name = "Demo formula A"),
        FormulaProfile(id = "lab-formula-b", name = "Demo formula B", brand = "Sample"),
    )

    var sessions by mutableStateOf(emptyList<Session>()); private set
    var phases by mutableStateOf(emptyMap<String, List<SessionPhase>>()); private set
    var feedings by mutableStateOf(emptyList<Feeding>()); private set
    var bags by mutableStateOf(emptyList<LabBag>()); private set
    var withdrawals by mutableStateOf(emptyList<LabWithdrawal>()); private set

    var pumpReminderAt by mutableStateOf<Long?>(null)
    var feedingAutomatic by mutableStateOf(false)
    var feedingMinutes by mutableIntStateOf(180)
    var feedingReminderAt by mutableStateOf<Long?>(null)
    var feedingInputUnit by mutableStateOf("oz")
    var feedingRecordEnd by mutableStateOf(false)
    var pickerStyle by mutableStateOf(TimePickerStyle.CLOCK_FACE)
    var timer by mutableStateOf(LabTimer())

    var pumpDraft by mutableStateOf<PumpDraft?>(null)
    var feedingDraft by mutableStateOf<FeedingDraft?>(null)
    val layouts = LabLayoutStore()
    var saves by mutableIntStateOf(0); private set

    init { seed(seedNow) }

    /** Settings for the previews and forms, from the lab's simulated Tracking & units choices. */
    fun settings(d: LabDemo) = Settings(
        pumpingInputUnit = d.pumpingInput, feedingInputUnit = feedingInputUnit, stashInputUnit = d.pumpingInput,
        displayUnit = d.displayUnit, clock24 = d.clock24, intervals = d.intervals, deep = d.deepFreezer,
        reminderMinutes = (d.reminderHours.filter { it.isDigit() }.toIntOrNull() ?: 3) * 60,
        pumpReference = if (d.reference == "End") PumpReference.END else PumpReference.START,
        feedingMinutes = feedingMinutes, feedingAutomatic = feedingAutomatic, feedingRecordEnd = feedingRecordEnd,
        timePickerStyle = pickerStyle,
    )

    fun stashedSessionIds() = bags.mapNotNull { it.sourceSession }.toSet()
    fun detailedSessionIds() = phases.filterValues { it.isNotEmpty() }.keys

    /* ---------- Pump records ---------- */

    fun savePump(d: PumpDraft, s: Settings, now: Long): String? {
        if (pumpDraft !== d || d.saved) return null // duplicate Save, or a stale form
        val built = d.build(s) ?: return null
        val (session, sessionPhases) = built
        val newBags = d.allocations(s, session) ?: return null
        val existing = sessions.firstOrNull { it.id == session.id }
        val record = session.copy(created = existing?.created ?: now, updated = now)
        sessions = (sessions.filterNot { it.id == record.id } + record).sortedByDescending { it.start }
        phases = phases - record.id + (if (sessionPhases.isEmpty()) emptyMap() else mapOf(record.id to sessionPhases))
        var number = (bags.maxOfOrNull { it.number } ?: 0)
        bags = bags + newBags.map { (amount, location) ->
            LabBag(id("bag"), ++number, amount, amount, location, record.end,
                expiry(record.end, s.days(location), zone), record.id)
        }
        if (d.reminder) pumpReminderAt = d.remindAt
        d.saved = true
        pumpDraft = null
        saves++
        return record.id
    }

    fun deletePump(id: String) {
        sessions = sessions.filterNot { it.id == id }
        phases = phases - id
        // As in the app (foreign key SET NULL), bags made from the session stay in the stash.
        bags = bags.map { if (it.sourceSession == id) it.copy(sourceSession = null) else it }
        if (pumpDraft?.editId == id) pumpDraft = null
    }

    fun beginPump(s: Settings, now: Long, existing: Session? = null, timed: LabTimer? = null): PumpDraft =
        PumpDraft.create(this, s, now, existing, existing?.let { phases[it.id] }.orEmpty(), timed).also { pumpDraft = it }

    /* ---------- Feeding records ---------- */

    fun saveFeeding(d: FeedingDraft, now: Long): String? {
        if (feedingDraft !== d || d.saved) return null
        val record = d.build(now) ?: return null
        val requests = d.withdrawalRequests() ?: return null
        val existing = feedings.firstOrNull { it.id == record.id }
        val stored = record.copy(created = existing?.created ?: now, updated = now,
            revision = (existing?.revision ?: 0) + 1)
        feedings = (feedings.filterNot { it.id == stored.id } + stored).sortedByDescending { it.start }
        requests.forEach { (bagId, amount) ->
            bags = bags.map { if (it.id == bagId) it.copy(remaining = it.remaining - amount) else it }
            withdrawals = withdrawals + LabWithdrawal(id("withdrawal"), stored.id, bagId, amount)
        }
        if (feedingAutomatic) feedingReminderAt = nextReminder(stored.start, feedingMinutes)
        d.saved = true
        feedingDraft = null
        saves++
        return stored.id
    }

    fun deleteFeeding(id: String) {
        feedings = feedings.filterNot { it.id == id }
        withdrawals = withdrawals.map { if (it.feedingId == id) it.copy(feedingId = null) else it }
        if (feedingDraft?.editId == id) feedingDraft = null
    }

    fun beginFeeding(s: Settings, now: Long, existing: Feeding? = null): FeedingDraft =
        FeedingDraft.create(this, s, now, existing).also { feedingDraft = it }

    /* ---------- Seed ---------- */

    private fun seed(now: Long) {
        fun oz(v: String) = Volume.parse(v, "oz")
        val h = 3_600_000L
        val m = 60_000L
        fun pump(ago: Long, minutes: Long, volume: Long, left: Long? = null, right: Long? = null, notes: String = "",
                 breastfed: BreastfeedingStatus = BreastfeedingStatus.UNKNOWN, power: PowerPumpStatus = PowerPumpStatus.NORMAL,
                 elapsedKnown: Boolean = true, mode: String = "MANUAL", pump: String? = "lab-pump-a", span: Long = minutes): Session {
            val end = now - ago
            return Session(id("session"), end - span * m, end, minutes * 60, volume, left, right, notes, mode, end, end,
                breastfed, pump, power, elapsedKnown)
        }
        val power = pump(26 * h, 40, oz("5.25"), power = PowerPumpStatus.POWER, span = 60, notes = "Demo: power pump with intervals")
        sessions = listOf(
            pump(2 * h + 20 * m, 18, oz("2.25") + oz("2.5"), oz("2.25"), oz("2.5"), breastfed = BreastfeedingStatus.YES),
            pump(5 * h + 40 * m, 15, oz("3.75"), mode = "TIMER"),
            pump(9 * h, 20, oz("4"), notes = "Demo note: evening session"),
            power,
            pump(30 * h, 16, oz("3"), pump = "lab-pump-b", breastfed = BreastfeedingStatus.NO),
            pump(34 * h, 12, 0L, notes = "Demo: no milk expressed"),
            pump(50 * h, 20, oz("4.25"), power = PowerPumpStatus.POWER, elapsedKnown = false, span = 20),
            pump(55 * h, 15, oz("3.5"), power = PowerPumpStatus.UNKNOWN),
        ).sortedByDescending { it.start }
        phases = mapOf(power.id to listOf(PhaseKind.PUMP to 1200L, PhaseKind.REST to 600L, PhaseKind.PUMP to 600L,
            PhaseKind.REST to 600L, PhaseKind.PUMP to 600L).mapIndexed { i, (k, sec) -> SessionPhase(id("phase"), power.id, i, k, sec) })
        val source = sessions.first { it.notes.startsWith("Demo note") }
        bags = listOf(
            LabBag(id("bag"), 1, oz("4"), oz("4"), "Fridge", source.end, expiry(source.end, 4, zone), source.id),
            LabBag(id("bag"), 2, oz("5"), oz("3"), "Freezer", now - 80 * h, expiry(now - 80 * h, 180, zone), null),
        )
        fun feed(ago: Long, total: Long, source: FeedingSource = FeedingSource.UNKNOWN, milk: Long? = null, formula: Long? = null,
                 formulaId: String? = null, formulaName: String = "", nursing: Boolean = false, nursed: Long? = null,
                 minutes: Long? = null, notes: String = ""): Feeding {
            val start = now - ago
            return Feeding(id("feeding"), start, minutes?.let { start + it * m }, total, source, milk, formula, formulaId,
                formulaName, notes, start, start, 1, nursing, nursed)
        }
        feedings = listOf(
            feed(1 * h + 10 * m, oz("3"), FeedingSource.BREAST_MILK, minutes = 20),
            feed(4 * h, oz("4"), FeedingSource.MIXED, oz("2.5"), oz("1.5"), "lab-formula-a", "Demo formula A"),
            feed(7 * h + 30 * m, 0, nursing = true, minutes = 25),
            feed(11 * h, oz("2"), FeedingSource.FORMULA, formula = oz("2"), formulaId = "lab-formula-b", formulaName = "Demo formula B", notes = "Demo note"),
            feed(27 * h, oz("2.5"), FeedingSource.BREAST_MILK, nursing = true, nursed = oz("1")),
            feed(31 * h, oz("3.5")),
        ).sortedByDescending { it.start }
        withdrawals = emptyList()
    }

    /** Restores the seeded records and clears drafts, timer and reminders. Layouts and style choices are kept. */
    fun resetRecords(now: Long = LabClock.now()) {
        counter = 0
        seed(now)
        pumpDraft = null; feedingDraft = null
        timer = LabTimer(); pumpReminderAt = null; feedingReminderAt = null
    }
}

/* ---------- Pump form draft ---------- */

class PumpDraft private constructor(val tracking: LabTracking, val editId: String?, val draftId: String, val timed: Boolean) {
    var unit by mutableStateOf("oz")
    var timing by mutableStateOf(QuickLogTiming(1, 2, 1))
    var duration by mutableStateOf("")
    var elapsedKnown by mutableStateOf(true)
    var mode by mutableStateOf("MANUAL")
    var power by mutableStateOf(PowerPumpStatus.NORMAL)
    var phases by mutableStateOf(emptyList<LabPhase>())
    var breastfed by mutableStateOf(BreastfeedingStatus.UNKNOWN)
    var pumpId by mutableStateOf<String?>(null)
    var noMilk by mutableStateOf(false)
    var split by mutableStateOf(false)
    var total by mutableStateOf("")
    var left by mutableStateOf("")
    var right by mutableStateOf("")
    var stash by mutableStateOf(false)
    var allocations by mutableStateOf(listOf(LabAllocation()))
    var reminder by mutableStateOf(false)
    var remindAt by mutableLongStateOf(0L)
    var customReminder by mutableStateOf(false)
    var notes by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var timingError by mutableStateOf<String?>(null)
    var saved = false
    private var initial = ""

    val existing get() = editId?.let { id -> tracking.sessions.firstOrNull { it.id == id } }
    val dirty get() = fingerprint() != initial
    val hasDetails get() = power == PowerPumpStatus.POWER && phases.isNotEmpty()

    fun fingerprint() = listOf(unit, timing.start, timing.end, duration, power, phases, breastfed, pumpId, noMilk, split,
        total, left, right, stash, allocations, reminder, remindAt, notes).joinToString("|")

    /** Output in canonical units, or null while the entered amount is incomplete. */
    fun output(): Long? = runCatching {
        when {
            noMilk -> 0L
            split -> Math.addExact(Volume.parse(left.ifBlank { "0" }, unit), Volume.parse(right.ifBlank { "0" }, unit))
            total.isBlank() -> null
            else -> Volume.parse(total, unit)
        }
    }.getOrNull()

    fun reference(s: Settings) = if (s.pumpReference == PumpReference.END) timing.end else timing.start

    fun editTime(field: TimeField, value: Long, s: Settings) {
        timingError = null
        runCatching { timing.edit(field, value) }.onSuccess {
            timing = it
            if (field != TimeField.DURATION) duration = durationMinutes(it.seconds)
            if (!customReminder) remindAt = nextReminder(reference(s), s.reminderMinutes)
        }.onFailure { timingError = it.message ?: "Invalid time" }
    }

    fun commitDuration(s: Settings): Boolean {
        val seconds = runCatching { durationSeconds(duration) }.getOrElse { timingError = it.message; return false }
        timingError = null
        if (seconds != timing.seconds) editTime(TimeField.DURATION, seconds, s)
        return timingError == null
    }

    fun toggleUnit() {
        val next = if (unit == "oz") "mL" else "oz"
        try {
            total = Volume.convertInput(total, unit, next); left = Volume.convertInput(left, unit, next)
            right = Volume.convertInput(right, unit, next)
            allocations = allocations.map { it.copy(amount = Volume.convertInput(it.amount, unit, next)) }
            unit = next; error = null
        } catch (_: Exception) { error = "Finish or clear incomplete quantities before switching units." }
    }

    fun applyPreset() { phases = LabPhase.preset() }

    /** Builds the record exactly as the real editor validates it; sets [error] and returns null when invalid. */
    internal fun build(s: Settings): Pair<Session, List<SessionPhase>>? {
        error = null
        if (!hasDetails && !commitDuration(s)) { error = timingError; return null }
        return runCatching {
            val amount = output() ?: throw IllegalArgumentException("Enter output or select No milk expressed")
            require(amount > 0 || noMilk) { "Enter output or select No milk expressed" }
            val records = if (hasDetails) phases.mapIndexed { i, p -> SessionPhase(p.id, draftId, i, p.kind, p.seconds()) } else emptyList()
            var start = timing.start; var end = timing.end; var seconds = timing.seconds; var known = elapsedKnown
            if (records.isNotEmpty()) {
                val totals = phaseTotals(records)
                seconds = totals.active
                end = Math.addExact(start, Math.multiplyExact(totals.elapsed, 1000)); known = true
            } else if (existing == null && power == PowerPumpStatus.POWER && !timed) known = false
            if (!known) end = Math.addExact(start, Math.multiplyExact(seconds, 1000))
            val session = Session(draftId, start, end, seconds, amount,
                if (split && !noMilk) Volume.parse(left.ifBlank { "0" }, unit) else null,
                if (split && !noMilk) Volume.parse(right.ifBlank { "0" }, unit) else null,
                notes, mode, breastfedBefore = breastfed, pumpProfileId = pumpId, powerStatus = power, elapsedKnown = known)
            validateSession(session)
            validateSessionPhases(session, records)
            session to records
        }.getOrElse { error = it.message ?: "Check the entries"; null }
    }

    /** New bag allocations (amount, location), or null when they exceed the output. */
    internal fun allocations(s: Settings, session: Session): List<Pair<Long, String>>? {
        if (!stash) return emptyList()
        val values = runCatching { allocations.map { Volume.parse(it.amount.ifBlank { "0" }, unit) to it.location } }
            .getOrElse { error = "Enter a valid bag quantity"; return null }
        val previously = tracking.bags.filter { it.sourceSession == session.id }.sumOf { it.volume }
        if (values.sumOf { it.first } + previously > session.volume) { error = "Bags cannot hold more than the measured output"; return null }
        return values.filter { it.first > 0 }
    }

    fun snapshot() { initial = fingerprint() }

    companion object {
        fun create(t: LabTracking, s: Settings, now: Long, existing: Session?, phases: List<SessionPhase>, timed: LabTimer?): PumpDraft {
            val d = PumpDraft(t, existing?.id, existing?.id ?: "lab-draft-${now}", timed != null || existing?.mode == "TIMER")
            d.unit = s.pumpingInputUnit
            if (existing != null) {
                d.timing = QuickLogTiming(existing.start, existing.end, existing.activeSeconds)
                d.duration = durationMinutes(existing.activeSeconds)
                d.elapsedKnown = existing.elapsedKnown; d.mode = existing.mode
                d.power = existing.powerStatus; d.phases = phases.map { LabPhase(it.id, it.kind, durationMinutes(it.seconds)) }
                d.breastfed = existing.breastfedBefore; d.pumpId = existing.pumpProfileId
                d.noMilk = existing.volume == 0L; d.split = existing.left != null
                d.total = if (existing.volume > 0) Volume.format(existing.volume, d.unit, 5) else ""
                d.left = existing.left?.let { Volume.format(it, d.unit, 5) } ?: ""
                d.right = existing.right?.let { Volume.format(it, d.unit, 5) } ?: ""
                d.notes = existing.notes
            } else if (timed != null) {
                val active = (timed.elapsed(now) / 1000).coerceAtLeast(1)
                d.timing = QuickLogTiming(timed.startedAt, maxOf(now, timed.startedAt + active * 1000), active)
                d.duration = durationMinutes(active); d.mode = "TIMER"
            } else {
                val seconds = 15 * 60L
                d.timing = QuickLogTiming(now - seconds * 1000, now, seconds); d.duration = durationMinutes(seconds)
            }
            d.remindAt = nextReminder(d.reference(s), s.reminderMinutes)
            d.snapshot()
            return d
        }
    }
}

data class LabAllocation(val amount: String = "", val location: String = "Fridge")

data class LabPhase(val id: String, val kind: PhaseKind, val minutes: String) {
    fun seconds(): Long = durationSeconds(minutes)
    companion object {
        fun preset() = listOf(PhaseKind.PUMP to "20", PhaseKind.REST to "10", PhaseKind.PUMP to "10", PhaseKind.REST to "10", PhaseKind.PUMP to "10")
            .mapIndexed { i, (k, m) -> LabPhase("lab-phase-${System.nanoTime()}-$i", k, m) }
    }
}

/* ---------- Feeding form draft ---------- */

class FeedingDraft private constructor(val tracking: LabTracking, val editId: String?, val draftId: String) {
    var unit by mutableStateOf("oz")
    var timing by mutableStateOf(FeedingTiming(1))
    var hasEnd by mutableStateOf(false)
    var duration by mutableStateOf("")
    var selection by mutableStateOf(FeedingSelection())
    var amounts by mutableStateOf(BottleAmounts())
    var nursed by mutableStateOf("")
    var formulaId by mutableStateOf<String?>(null)
    var recordedLabel by mutableStateOf("")
    var withdrawals by mutableStateOf(emptyList<Pair<String, String>>())
    var notes by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var saved = false
    private var initial = ""
    private var revision = 0L

    val existing get() = editId?.let { id -> tracking.feedings.firstOrNull { it.id == id } }
    val dirty get() = fingerprint() != initial
    val mixed get() = selection.source == FeedingSource.MIXED
    val involvesFormula get() = selection.formula

    fun fingerprint() = listOf(unit, timing.start, timing.end, hasEnd, duration, selection, amounts.total, amounts.milk,
        amounts.formula, nursed, formulaId, recordedLabel, withdrawals, notes).joinToString("|")

    fun choose(label: String) {
        selection = selection.toggle(label); error = null
        if (!selection.formula) formulaId = null
    }

    fun editAmount(field: BottleField, text: String) { amounts = amounts.edit(field, text, unit, mixed) }

    fun editTime(field: TimeField, value: Long) {
        error = null
        runCatching { timing.edit(field, value) }.onSuccess {
            timing = it; if (field != TimeField.DURATION) duration = it.seconds?.let(::durationMinutes) ?: ""
        }.onFailure { error = it.message }
    }

    fun toggleUnit() {
        val next = if (unit == "oz") "mL" else "oz"
        try {
            amounts = amounts.copy(total = Volume.convertInput(amounts.total, unit, next),
                milk = Volume.convertInput(amounts.milk, unit, next), formula = Volume.convertInput(amounts.formula, unit, next))
            nursed = Volume.convertInput(nursed, unit, next)
            withdrawals = withdrawals.map { (bag, amount) -> bag to Volume.convertInput(amount, unit, next) }
            unit = next; tracking.feedingInputUnit = next; error = null
        } catch (_: Exception) { error = "Finish or clear incomplete quantities before switching units." }
    }

    internal fun build(now: Long): Feeding? {
        error = null
        return runCatching {
            if (hasEnd && duration.isNotBlank()) {
                val seconds = durationSeconds(duration)
                if (seconds != timing.seconds) timing = timing.edit(TimeField.DURATION, seconds)
            }
            fun parse(text: String) = Volume.parse(text, unit)
            val sel = selection
            val bottle = !sel.unspecified && !sel.nursingOnly || sel.unspecified
            // As in the app: Breast milk-only and Formula-only feedings enter their total in that component's field.
            val totalText = when (sel.source) { FeedingSource.BREAST_MILK -> amounts.milk; FeedingSource.FORMULA -> amounts.formula; else -> amounts.total }
            val total = when {
                sel.nursingOnly -> 0L
                totalText.isBlank() -> throw IllegalArgumentException(if (sel.nursing) "Enter the bottle amount" else "Enter total consumed")
                else -> parse(totalText)
            }
            check(bottle || total == 0L)
            val source = sel.source
            val milk = when (source) { FeedingSource.MIXED -> parse(amounts.milk); FeedingSource.BREAST_MILK -> total; else -> null }
            val formula = when (source) { FeedingSource.MIXED -> parse(amounts.formula); FeedingSource.FORMULA -> total; else -> null }
            val profile = tracking.formulas.firstOrNull { it.id == formulaId }
            val f = Feeding(
                id = draftId, start = timing.start, end = if (hasEnd) timing.end else null, total = total, source = source,
                breastMilk = milk, formula = formula,
                formulaProfileId = if (sel.formula) profile?.id else null,
                formulaName = if (sel.formula) profile?.name ?: recordedLabel else "",
                notes = notes, created = existing?.created ?: now, updated = now, revision = revision + 1,
                breastfeeding = sel.nursing, breastfeedingVolume = if (sel.nursing && nursed.isNotBlank()) parse(nursed) else null,
            )
            validateFeeding(f)
            f
        }.getOrElse { error = it.message ?: "Check the entries"; null }
    }

    /** Bag withdrawals (bag id, canonical amount), or null when one exceeds what the bag holds. */
    internal fun withdrawalRequests(): List<Pair<String, Long>>? = runCatching {
        withdrawals.filter { it.second.isNotBlank() }.map { (bag, amount) ->
            val value = Volume.parse(amount, unit)
            val available = tracking.bags.first { it.id == bag }.remaining
            require(value in 1..available) { "A withdrawal cannot exceed what the bag holds" }
            bag to value
        }
    }.getOrElse { error = it.message; null }

    fun snapshot() { initial = fingerprint() }

    companion object {
        fun create(t: LabTracking, s: Settings, now: Long, existing: Feeding?): FeedingDraft {
            val d = FeedingDraft(t, existing?.id, existing?.id ?: "lab-feeding-draft-$now")
            d.unit = s.feedingInputUnit
            if (existing != null) {
                d.revision = existing.revision
                d.timing = FeedingTiming(existing.start, existing.end); d.hasEnd = existing.end != null
                d.duration = d.timing.seconds?.let(::durationMinutes) ?: ""
                d.selection = FeedingSelection(
                    milk = existing.source == FeedingSource.BREAST_MILK || existing.source == FeedingSource.MIXED,
                    nursing = existing.breastfeeding,
                    formula = existing.source == FeedingSource.FORMULA || existing.source == FeedingSource.MIXED)
                fun f(v: Long?) = v?.let { Volume.format(it, d.unit, 5) } ?: ""
                d.amounts = BottleAmounts(if (existing.breastfeeding && existing.source == FeedingSource.UNKNOWN && existing.total == 0L) "" else f(existing.total),
                    f(existing.breastMilk ?: existing.total.takeIf { existing.source == FeedingSource.BREAST_MILK }),
                    f(existing.formula ?: existing.total.takeIf { existing.source == FeedingSource.FORMULA }))
                d.nursed = f(existing.breastfeedingVolume)
                d.formulaId = existing.formulaProfileId; d.recordedLabel = if (existing.formulaProfileId == null) existing.formulaName else ""
                d.notes = existing.notes
            } else {
                d.timing = FeedingTiming(now - 15 * 60_000L, if (s.feedingRecordEnd) now else null)
                d.hasEnd = s.feedingRecordEnd
                d.duration = d.timing.seconds?.let(::durationMinutes) ?: ""
            }
            d.snapshot()
            return d
        }
    }
}

/** Shared demo "now" source: tests pin it; otherwise the wall clock. */
object LabClock { var fixed: Long? = null; fun now() = fixed ?: System.currentTimeMillis() }

internal fun pumpReferenceOrNull(s: Session, r: PumpReference) = pumpReferenceTime(s, r)
