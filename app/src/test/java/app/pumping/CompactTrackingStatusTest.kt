package app.pumping

import app.pumping.data.Settings
import app.pumping.domain.Volume
import app.pumping.sync.TrackingSyncStatus
import app.pumping.ui.compactSyncLabel
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class CompactTrackingStatusTest {
    @Test fun labelsUseCalendarBoundariesAndKeepTheVerifiedPointWhenPending() {
        val saved = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            fun date(year: Int, month: Int, day: Int, hour: Int) =
                LocalDate.of(year, month, day).atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val now = date(2026, 12, 7, 9)
            val status = TrackingSyncStatus(enabled = true, paired = true)
            val settings = Settings(clock24 = true)
            fun label(at: Long) = compactSyncLabel(status.copy(mutualAt = at), now, settings)
            assertEquals("Synced", label(now - 1_000))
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
