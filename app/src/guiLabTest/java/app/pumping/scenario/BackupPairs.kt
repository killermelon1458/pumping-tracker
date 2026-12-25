package app.pumping.scenario

import app.pumping.PairedStores
import app.pumping.data.*
import app.pumping.sync.SharedJourney
import app.pumping.sync.saveSharedJourney
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

/**
 * Backups like those of two caregivers' own phones (docs/gui/OWNER_BACKUP_PAIRS.md). Every record is invented. Each phone is a
 * real store: records are logged with the ordinary repository calls, moved with export and import, and no review exists in any
 * file. The app gives every record its own random ID, so no ID is shared between the pairs.
 */
internal class BackupPairs(private val stores: PairedStores, private val anchor: LocalDate, private val zone: ZoneId) {
    /** Two phones that never shared anything, and what an old phone still had. */
    class Separate(val phoneA: String, val phoneB: String, val oldPhone: String)
    /** Two phones that started from one backup. */
    class Shared(val phoneA: String, val phoneB: String)

    private fun ml(v: Int) = v * 1000L
    private fun at(day: Int, hour: Int, minute: Int) = anchor.minusDays(day.toLong()).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
    private fun weekday(day: Int) = anchor.minusDays(day.toLong()).dayOfWeek !in listOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)

    private suspend fun Repository.pump(day: Int, h: Int, m: Int, volume: Int, minutes: Int = 20, pump: String? = null, notes: String = "", bag: Allocation? = null): Session {
        val start = at(day, h, m)
        val s = Session(start = start, end = start + minutes * 60_000L, activeSeconds = minutes * 60L, volume = ml(volume), notes = notes,
            created = start, updated = start, pumpProfileId = pump, powerStatus = PowerPumpStatus.NORMAL)
        saveSession(s, listOfNotNull(bag)); return s
    }
    private suspend fun Repository.feed(day: Int, h: Int, m: Int, amount: Int, formula: String? = null, from: String? = null, notes: String = ""): Feeding {
        val start = at(day, h, m)
        val f = Feeding(start = start, end = start + 15 * 60_000L, total = ml(amount), source = if (formula == null) FeedingSource.BREAST_MILK else FeedingSource.FORMULA,
            breastMilk = ml(amount).takeIf { formula == null }, formula = ml(amount).takeIf { formula != null }, formulaProfileId = formula, notes = notes, created = start, updated = start)
        saveFeeding(f, listOfNotNull(from?.let { FeedingWithdrawalRequest(bagId = it, amount = ml(amount)) })); return f
    }
    private suspend fun Repository.newestBag() = dao.allBags().maxBy { it.number }.id
    private suspend fun moved(text: String): Repository = stores.store().also { stores.backup(it).import(text, replace = true, replaceConfirmed = true) }
    private suspend fun Repository.export() = stores.backup(this).export()

    /** Five weeks. Phone A pumps and stores milk; phone B feeds, and pumps at work. */
    suspend fun separate(): Separate {
        val old = stores.store()
        old.saveSharedJourney(SharedJourney(name = "Demo baby", start = anchor.minusDays(60).toString(), end = anchor.plusDays(120).toString()))
        val home = PumpProfile(nickname = "Bedside pump", type = PumpType.STATIONARY, brand = "Example Pumps"); old.savePumpProfile(home)
        val hand = PumpProfile(nickname = "Hand pump", type = PumpType.MANUAL); old.savePumpProfile(hand)
        val tin = FormulaProfile(name = "Night formula", brand = "Example Nutrition"); old.saveFormula(tin)
        // Which phone a day of phone A's history is logged on: the old one until day 14, then the new one.
        suspend fun day(r: Repository, day: Int) {
            r.pump(day, 6, 30, 100 + day * 7 % 40, pump = home.id, bag = Allocation(ml(80), "Freezer", 180).takeIf { day % 8 == 0 })
            if (day % 3 == 0) r.pump(day, 18, 0, 70 + day * 5 % 30, 15, hand.id)
            r.pump(day, 22, 0, 90 + day * 11 % 40, pump = home.id)
            r.feed(day, 2, 0, 60 + day * 3 % 30, formula = tin.id.takeIf { day % 4 == 1 })
        }
        for (day in 34 downTo 14) day(old, day)
        val phoneA = moved(old.export())
        // The old phone stayed in use for one more night.
        old.pump(13, 4, 0, 65, 15, hand.id, "Logged on the old phone"); old.feed(13, 4, 30, 55, notes = "Logged on the old phone"); old.feed(13, 9, 0, 70, notes = "Logged on the old phone")
        for (day in 13 downTo 1) day(phoneA, day)
        // Later corrections on the new phone.
        phoneA.dao.allSessions().single { it.start == at(18, 6, 30) }.let { phoneA.saveSession(it.copy(volume = ml(125), notes = "Corrected the amount")) }
        phoneA.archivePumpProfile(hand.id, true)
        phoneA.deleteSession(phoneA.dao.allSessions().single { it.start == at(15, 22, 0) }.id)
        phoneA.deleteFeeding(phoneA.feeding.allFeedings().single { it.start == at(16, 2, 0) }.id)

        val phoneB = stores.store()
        val work = PumpProfile(nickname = "Work pump", type = PumpType.MOBILE_OR_WEARABLE, brand = "Example Pumps"); phoneB.savePumpProfile(work)
        val day = FormulaProfile(name = "Daytime formula", brand = "Other Example"); phoneB.saveFormula(day)
        for (d in 30 downTo 1) {
            if (weekday(d)) phoneB.pump(d, 12, 30, 80 + d * 9 % 40, 25, work.id, bag = Allocation(ml(70), "Fridge", 4).takeIf { d == 9 || d == 2 })
            phoneB.feed(d, 10, 0, 90 + d * 7 % 30, formula = day.id.takeIf { d % 2 == 0 })
            phoneB.feed(d, 15, 0, 80 + d * 11 % 40, notes = if (d == 5) "Fell asleep halfway" else "")
        }
        // One pump and one feed were logged on both phones, by two people.
        phoneA.pump(1, 19, 30, 110, notes = "Logged by A"); phoneB.pump(1, 19, 31, 112, notes = "Logged by B")
        phoneA.feed(1, 20, 0, 90, notes = "Logged by A"); phoneB.feed(1, 20, 1, 90, notes = "Logged by B")
        return Separate(phoneA.export(), phoneB.export(), old.export())
    }

    /** Three weeks on one phone, whose backup then started both phones; four days later they differ. */
    suspend fun shared(): Shared {
        val first = stores.store()
        val cart = PumpProfile(nickname = "Living room pump", type = PumpType.STATIONARY); first.savePumpProfile(cart)
        val wearable = PumpProfile(nickname = "Wearable", type = PumpType.MOBILE_OR_WEARABLE, brand = "Example Pumps"); first.savePumpProfile(wearable)
        val tin = FormulaProfile(name = "Travel formula", brand = "Example Nutrition"); first.saveFormula(tin)
        for (day in 25 downTo 5) {
            first.pump(day, 7, 0, 100 + day * 7 % 40, pump = cart.id, bag = Allocation(ml(60), "Freezer", 180).takeIf { day % 7 == 0 })
            first.pump(day, 21, 0, 90 + day * 5 % 40, pump = wearable.id)
            first.feed(day, 9, 0, 80 + day * 3 % 30, formula = tin.id.takeIf { day % 5 == 0 })
            first.feed(day, 17, 0, 85 + day * 11 % 30)
        }
        val start = first.export(); val a = moved(start); val b = moved(start)
        suspend fun Repository.pumpAt(day: Int, h: Int) = dao.allSessions().single { it.start == at(day, h, 0) }
        suspend fun Repository.feedAt(day: Int, h: Int) = feeding.allFeedings().single { it.start == at(day, h, 0) }
        // Both changed these two.
        a.saveSession(a.pumpAt(6, 7).copy(volume = ml(130))); b.saveSession(b.pumpAt(6, 7).copy(volume = ml(115)))
        a.saveFeeding(a.feedAt(6, 17).let { it.copy(total = ml(100), breastMilk = ml(100)) }); b.saveFeeding(b.feedAt(6, 17).let { it.copy(total = ml(70), breastMilk = ml(70)) })
        // Only one of them changed these.
        a.archivePumpProfile(wearable.id, true)
        b.deleteFeeding(b.feedAt(7, 9).id)
        // New since then: each phone its own, and one pump on both.
        for (day in 4 downTo 1) {
            a.pump(day, 7, 0, 105 + day, pump = cart.id); a.feed(day, 9, 0, 90 + day)
            b.pump(day, 13, 0, 95 + day, pump = cart.id); b.feed(day, 17, 0, 85 + day)
        }
        a.pump(1, 21, 0, 100, notes = "Logged by A"); b.pump(1, 21, 1, 101, notes = "Logged by B")
        return Shared(a.export(), b.export())
    }
}
