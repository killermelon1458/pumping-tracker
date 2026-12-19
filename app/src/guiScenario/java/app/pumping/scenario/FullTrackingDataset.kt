package app.pumping.scenario

import app.pumping.data.*
import app.pumping.sync.SharedJourney
import app.pumping.sync.saveSharedJourney
import java.time.LocalDate
import java.time.ZoneId

/**
 * Deterministic, versioned synthetic tracking history (docs/gui/SYNTHETIC_SCENARIOS.md §3). Every record is invented.
 *
 * Records are written only through the real repository APIs, so the same validation, links, stock ledger and
 * synchronization journal apply as for user entries. IDs chosen by the fixture are fixed (`fx1-…`). IDs the repository
 * creates itself (bags, stock movements) are random by design, and bag numbers follow creation order, so the
 * comparison projection in tests identifies bags by number.
 *
 * Day 0 is the anchor date (by default yesterday, so every record lies in the past); day n is n days earlier. History
 * covers [DAYS] days with dense, sparse and empty days. No two records are near-duplicates or overlap, so the baseline
 * raises no review on its own.
 */
internal object FullTrackingDataset {
    const val VERSION = 1
    const val DAYS = 42
    private const val P = "fx1-"
    private val EMPTY_DAYS = setOf(4, 7, 13, 27)
    private val DENSE_DAYS = setOf(0, 1, 2, 3, 5, 6, 8, 9)
    private val PUMP_TIMES = listOf(6 to 0, 9 to 30, 13 to 0, 16 to 30, 20 to 0, 23 to 0)
    private val FEED_TIMES = listOf(5 to 0, 8 to 0, 11 to 0, 14 to 0, 17 to 0, 20 to 0)

    data class Options(val anchor: LocalDate, val zone: ZoneId, val unit: String = "mL", val clock24: Boolean = true)

    /** What was written, for tests and the ready marker. Bag keys are fixture names (A–H, R1…), values are bag IDs. */
    data class Result(
        val sessions: List<String>,
        val feedings: List<String>,
        val bags: Map<String, String>,
        val deletedSession: String,
        val deletedFeeding: String,
        val totalPumped: Long,
    )

    fun ml(value: Int) = value * 1000L

