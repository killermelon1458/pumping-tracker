package app.pumping.ui

import app.pumping.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

/** Runs in every unit-test variant: only the GUI development identity contains the design laboratory. */
class DesignLabBoundaryTest {
    @Test fun labExistsOnlyInTheGuiIdentity() {
        assertEquals(BuildConfig.APPLICATION_ID.endsWith(".gui"), designLabAvailable)
    }
}
