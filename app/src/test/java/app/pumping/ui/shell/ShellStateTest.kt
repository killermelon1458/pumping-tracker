package app.pumping.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shell navigation rules (pure; runs in every variant). Compose behavior: guiLabTest AppShellTest. */
class ShellStateTest {
    @Test fun stateBackRules() {
        val s = ShellState("a")
        assertFalse("Back on a destination is left to the system", s.back(twoPane = false))
        s.openSettings("appearance"); assertTrue(s.back(false)); assertTrue(s.settingsOpen); assertEquals(null, s.settingsPage)
        assertTrue(s.back(false)); assertFalse(s.settingsOpen)
        s.openSettings("appearance"); assertTrue(s.back(twoPane = true)); assertFalse("two panes: Back closes Settings", s.settingsOpen)
        s.openSettings(); s.select("b"); assertFalse(s.settingsOpen); assertEquals("b", s.current)
    }
}
