package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import app.pumping.data.FeedingSource
import app.pumping.data.PowerPumpStatus
import app.pumping.domain.BottleField
import app.pumping.domain.EditorKind
import app.pumping.domain.TimeField
import app.pumping.domain.Volume
import app.pumping.domain.dayOf
import app.pumping.domain.feedingDailyHistory
import app.pumping.domain.latestFeeding
import app.pumping.domain.latestPump
import app.pumping.domain.pumpDailyHistory
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lab's in-memory tracking model: real record classes and validators, no persistence. */
class LabTrackingTest {
    private val now = 1_765_000_000_000L // fixed synthetic instant
    private val zone = ZoneId.of("UTC")
    private val t = LabTracking(now, zone)
    private val demo = LabDemo()
    private val s get() = t.settings(demo)
    private fun oz(v: String) = Volume.parse(v, "oz")

    @Test fun seedSpansSeveralDaysWithEveryRowVariant() {
        assertTrue(t.sessions.map { dayOf(it.start, zone) }.distinct().size >= 3)
        assertTrue(t.feedings.map { dayOf(it.start, zone) }.distinct().size >= 2)
        assertTrue(t.sessions.any { it.powerStatus == PowerPumpStatus.POWER && it.id in t.detailedSessionIds() })
        assertTrue(t.sessions.any { !it.elapsedKnown })
        assertTrue(t.sessions.any { it.volume == 0L })
        assertTrue(t.sessions.any { it.left != null })
        assertTrue(t.sessions.any { it.id in t.stashedSessionIds() })
        assertTrue(t.feedings.any { it.source == FeedingSource.MIXED } && t.feedings.any { it.breastfeeding && it.total == 0L })
        t.sessions.forEach { app.pumping.domain.validateSession(it) }
        t.feedings.forEach { app.pumping.data.validateFeeding(it) }
    }

    @Test fun savingAPumpUpdatesHistoryAggregatesAndLastEventOnce() {
        val before = t.sessions.size
        val d = t.beginPump(s, now)
        d.total = "5.5"
        val id = t.savePump(d, s, now)
        assertNotNull(id)
        assertEquals(before + 1, t.sessions.size)
        assertEquals(id, latestPump(t.sessions)!!.id)
        val today = t.sessions.filter { dayOf(it.start, zone) == dayOf(now, zone) }
        assertTrue(pumpDailyHistory(today).volume.value!! >= oz("5.5"))
        assertNull(t.savePump(d, s, now)) // a second Save of the same form adds nothing
        assertEquals(before + 1, t.sessions.size)
        assertNull(t.pumpDraft)
    }

    @Test fun pumpValidationBlocksSaveAndKeepsRecords() {
        val before = t.sessions
        val d = t.beginPump(s, now)
        assertNull(t.savePump(d, s, now))
        assertEquals("Enter output or select No milk expressed", d.error)
        d.duration = "abc"; d.total = "3"
        assertNull(t.savePump(d, s, now))
        assertNotNull(d.error)
        assertEquals(before, t.sessions)
        d.duration = "15"; d.split = true; d.left = "1"; d.right = "2"
        assertNotNull(t.savePump(d, s, now))
        val saved = t.sessions.first { it.left != null && it.start > now - 3_600_000 }
        assertEquals(oz("3"), saved.volume)
    }

    @Test fun editingReordersAndUpdatesAggregates() {
        val target = t.sessions.first()
        val d = t.beginPump(s, now, target)
        d.editTime(TimeField.START, target.start - 72 * 3_600_000L, s)
        d.split = false; d.total = "9"
        assertNotNull(t.savePump(d, s, now))
        val edited = t.sessions.first { it.id == target.id }
        assertEquals(oz("9"), edited.volume)
        assertTrue(t.sessions.indexOf(edited) > 0)
        assertEquals(t.sessions.sortedByDescending { it.start }, t.sessions)
        assertEquals(target.created, edited.created)
    }

    @Test fun cancellingLeavesRecordsAndDeletingKeepsBags() {
        val before = t.sessions
        val d = t.beginPump(s, now, before.first())
        d.total = "1"
        assertTrue(d.dirty)
        t.pumpDraft = null // Cancel → Discard
        assertEquals(before, t.sessions)
        val stashed = t.sessions.first { it.id in t.stashedSessionIds() }
        t.deletePump(stashed.id)
        assertFalse(t.sessions.any { it.id == stashed.id })
        assertEquals(2, t.bags.size)
        assertTrue(t.bags.none { it.sourceSession == stashed.id })
    }