    suspend fun generate(repo: Repository, settings: SettingsStore, o: Options): Result {
        fun at(day: Int, hour: Int, minute: Int) =
            o.anchor.minusDays(day.toLong()).atTime(hour, minute).atZone(o.zone).toInstant().toEpochMilli()

        // Device-local settings that shape how records look (never synchronized).
        listOf("pumpingInputUnit", "feedingInputUnit", "stashInputUnit", "displayUnit").forEach { settings.string(it, o.unit) }
        settings.bool("24h", o.clock24)
        settings.bool("deep", true)
        settings.int("fridge", 4)
        settings.int("freezer", 180)
        settings.int("deepDays", 365)
        settings.string("savings", "30")
        repo.saveSharedJourney(SharedJourney(name = "Demo baby", start = o.anchor.minusDays(DAYS + 14L).toString(),
            end = o.anchor.plusDays(120).toString()))

        // Equipment. The old pump and formula are archived after their records are written.
        val home = PumpProfile("${P}pump-home", PumpType.STATIONARY, "Home pump", brand = "Example Pumps", model = "Station 2")
        val wear = PumpProfile("${P}pump-wear", PumpType.MOBILE_OR_WEARABLE, "Wearable", brand = "Example Pumps", model = "Go")
        val hand = PumpProfile("${P}pump-hand", PumpType.MANUAL, "Hand pump")
        val rental = PumpProfile("${P}pump-rental", PumpType.OTHER, "Rental", customType = "Hospital-grade rental",
            notes = "Synthetic: returned after six weeks")
        val old = PumpProfile("${P}pump-old", PumpType.STATIONARY, "Old pump", brand = "Example Pumps", model = "Classic")
        listOf(home, wear, hand, rental, old).forEach { repo.savePumpProfile(it) }
        val formulaTime = at(DAYS, 8, 0)
        val formulaA = FormulaProfile("${P}formula-a", "Formula A", brand = "Example Nutrition", variant = "Sensitive",
            created = formulaTime, updated = formulaTime)
        val formulaB = FormulaProfile("${P}formula-b", "Formula B ready-to-feed", brand = "Example Nutrition",
            created = formulaTime, updated = formulaTime)
        val formulaOld = FormulaProfile("${P}formula-old", "Formula C", brand = "Other Example", notes = "Synthetic: no longer used",
            created = formulaTime, updated = formulaTime)
        listOf(formulaA, formulaB, formulaOld).forEach { repo.saveFormula(it) }

        // Pump sessions, oldest first.
        val sessions = mutableListOf<String>()
        var pumped = 0L
        val bags = linkedMapOf<String, String>()
        suspend fun latestBag(name: String) { bags[name] = repo.dao.allBags().maxBy { it.number }.id }
        for (day in DAYS - 1 downTo 0) {
            if (day in EMPTY_DAYS) continue
            // Dense days: five pumps (six on day 2, whose last one crosses midnight); sparse days: one or two.
            val slots = if (day in DENSE_DAYS) (0..4) + listOfNotNull(5.takeIf { day == 2 })
                else (0..5).filter { (it + day) % 3 == 0 }.take(1 + day % 3)
            for (slot in slots) {
                val id = "${P}s-d$day-$slot"
                val (hour, minute) = PUMP_TIMES[slot]
                var start = at(day, hour, minute)
                val minutes = 18 + (day * 7 + slot * 3) % 10
                var end = start + minutes * 60_000L
                var active = minutes * 60L
                var volume = ml(80 + (day * 37 + slot * 11) % 70)
                var left: Long? = null
                var right: Long? = null
                var notes = ""
                var mode = "MANUAL"
                var status = if (day >= 30) PowerPumpStatus.UNKNOWN else PowerPumpStatus.NORMAL
                var breastfed = BreastfeedingStatus.UNKNOWN
                var known = true
                var phases: List<SessionPhase>? = null
                val allocations = mutableListOf<Pair<String, Allocation>>()
                val pump = when {
                    day >= 20 && slot != 5 -> old.id
                    slot <= 1 -> home.id
                    slot == 2 -> wear.id
                    slot == 3 -> hand.id
                    slot == 4 -> rental.id
                    else -> null
                }
                when ("$day-$slot") {
                    "1-0" -> { left = ml(62); right = ml(55); volume = left + right; notes = "Synthetic: left and right recorded" }
                    "1-1" -> { volume = ml(150); allocations += "A" to Allocation(ml(60), "Fridge", 4, "Synthetic: for tomorrow")
                        allocations += "B" to Allocation(ml(80), "Freezer", 180) }
                    "1-2" -> { volume = 0; notes = "Synthetic: no output this time" }
                    "2-1" -> { known = false; active = (end - start) / 1000; notes = "Synthetic: nominal timing (imported style)" }
                    "2-5" -> { start = at(2, 23, 40); end = at(1, 0, 15); active = 35 * 60L; notes = "Synthetic: crosses midnight" }
                    "3-1" -> { mode = "TIMER"; active -= 120; notes = "Synthetic: timed, paused for two minutes" }
                    "3-3" -> { status = PowerPumpStatus.POWER; end = start + 3_600_000L; active = 2400
                        phases = app.pumping.domain.powerPreset(id).map { it.copy(id = "$id-ph${it.position}") }; notes = "Synthetic: power pump, standard routine" }
                    "5-4" -> { status = PowerPumpStatus.POWER; end = start + 1_800_000L; active = 1500
                        phases = listOf(PhaseKind.PUMP to 900L, PhaseKind.REST to 300L, PhaseKind.PUMP to 600L)
                            .mapIndexed { i, (k, s) -> SessionPhase("$id-ph$i", id, i, k, s) } }
                    "6-2" -> { status = PowerPumpStatus.POWER; notes = "Synthetic: power pump, summary only" }
                    "5-1" -> breastfed = BreastfeedingStatus.YES
                    "6-0" -> breastfed = BreastfeedingStatus.NO
                    "8-3" -> { volume = ml(110); allocations += "D" to Allocation(ml(90), "Deep Freezer", 365) }
                    "9-4" -> { volume = ml(130); allocations += "E" to Allocation(ml(100), "Freezer", 180) }
                    "12-0" -> { volume = ml(95); allocations += "G" to Allocation(ml(70), "Fridge", 4, "Synthetic: forgotten in the fridge") }
                }
                if (day in listOf(16, 22, 29, 35) && slot == slots.min()) {
                    volume = maxOf(volume, ml(100)); allocations += "R$day" to Allocation(ml(60 + day), "Freezer", 180)
                }
                val session = Session(id, start, end, active, volume, left, right, notes, mode, start, start, breastfed,
                    pump, status, known)
                // Each allocation is a separate save so every new bag can be named in creation order.
                repo.saveSession(session, emptyList(), phases)
                for ((name, allocation) in allocations) {
                    repo.saveSession(session, listOf(allocation))
                    latestBag(name)
                }
                sessions += id
                pumped += volume
            }
        }

        // Standalone bags.
        repo.addBag(Allocation(ml(120), "Freezer", 180, "Synthetic: standalone"), at(15, 21, 0)); latestBag("F")
        repo.addBag(Allocation(ml(50), "Fridge", 4, "Synthetic: use soon"), at(3, 21, 15)); latestBag("H")

        // Stash operations (after storage, before the feeds that depend on them).
        repo.useBag(bags.getValue("G"), ml(70), "Discard", at(6, 9, 0), "Synthetic: past its estimate")
        repo.useBag(bags.getValue("D"), ml(40), "Donation", at(2, 15, 0), "Synthetic: donated")
        repo.transfer(bags.getValue("B"), "Fridge", 4, at(0, 7, 0))

        // Feeds.
        val feedings = mutableListOf<String>()
        fun feed(id: String, start: Long, minutes: Int?, total: Long, source: FeedingSource, breastMilk: Long? = null,
                 formula: Long? = null, formulaId: String? = null, formulaName: String = "", notes: String = "",
                 breastfeeding: Boolean = false, measured: Long? = null) =
            Feeding(id, start, minutes?.let { start + it * 60_000L }, total, source, breastMilk, formula, formulaId, formulaName,
                notes, start, start, 1, breastfeeding, measured)
        for (day in DAYS - 1 downTo 0) {
            if (day in EMPTY_DAYS) continue
            val slots = if (day in DENSE_DAYS) (0..5).toList() else (0..5).filter { (it + day) % 2 == 1 }.take(2 + day % 3)
            for (slot in slots) {
                val id = "${P}f-d$day-$slot"
                val (hour, minute) = FEED_TIMES[slot]
                val start = at(day, hour, minute)
                val amount = ml(60 + (day * 13 + slot * 17) % 70)
                var requests = emptyList<FeedingWithdrawalRequest>()
                val record = when ("$day-$slot") {
                    "0-1" -> feed(id, start, 20, ml(40), FeedingSource.BREAST_MILK, ml(40), notes = "Synthetic: from bag A")
                        .also { requests = listOf(FeedingWithdrawalRequest("$id-w0", bags.getValue("A"), ml(40))) }
                    "0-2" -> feed(id, start, 25, ml(50), FeedingSource.BREAST_MILK, ml(50))
                        .also { requests = listOf(FeedingWithdrawalRequest("$id-w0", bags.getValue("B"), ml(50))) }
                    "1-4" -> feed(id, start, 30, ml(150), FeedingSource.BREAST_MILK, ml(150), notes = "Synthetic: from two bags")
                        .also { requests = listOf(FeedingWithdrawalRequest("$id-w0", bags.getValue("E"), ml(80)),
                            FeedingWithdrawalRequest("$id-w1", bags.getValue("F"), ml(70))) }
                    "2-0" -> feed(id, start, 25, 0, FeedingSource.UNKNOWN, breastfeeding = true, notes = "Synthetic: breastfeeding only")
                    "2-2" -> feed(id, start, 20, 0, FeedingSource.UNKNOWN, breastfeeding = true, measured = ml(45))
                    "2-3" -> feed(id, start, 30, ml(40), FeedingSource.BREAST_MILK, ml(40), breastfeeding = true,
                        notes = "Synthetic: breastfeeding, then a bottle")
                    "3-1" -> feed(id, start, 15, ml(90), FeedingSource.FORMULA, formula = ml(90), formulaName = "Sample tin")
                    "3-4" -> feed(id, start, null, ml(70), FeedingSource.BREAST_MILK, ml(70), notes = "Synthetic: no end time")
                    else -> when ((day + slot) % 6) {
                        0 -> feed(id, start, 20, amount, FeedingSource.BREAST_MILK, amount)
                        1 -> feed(id, start, 15, amount, FeedingSource.FORMULA, formula = amount,
                            formulaId = if (day >= 25) formulaOld.id else formulaA.id)
                        2 -> feed(id, start, 25, amount + ml(30), FeedingSource.MIXED, amount, ml(30))
                        3 -> feed(id, start, null, amount, FeedingSource.UNKNOWN)
                        4 -> feed(id, start, 25, 0, FeedingSource.UNKNOWN, breastfeeding = true)
                        else -> feed(id, start, 15, amount, FeedingSource.FORMULA, formula = amount, formulaId = formulaB.id)
                    }
                }
                repo.saveFeeding(record, requests)
                feedings += id
            }
        }
        repo.useBag(bags.getValue("E"), ml(10), "Other", at(0, 16, 0), "Synthetic: spilled")

        // Tombstones: a deleted pump and a deleted feed (nothing visible remains).
        val deletedSession = "${P}s-deleted"
        repo.saveSession(Session(deletedSession, at(10, 3, 0), at(10, 3, 20), 1200, ml(40), notes = "Synthetic: deleted",
            created = at(10, 3, 0), updated = at(10, 3, 0)))
        repo.deleteSession(deletedSession)
        val deletedFeeding = "${P}f-deleted"
        repo.saveFeeding(feed(deletedFeeding, at(5, 2, 0), 10, ml(30), FeedingSource.UNKNOWN, notes = "Synthetic: deleted"))
        repo.deleteFeeding(deletedFeeding)

        repo.archivePumpProfile(old.id, true)
        repo.archiveFormula(formulaOld.id, true)
        return Result(sessions, feedings, bags, deletedSession, deletedFeeding, pumped)
    }
}
