package app.pumping.scenario

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.data.*
import app.pumping.sync.SharedJourney
import app.pumping.sync.installSyncTriggers
import app.pumping.sync.saveSharedJourney
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Real conflicts for review (docs/gui/SYNTHETIC_SCENARIOS.md §4). Each set pairs the hosted scenario database
 * (replica A) with a second synthetic replica (B, `peer.db` in the scenario folder) through the real engine, exchanges
 * a baseline, makes offline edits on both, and exchanges again. Every review shown is the engine's own output; nothing
 * here writes a conflict row. Neither replica has a network identity, and nothing leaves the process.
 */
internal object ConflictScenarios {
    const val VERSION = 1
    private const val P = "fx2-"

    enum class Set(val id: String, val title: String, val summary: String) {
        RECORDS("conflicts-records", "Conflicts · records and equipment",
            "Competing edits to a pump record, a feed, pump times, a saved pump, a formula and the journey goal; an edit against a deletion. " +
                "Controls: an identical edit and two independent records, which raise nothing."),
        ROUTINE("conflicts-routine", "Conflicts · power-pump routine",
            "The same power-pump routine changed differently on two devices."),
        STASH("conflicts-stash", "Conflicts · Stash",
            "A bag overdrawn by two offline feeds, pump output allocated twice, two bags with one label and a repeated withdrawal."),
        DUPLICATES("conflicts-duplicates", "Possible duplicates · pumps and feeds",
            "The same pump and the same feed logged on both devices as separate records."),
        RESOLUTION("conflicts-resolution", "Conflicts · competing resolutions",
            "Both devices resolved the same conflict differently."),
        PT0032("control-pt0032", "Known defect PT-0032 (false conflict)",
            "Not a real conflict: identical power-pump routines reported as competing after Separate and Merge. " +
                "Shown so the defect can be recognised; it is not fixed here."),
    }

    /** What a set must produce: [marker] identifies the review by a record ID it contains. */
    data class Expected(val code: String, val kind: String, val summary: String, val marker: String)

