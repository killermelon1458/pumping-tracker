package app.pumping.ui.lab

import app.pumping.ui.foundation.*
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.pumping.domain.EditorKind
import app.pumping.domain.Volume
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** End-to-end demo logging through the lab UI: previews, forms, dialogs, layout editing and style switching. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class DesignLabTrackingTest {
    @get:Rule val compose = createComposeRule()
    private val lab get() = LabState.get()
    private var appearance by androidx.compose.runtime.mutableStateOf(
        LabAppearance(ProductPalette.PINK, false, GroupLayout.HYBRID, LightSurface.STANDARD, IconStyle.COLORFUL))
    private val t get() = lab.tracking

    @Before fun open() {
        LabClock.fixed = 1_765_000_000_000L
        LabState.resetForTest()
        compose.setContent { DesignLab(appearance, LabEntry.PLAYGROUND) {} }
    }

    @After fun clock() { LabClock.fixed = null }

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun tap(tag: String) = node(tag).performScrollTo().performClick()
    private fun tapAny(tag: String) { val n = node(tag); runCatching { n.performScrollTo() }; n.performClick() }
    private fun type(tag: String, text: String) { compose.onNodeWithTag(tag).performScrollTo().performTextClearance(); compose.onNodeWithTag(tag).performTextInput(text) }

    @Test fun pumpPreviewHeaderKeepsGearOnTheLastPumpRow() {
        tap("nav-Pump preview")
        assertEquals(LabRoute.PUMP_PREVIEW, lab.route)
        val label = compose.onNodeWithText("Last pump").getBoundsInRoot()
        val gear = node("preview-settings").getBoundsInRoot()
        assertTrue(gear.top < label.bottom && label.top < gear.bottom)
        node("preview-sync-pill").assertIsDisplayed()
        tapAny("preview-settings")
        assertEquals("no Settings inside the playground", LabRoute.PUMP_PREVIEW, lab.route)
        tapAny("primary-OK")
    }

    @Test fun pumpCreateEditCancelAndDeleteThroughTheForms() {
        val before = t.sessions.size
        tap("nav-Pump preview")
        compose.onNodeWithText("Quick Log").performClick()
        assertEquals(LabRoute.PUMP_LOG, lab.route)
        node("primary-Save").assertIsNotEnabled() // no output yet
        type("pump-volume", "6.25")
        tapAny("primary-Save")
        assertEquals(LabRoute.PUMP_PREVIEW, lab.route)
        assertEquals(before + 1, t.sessions.size)
        val created = t.sessions.first { it.volume == Volume.parse("6.25", "oz") }
        node("session-${created.id}").assertExists()

        // Edit: change the volume; history and aggregates follow.
        tapAny("session-${created.id}")
        type("pump-volume", "7")
        tapAny("primary-Save")
        assertEquals(Volume.parse("7", "oz"), t.sessions.first { it.id == created.id }.volume)

        // Cancel with changes asks first and leaves the record unchanged.
        tapAny("session-${created.id}")
        type("pump-volume", "1")
        tapAny("text-Cancel")
        node("pump-discard").assertIsDisplayed()
        tapAny("destructive-Discard")
        assertEquals(Volume.parse("7", "oz"), t.sessions.first { it.id == created.id }.volume)
        assertNull(t.pumpDraft)

        // Delete needs confirmation.
        tapAny("session-${created.id}")
        tap("destructive-Delete session")
        compose.onNode(hasTestTag("text-Cancel") and hasAnyAncestor(hasTestTag("pump-delete")), useUnmergedTree = true).performClick()
        assertTrue(t.sessions.any { it.id == created.id })
        tap("destructive-Delete session")
        tapAny("destructive-Delete")
        assertFalse(t.sessions.any { it.id == created.id })
        assertEquals(before, t.sessions.size)
    }

    @Test fun switchingAppearanceInAFormKeepsTheDraft() {
        tap("nav-Pump preview")
        compose.onNodeWithText("Quick Log").performClick()
        type("pump-volume", "3.5")
        appearance = appearance.copy(layout = GroupLayout.SEGMENTED, palette = ProductPalette.TEAL, dark = false); compose.waitForIdle()
        assertEquals("3.5", t.pumpDraft!!.total)
        compose.onNodeWithTag("pump-volume").assertExists()
        appearance = appearance.copy(dark = true); compose.waitForIdle()
        assertEquals("3.5", t.pumpDraft!!.total)
    }

    @Test fun layoutEditorHidesReordersAndRestoresPerForm() {
        tap("nav-Pump preview")
        compose.onNodeWithText("Quick Log").performClick()
        tap("secondary-Edit layout")
        tapAny("layout-show-notes")
        tapAny("layout-up-milk")
        tapAny("primary-Done")
        val pump = t.layouts.arrangement(EditorKind.PUMP)
        assertTrue("notes" in pump.hidden)
        assertTrue(pump.order.indexOf("milk") < EditorKind.PUMP.sections.indexOfFirst { it.id == "milk" })
        compose.onAllNodesWithTag("pump-notes").assertCountEquals(0)
        assertTrue("notes" !in t.layouts.arrangement(EditorKind.FEEDING).hidden)
        node("layout-hidden-summary").performScrollTo().assertIsDisplayed()
        tap("secondary-Edit layout")
        tapAny("text-Reset to default")
        tapAny("primary-Done")
        assertTrue(t.layouts.arrangement(EditorKind.PUMP).hidden.isEmpty())
    }

    @Test fun feedingCreateValidateEditAndDelete() {
        val before = t.feedings.size
        tap("nav-Feeding preview")
        tapAny("log-feeding")
        assertEquals(LabRoute.FEEDING_LOG, lab.route)
        tapAny("primary-Save")
        node("feeding-validation").performScrollTo().assertIsDisplayed()
        assertEquals(before, t.feedings.size)
        tap("feeding-source-Breast milk")
        type("feeding-total", "3.5")
        tapAny("primary-Save")
        assertEquals(LabRoute.FEEDING_PREVIEW, lab.route)
        assertEquals(before + 1, t.feedings.size)
        val created = t.feedings.first { it.total == Volume.parse("3.5", "oz") }
        tapAny("feeding-${created.id}")
        tap("destructive-Delete feeding")
        tapAny("destructive-Delete")
        assertEquals(before, t.feedings.size)
    }

    @Config(qualifiers = "w1280dp-h800dp-land")
    @Test fun tabletLandscapeCapsFormAndPreviewWidths() {
        tap("nav-Pump preview")
        val list = compose.onNodeWithText("Last pump").getBoundsInRoot()
        assertTrue(list.right - list.left <= 840.dp)
        compose.onNodeWithText("Quick Log").performClick()
        val form = node("form-scroll").getBoundsInRoot()
        assertTrue(form.right - form.left <= 720.dp)
        type("pump-volume", "2")
        tapAny("primary-Save")
        assertEquals(LabRoute.PUMP_PREVIEW, lab.route)
    }

    @Test fun emptyStateAndResetRestoreDemoRecords() {
        tap("nav-Pump preview")
        tapAny("preview-empty")
        compose.onNodeWithText("Record your first pump").assertExists()
        tapAny("preview-empty")
        val seeded = t.sessions.size
        t.deletePump(t.sessions.first().id)
        tapAny("lab-back")
        lab.density = UiDensity.COMPACT
        tap("secondary-Reset demo records")
        assertEquals(seeded, t.sessions.size)
        assertEquals("reset keeps the density override", UiDensity.COMPACT, lab.density)
    }
}
