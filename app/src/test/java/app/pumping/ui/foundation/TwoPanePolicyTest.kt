package app.pumping.ui.foundation

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two-pane Settings account for font scale (followup 16; 1.6.34 tablet portrait at font 1.5 wrapped every row). */
class TwoPanePolicyTest {
    @Test fun defaultFontKeepsTheExistingThreshold() {
        assertTrue(twoPaneFits(700.dp, 1f)); assertFalse(twoPaneFits(699.dp, 1f))
        assertTrue("smaller text never raises the threshold", twoPaneFits(700.dp, 0.85f))
    }

    @Test fun largeTextNeedsProportionallyMoreRoom() {
        assertFalse("Tab S6 portrait (≈711dp) at font 1.5 uses one pane", twoPaneFits(711.dp, 1.5f))
        assertTrue("Tab S6 landscape (≈1138dp) at font 1.5 keeps two panes", twoPaneFits(1138.dp, 1.5f))
        assertFalse(twoPaneFits(1300.dp, 2f)); assertTrue(twoPaneFits(1400.dp, 2f))
    }

    @Test fun listPaneScalesWithFontAndLeavesTheDetailMostOfTheWidth() {
        assertEquals(300.dp, listPaneWidth(711.dp, 1f))
        assertEquals(450.dp, listPaneWidth(1138.dp, 1.5f))
        assertTrue(listPaneWidth(1050.dp, 1.5f) <= 1050.dp * 0.45f)
        assertEquals(400.dp, listPaneWidth(1280.dp, 1f))
    }
}