    /** Opens a second replica database the same way the application opens its own (triggers on creation). */
    fun peer(context: Context, file: File): PumpDatabase =
        Room.databaseBuilder(context, PumpDatabase::class.java, file.absolutePath)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) = installSyncTriggers(db)
            }).build()

    internal suspend fun pair(a: Repository, b: Repository) {
        val dataset = a.sync.localState().dataset
        a.sync.adoptDataset(dataset)
        b.sync.adoptDataset(dataset)
    }

    /** Delivers every group both ways, twice (the order the real transport may use is irrelevant to the result). */
    suspend fun exchange(a: Repository, b: Repository) = repeat(2) {
        a.sync.groups().reversed().forEach { b.sync.receive(it) }
        b.sync.groups().reversed().forEach { a.sync.receive(it) }
    }

    suspend fun prepare(set: Set, a: Repository, b: Repository, settings: SettingsStore, anchor: LocalDate, zone: ZoneId): List<Expected> {
        fun at(day: Int, hour: Int, minute: Int) =
            anchor.minusDays(day.toLong()).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        fun ml(v: Int) = v * 1000L
        fun session(id: String, start: Long, minutes: Int, volume: Long, pump: String? = null, notes: String = "") =
            Session("$P$id", start, start + minutes * 60_000L, minutes * 60L, volume, notes = notes, created = start, updated = start,
                pumpProfileId = pump, powerStatus = PowerPumpStatus.NORMAL)
        fun feed(id: String, start: Long, total: Long, source: FeedingSource = FeedingSource.BREAST_MILK, minutes: Int = 20,
                 breastMilk: Long? = if (source == FeedingSource.BREAST_MILK) total else null, formula: Long? = null,
                 formulaId: String? = null) =
            Feeding("$P$id", start, start + minutes * 60_000L, total, source, breastMilk, formula, formulaId, created = start, updated = start)
        suspend fun bag(repo: Repository, volume: Long, location: String, time: Long): String {
            repo.addBag(Allocation(volume, location, if (location == "Fridge") 4 else 180), time)
            return repo.dao.allBags().maxBy { it.number }.id
        }

        listOf("pumpingInputUnit", "feedingInputUnit", "stashInputUnit", "displayUnit").forEach { settings.string(it, "mL") }
        settings.bool("24h", true)
        pair(a, b)
        val home = PumpProfile("${P}pump-home", PumpType.STATIONARY, "Home pump")
        val wear = PumpProfile("${P}pump-wear", PumpType.MOBILE_OR_WEARABLE, "Wearable")
        a.savePumpProfile(home); a.savePumpProfile(wear)
        return when (set) {
            Set.RECORDS -> {
                val formula = FormulaProfile("${P}formula-a", "Formula A", brand = "Example Nutrition", created = at(9, 8, 0), updated = at(9, 8, 0))
                a.saveFormula(formula)
                val c1 = session("c1-pump", at(2, 7, 0), 20, ml(120), home.id)
                val c2 = session("c2-pump", at(2, 11, 0), 25, ml(100), home.id)
                val c6 = session("c6-pump", at(1, 9, 0), 20, ml(110), wear.id)
                val r1 = session("r1-pump", at(1, 14, 0), 20, ml(95), home.id)
                val c3 = feed("c3-feed", at(1, 10, 0), ml(90))
                listOf(c1, c2, c6, r1).forEach { a.saveSession(it) }
                a.saveFeeding(c3)
                a.saveSharedJourney(SharedJourney(name = "Demo baby", start = anchor.minusDays(60).toString(), end = anchor.plusDays(90).toString()))
                exchange(a, b)
                // Offline on both devices.
                a.saveSession(c1.copy(volume = ml(130), notes = "Synthetic: corrected on device A"))
                b.saveSession(c1.copy(volume = ml(125), pumpProfileId = wear.id, notes = "Synthetic: corrected on device B"))
                a.saveSession(c2.copy(notes = "Synthetic: edited on device A"))
                b.deleteSession(c2.id)
                a.saveFeeding(c3.copy(source = FeedingSource.FORMULA, breastMilk = null, formula = ml(90), formulaProfileId = formula.id))
                b.saveFeeding(c3.copy(source = FeedingSource.MIXED, breastMilk = ml(60), formula = ml(30)))
                a.savePumpProfile(wear.copy(nickname = "Wearable left"))
                b.archivePumpProfile(wear.id, true)
                a.saveFormula(formula.copy(brand = "Example Nutrition Plus"))
                b.saveFormula(formula.copy(variant = "Gentle"))
                a.saveSession(c6.copy(start = c6.start + 600_000, end = c6.end + 600_000))
                b.saveSession(c6.copy(end = c6.end + 300_000, activeSeconds = c6.activeSeconds + 300))
                a.saveSharedJourney(SharedJourney(name = "Demo baby", start = anchor.minusDays(60).toString(), end = anchor.plusDays(120).toString()))
                b.saveSharedJourney(SharedJourney(name = "Demo baby", start = anchor.minusDays(60).toString(), end = anchor.plusDays(75).toString()))
                // Controls: the same edit on both, and two independent new records.
                listOf(a, b).forEach { it.saveSession(r1.copy(notes = "Synthetic: the same edit on both devices")) }
                a.saveSession(session("r2-pump-a", at(0, 6, 0), 20, ml(105), home.id))
                b.saveSession(session("r2-pump-b", at(0, 12, 0), 20, ml(98)))
                exchange(a, b)
                listOf(
                    Expected("C1", "STRUCTURAL", "Competing changes need review", c1.id),
                    Expected("C2", "DELETE_EDIT", "Competing changes need review", c2.id),
                    Expected("C3", "STRUCTURAL", "Competing changes need review", c3.id),
                    Expected("C4", "STRUCTURAL", "Competing changes need review", wear.id),
                    Expected("C5", "STRUCTURAL", "Competing changes need review", formula.id),
                    Expected("C6", "STRUCTURAL", "Competing changes need review", c6.id),
                    Expected("C13", "STRUCTURAL", "Competing changes need review", "journey"),
                )
            }
            Set.ROUTINE -> {
                val start = at(1, 15, 0)
                val power = Session("${P}c7-power", start, start + 1_800_000, 1500, ml(140), created = start, updated = start,
                    pumpProfileId = home.id, powerStatus = PowerPumpStatus.POWER)
                fun phases(vararg spec: Pair<PhaseKind, Long>) = spec.mapIndexed { i, (k, s) -> SessionPhase("${power.id}-ph$i", power.id, i, k, s) }
                a.saveSession(power, phases = phases(PhaseKind.PUMP to 900L, PhaseKind.REST to 300L, PhaseKind.PUMP to 600L))
                exchange(a, b)
                a.saveSession(power, phases = phases(PhaseKind.PUMP to 600L, PhaseKind.REST to 300L, PhaseKind.PUMP to 900L))
                b.saveSession(power.copy(activeSeconds = 1200), phases = phases(PhaseKind.PUMP to 600L, PhaseKind.REST to 600L, PhaseKind.PUMP to 600L))
                exchange(a, b)
                listOf(Expected("C7", "STRUCTURAL", "Competing power-pump routines", power.id))
            }
            Set.STASH -> {
                val c8 = bag(a, ml(120), "Fridge", at(2, 8, 0))
                val c9 = session("c9-pump", at(1, 7, 0), 25, ml(150), home.id)
                a.saveSession(c9)
                val c15 = bag(a, ml(200), "Freezer", at(3, 9, 0))
                exchange(a, b)
                a.saveFeeding(feed("c8-feed-a", at(1, 9, 0), ml(80)), listOf(FeedingWithdrawalRequest("${P}c8-w-a", c8, ml(80))))
                b.saveFeeding(feed("c8-feed-b", at(1, 13, 0), ml(70)), listOf(FeedingWithdrawalRequest("${P}c8-w-b", c8, ml(70))))
                a.saveSession(c9, listOf(Allocation(ml(100), "Fridge", 4)))
                b.saveSession(c9, listOf(Allocation(ml(90), "Freezer", 180)))
                val labelA = bag(a, ml(60), "Freezer", at(0, 10, 0))
                val labelB = bag(b, ml(75), "Fridge", at(0, 15, 0))
                a.useBag(c15, ml(30), "Donation", at(0, 11, 0), "Synthetic: donated")
                b.useBag(c15, ml(30), "Donation", at(0, 11, 0) + 20_000, "Synthetic: donated")
                exchange(a, b)
                listOf(
                    Expected("C8", "INVENTORY", "inventory needs reconciliation", c8),
                    Expected("C9", "ALLOCATION", "Linked bags exceed measured pump output", c9.id),
                    Expected("C12", "SEMANTIC", "Bags share a numerical label", labelA),
                    Expected("C12", "SEMANTIC", "Bags share a numerical label", labelB),
                    Expected("C15", "SEMANTIC", "Possible duplicate Stash withdrawals", c15),
                )
            }
            Set.DUPLICATES -> {
                exchange(a, b)
                val start = at(1, 8, 0)
                a.saveSession(session("c10-pump-a", start, 22, ml(110), home.id), listOf(Allocation(ml(50), "Freezer", 180)))
                b.saveSession(session("c10-pump-b", start + 60_000, 22, ml(112), wear.id))
                a.saveFeeding(feed("c11-feed-a", at(1, 12, 0), ml(90)))
                b.saveFeeding(feed("c11-feed-b", at(1, 12, 0) + 30_000, ml(90)))
                exchange(a, b)
                listOf(
                    Expected("C10", "SEMANTIC", "Possible duplicate pumps", "${P}c10-pump-a"),
                    Expected("C11", "SEMANTIC", "Possible duplicate feeds", "${P}c11-feed-a"),
                )
            }
            Set.RESOLUTION -> {
                val c14 = session("c14-pump", at(1, 10, 0), 20, ml(120), home.id)
                a.saveSession(c14)
                exchange(a, b)
                a.saveSession(c14.copy(notes = "Synthetic: device A's version"))
                b.saveSession(c14.copy(notes = "Synthetic: device B's version"))
                exchange(a, b)
                val conflict = a.db.syncDao().allConflicts().single()
                val versionA = a.sync.groups().single { it.payload.contains("device A's version") }
                val versionB = b.sync.groups().single { it.payload.contains("device B's version") }
                a.sync.selectVersion(conflict.id, versionA.id)
                b.sync.selectVersion(conflict.id, versionB.id)
                exchange(a, b)
                listOf(Expected("C14", "RESOLUTION", "Competing changes need review", conflict.id))
            }
            Set.PT0032 -> {
                val start = at(1, 16, 0)
                val power = Session("${P}r3-power", start, start + 1_800_000, 1500, ml(130), created = start, updated = start,
                    pumpProfileId = home.id, powerStatus = PowerPumpStatus.POWER)
                a.saveSession(power, phases = listOf(PhaseKind.PUMP to 900L, PhaseKind.REST to 300L, PhaseKind.PUMP to 600L)
                    .mapIndexed { i, (k, s) -> SessionPhase("${power.id}-ph$i", power.id, i, k, s) })
                exchange(a, b)
                // Separate, then Merge, on both devices: the identical routine comes back as competing (PT-0032).
                for (replica in listOf(a, b)) replica.sync.separateDataset(preserveReviews = true)
                val dataset = "${P}merged-dataset"
                for (replica in listOf(a, b)) replica.sync.adoptReviewedMerge(dataset, replica.sync.joinManifest().stamp)
                exchange(a, b)
                listOf(Expected("R3", "STRUCTURAL", "Competing power-pump routines", power.id))
            }
        }
    }
}
