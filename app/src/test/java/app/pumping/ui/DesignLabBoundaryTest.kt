package app.pumping.ui

import app.pumping.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

/** Runs in every unit-test variant: only the GUI development identity contains the gallery and playground. */
class DesignLabBoundaryTest {
    @Test fun labExistsOnlyInTheGuiIdentity() {
        assertEquals(BuildConfig.APPLICATION_ID.endsWith(".gui") && BuildConfig.DEBUG, designLabAvailable)
    }

    /** Not only hidden: when unavailable, no gallery or playground class is compiled into the variant at all. */
    @Test fun labClassesAreCompiledOnlyWhereAvailable() {
        for (name in listOf("app.pumping.ui.lab.DesignLabKt", "app.pumping.ui.lab.LabState", "app.pumping.ui.lab.LabGalleryKt",
            "app.pumping.ui.lab.LabTrackingPagesKt", "app.pumping.ui.lab.LabEntry")) {
            val present = runCatching { Class.forName(name, false, javaClass.classLoader) }.isSuccess
            assertEquals("$name present", designLabAvailable, present)
        }
    }
}