    @Test fun stashAllocationsCreateBagsWithinOutput() {
        val d = t.beginPump(s, now)
        d.total = "4"; d.stash = true; d.allocations = listOf(LabAllocation("5", "Fridge"))
        assertNull(t.savePump(d, s, now))
        assertEquals("Bags cannot hold more than the measured output", d.error)
        d.allocations = listOf(LabAllocation("2", "Fridge"), LabAllocation("2", "Freezer"))
        val id = t.savePump(d, s, now)
        assertEquals(2, t.bags.count { it.sourceSession == id })
        assertTrue(t.bags.filter { it.sourceSession == id }.all { it.expires > now })
    }

    @Test fun powerPumpIntervalsSetActiveAndElapsedTimes() {
        val d = t.beginPump(s, now)
        d.total = "4"; d.power = PowerPumpStatus.POWER; d.applyPreset()
        val id = t.savePump(d, s, now)!!
        val saved = t.sessions.first { it.id == id }
        assertEquals(40 * 60L, saved.activeSeconds)
        assertEquals(60 * 60_000L, saved.end - saved.start)
        assertEquals(5, t.phases[id]!!.size)
    }

    @Test fun unitSwitchConvertsDraftsWithoutChangingQuantities() {
        val d = t.beginPump(s, now)
        d.total = "4"
        val before = d.output()
        d.toggleUnit(); d.toggleUnit()
        assertEquals(before, d.output())
    }

    @Test fun feedingCreateEditValidateAndDelete() {
        val before = t.feedings.size
        val d = t.beginFeeding(s, now)
        assertNull(t.saveFeeding(d, now))
        assertEquals("Enter total consumed", d.error)
        d.choose("Breast milk"); d.choose("Formula")
        d.editAmount(BottleField.TOTAL, "4"); d.editAmount(BottleField.MILK, "2.5")
        assertEquals("1.5", Volume.editorDisplay(d.amounts.formula))
        d.formulaId = "lab-formula-a"
        val id = t.saveFeeding(d, now)!!
        assertEquals(before + 1, t.feedings.size)
        assertEquals(id, latestFeeding(t.feedings, now)!!.id)
        val saved = t.feedings.first { it.id == id }
        assertEquals(FeedingSource.MIXED, saved.source); assertEquals("Demo formula A", saved.formulaName)
        val todays = t.feedings.filter { dayOf(it.start, zone) == dayOf(now, zone) }
        assertTrue(feedingDailyHistory(todays).volume.value!! >= oz("4"))

        val e = t.beginFeeding(s, now, saved)
        e.choose("Formula") // removes formula: now breast milk only, entered in the breast-milk field (as in the app)
        e.editAmount(BottleField.MILK, "")
        assertNull(t.saveFeeding(e, now))
        assertEquals("Enter total consumed", e.error)
        e.editAmount(BottleField.MILK, "3")
        assertNotNull(t.saveFeeding(e, now))
        assertEquals(oz("3"), t.feedings.first { it.id == id }.total)
        val edited = t.feedings.first { it.id == id }
        assertEquals(FeedingSource.BREAST_MILK, edited.source); assertEquals("", edited.formulaName); assertEquals(2, edited.revision)

        t.deleteFeeding(id)
        assertEquals(before, t.feedings.size)
    }

    @Test fun breastfeedingOnlyNeedsNoBottleAmount() {
        val d = t.beginFeeding(s, now)
        d.choose("Breastfeeding")
        val id = t.saveFeeding(d, now)!!
        val f = t.feedings.first { it.id == id }
        assertTrue(f.breastfeeding); assertEquals(0L, f.total); assertNull(f.breastfeedingVolume)
    }

    @Test fun withdrawalsReduceBagsAndSurviveFeedingDeletion() {
        val bag = t.bags.first()
        val d = t.beginFeeding(s, now)
        d.choose("Breast milk"); d.editAmount(BottleField.MILK, "2")
        d.withdrawals = listOf(bag.id to "9")
        assertNull(t.saveFeeding(d, now))
        d.withdrawals = listOf(bag.id to "1")
        val id = t.saveFeeding(d, now)!!
        assertEquals(bag.remaining - oz("1"), t.bags.first { it.id == bag.id }.remaining)
        t.deleteFeeding(id)
        assertEquals(bag.remaining - oz("1"), t.bags.first { it.id == bag.id }.remaining)
        assertEquals(1, t.withdrawals.size)
    }

    @Test fun eachFormKeepsItsOwnLayoutAndResetKeepsLayouts() {
        t.layouts.saved.getValue(EditorKind.PUMP).value =
            t.layouts.arrangement(EditorKind.PUMP).visible(EditorKind.PUMP, "notes", false).encode()
        assertTrue("notes" in t.layouts.arrangement(EditorKind.PUMP).hidden)
        assertFalse("notes" in t.layouts.arrangement(EditorKind.FEEDING).hidden)
        t.beginPump(s, now).total = "3"
        t.resetRecords(now)
        assertNull(t.pumpDraft)
        assertTrue("notes" in t.layouts.arrangement(EditorKind.PUMP).hidden)
        assertEquals(8, t.sessions.size)
    }
}
