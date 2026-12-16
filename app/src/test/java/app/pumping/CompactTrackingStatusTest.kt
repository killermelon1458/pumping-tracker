package app.pumping

import app.pumping.data.Settings
import app.pumping.domain.Volume
import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatus
import app.pumping.ui.compactSyncLabel
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactTrackingStatusTest {
    @Test fun labelsUseCalendarBoundariesAndKeepTheVerifiedPointWhenPending() {
        val saved = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            fun date(year: Int, month: Int, day: Int, hour: Int) =
                LocalDate.of(year, month, day).atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val now = date(2026, 12, 7, 9)
            val status = TrackingSyncStatus(enabled = true, pairing = SyncPairing.PAIRED)
            val settings = Settings(clock24 = true)
            fun label(at: Long) = compactSyncLabel(status.copy(mutualAt = at), now, settings)
            assertEquals("Last synced 08:59", label(now - 1_000))
            assertEquals("Last synced 09:00", label(now + 700))
            assertEquals("Last synced 08:00", label(date(2026, 12, 7, 8)))
            assertEquals("Last synced yesterday", label(date(2026, 12, 6, 8)))
            assertEquals("Last synced Dec 3", label(date(2026, 12, 3, 8)))
            assertEquals("Last synced Dec 3, 2025", label(date(2025, 12, 3, 8)))
            assertEquals("Last synced 08:59", compactSyncLabel(status.copy(mutualAt = now - 1_000, pending = 2), now, settings))
            assertEquals("Syncing", compactSyncLabel(status.copy(transferring = true), now, settings))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test fun onlyAnEstablishedAbsencePromptsPairingAndUnknownWithholdsThePill() {
        val now = 1_800_000_000_000L
        val settings = Settings()
        fun label(pairing: SyncPairing, change: (TrackingSyncStatus) -> TrackingSyncStatus = { it }) =
            compactSyncLabel(change(TrackingSyncStatus(enabled = true, pairing = pairing)), now, settings)
        assertNull(label(SyncPairing.UNKNOWN))
        assertNull(label(SyncPairing.UNKNOWN) { it.copy(actionable = "Synchronization could not start.") })
        assertNull(label(SyncPairing.UNKNOWN) { it.copy(transferring = true) })
        assertEquals("Pair device", label(SyncPairing.ABSENT))
        assertEquals("Sync unavailable", label(SyncPairing.UNAVAILABLE) { it.copy(actionable = "Could not start") })
        assertEquals("Sync needs reset", label(SyncPairing.RESET_REQUIRED))
        assertEquals("Review history", label(SyncPairing.LINKING))
        assertEquals("Syncing", label(SyncPairing.LINKING) { it.copy(transferring = true) })
        assertEquals("Not yet synced", label(SyncPairing.PAIRED))
        // Relay custody and pending work never count as synced; the verified point keeps its causal meaning.
        assertTrue(label(SyncPairing.PAIRED) { it.copy(peerCoverageAt = now - 5_000) }!!.startsWith("Last synced"))
        assertEquals("Sync paused", label(SyncPairing.PAIRED) { it.copy(paused = true, transferring = true) })
        assertEquals("Sync off", label(SyncPairing.PAIRED) { it.copy(enabled = false, mutualAt = now - 500) })
        assertTrue(label(SyncPairing.PAIRED) { it.copy(peerCoverageAt = now - 5_000, custody = 1, pending = 1) }!!.startsWith("Last synced"))
        assertTrue(label(SyncPairing.PAIRED) { it.copy(mutualAt = now - 5_000, actionable = "Relay unavailable") }!!.startsWith("Last synced"))
        // Offline is reported in settings; the pill keeps the last verified time instead of guessing.
        assertTrue(label(SyncPairing.PAIRED) { it.copy(mutualAt = now - 120_000, offline = true) }!!.startsWith("Last synced"))
        val paired = TrackingSyncStatus(pairing = SyncPairing.PAIRED)
        assertTrue(paired.paired && !paired.awaitingApproval)
        assertTrue(TrackingSyncStatus(pairing = SyncPairing.LINKING).let { it.paired && it.awaitingApproval })
        for (pairing in listOf(SyncPairing.UNKNOWN, SyncPairing.ABSENT, SyncPairing.UNAVAILABLE, SyncPairing.RESET_REQUIRED)) {
            assertFalse(TrackingSyncStatus(pairing = pairing).paired)
        }
        assertEquals(SyncPairing.UNKNOWN, TrackingSyncStatus().pairing)
    }

    @Test fun generatedEditorQuantityRoundsItsPresentationOnly() {
        val exact = 88721L
        val draft = Volume.format(exact, "oz", 5)
        assertEquals("3", Volume.editorDisplay(draft))
        assertEquals(exact, Volume.parse(draft, "oz"))
        assertEquals(exact, Volume.parse(Volume.convertInput(Volume.convertInput(draft, "oz", "mL"), "mL", "oz"), "oz"))
        assertEquals("12.35", Volume.editorDisplay("12.34567"))
        assertEquals("1.", Volume.editorDisplay("1."))
    }
}
