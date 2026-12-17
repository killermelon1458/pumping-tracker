package app.pumping.ui.foundation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Connected-choice layout over option counts, label lengths, widths, font scales and selected positions, with real
 * text rendering (Robolectric native graphics). Every rendered group must be coherent (no mid-word breaks, clipping,
 * unequal cells or sub-48dp targets) and selection must never change any cell's geometry.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w900dp-h1600dp-xxhdpi")
class ChoiceGroupTest {
    @get:Rule val compose = createComposeRule()

    private val sets = listOf(
        listOf("oz", "mL"),
        listOf("Day", "Week", "Month"),
        listOf("System", "Light", "Dark"),
        listOf("Flow", "Mosaic", "Harmony"),
        listOf("Comfortable", "Compact"),
        listOf("Standard", "Linen", "Mist", "Paper"),
        listOf("Not specified", "Breast milk", "Breastfeeding", "Formula"),
        listOf("Standardeinstellung", "Benachrichtigungen", "Automatisch", "Aus"), // synthetic translated labels
        listOf("1 h", "1.5 h", "2 h", "2.5 h", "3 h", "4 h"),
    )
    private val widths = listOf(240, 280, 296, 320, 360, 600, 840)
    private val scales = listOf(1.0f, 1.3f, 1.5f, 2.0f)

    private var options by mutableStateOf(sets[0])
    private var selected by mutableStateOf(sets[0][0])
    private var width by mutableStateOf(360)
    private var scale by mutableFloatStateOf(1f)

    private fun render() = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) {
            AppTheme(ProductPalette.PINK, dark = true) {
                Box(Modifier.width(width.dp)) { ChoiceGroup(options, selected, { it }, { selected = it }, tag = "c") }
            }
        }
    }

    private fun arrangement() = compose.onNodeWithTag("c-group", useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(ChoiceArrangementKey)!!

    @Test fun everyCombinationIsCoherentAndSelectionNeverChangesGeometry() {
        render()
        val failures = mutableListOf<String>()
        val used = mutableMapOf<ChoiceArrangement, Int>()
        var unavoidable = 0
        for (set in sets) for (w in widths) for (s in scales) {
            options = set; width = w; scale = s
            var reference: List<Rect>? = null
            for (pick in listOf(set.first(), set[set.size / 2], set.last()).distinct()) {
                selected = pick; compose.waitForIdle()
                val cells = compose.choiceCells("c", set, set)
                val container = compose.onNodeWithTag("c-group", useUnmergedTree = true).getBoundsInRoot()
                    .let { Rect(it.left.value, it.top.value, it.right.value, it.bottom.value) }
                val arrangement = arrangement()
                used[arrangement] = (used[arrangement] ?: 0) + 1
                var problems = choiceProblems(cells, container)
                // A single word wider than the whole width cannot be laid out without a break; the list is the
                // last resort and must still be unclipped and regular. Only the synthetic long labels reach this.
                if (arrangement == ChoiceArrangement.LIST && set == sets[7]) {
                    val forced = problems.filter { it.contains("breaks mid-word") }
                    unavoidable += forced.size; problems = problems - forced.toSet()
                }
                problems.forEach { failures += "$set w=$w font=$s selected=$pick $arrangement: $it" }
                val bounds = cells.map { it.bounds }
                if (reference == null) reference = bounds
                else if (bounds.zip(reference).any { (a, b) -> Math.abs(a.top - b.top) > 0.75f || Math.abs(a.height - b.height) > 0.75f ||
                        Math.abs(a.left - b.left) > 0.75f || Math.abs(a.width - b.width) > 0.75f })
                    failures += "$set w=$w font=$s: geometry changed when selecting $pick"
            }
        }
        println("CHOICE arrangements used: $used; unavoidable single-word breaks (synthetic long labels only): $unavoidable")
        assertTrue(failures.take(40).joinToString("\n", "${failures.size} failures:\n"), failures.isEmpty())
        assertTrue("all four arrangements exercised: $used", used.keys == ChoiceArrangement.entries.toSet())
    }

    @Test fun lightSurfaceSelectorAtThePhoneWidthThatFailedIn1632() {
        render()
        options = listOf("Standard", "Linen", "Mist", "Paper"); width = 296 // Appearance content width on a 360dp phone
        for (s in scales) {
            scale = s
            for (pick in options) {
                selected = pick; compose.waitForIdle()
                val cells = compose.choiceCells("c", options, options)
                assertEquals("font $s selected $pick: ${choiceProblems(cells)}", emptyList<String>(), choiceProblems(cells))
                assertTrue("Standard is never split at font $s", cells.first().lines.all { it.trim() == "Standard" })
            }
        }
    }

    @Test fun selectingByTapUpdatesStateAndSemantics() {
        render()
        options = listOf("Day", "Week", "Month"); selected = "Day"; compose.waitForIdle()
        compose.onNodeWithTag("c-Month", useUnmergedTree = true).performClick()
        assertEquals("Month", selected)
    }

    @Test fun planPrefersOneRowThenWrappedRowThenFullGridThenList() {
        val lines = { _: Int, _: Float -> 1 }
        fun planChoices(a: Float, g: Float, s: List<Float>, w: List<Float>, l: (Int, Float) -> Int) = app.pumping.ui.foundation.planChoices(a, g, s, w, l, 52f, 52f)
        // The check is dropped before the arrangement changes.
        assertEquals(ChoicePlan(ChoiceArrangement.ROW, 3, check = false),
            app.pumping.ui.foundation.planChoices(296f, 2f, List(3) { 60f }, List(3) { 60f }, lines, 46f, 22f))
        assertEquals(ChoiceArrangement.ROW, planChoices(400f, 2f, listOf(40f, 40f, 40f), listOf(40f, 40f, 40f), lines).arrangement)
        assertEquals(ChoiceArrangement.WRAPPED_ROW,
            planChoices(300f, 2f, listOf(120f, 40f), listOf(60f, 40f), { _, _ -> 2 }).arrangement)
        assertEquals(ChoicePlan(ChoiceArrangement.GRID, 2),
            planChoices(300f, 2f, List(4) { 90f }, List(4) { 90f }, lines))
        assertEquals(ChoicePlan(ChoiceArrangement.ROW, 3),
            app.pumping.ui.foundation.planChoices(400f, 2f, List(3) { 60f }, List(3) { 60f }, lines, 46f, 22f))
        // Three options never become a 2+1 grid: list instead.
        assertEquals(ChoiceArrangement.LIST, planChoices(200f, 2f, List(3) { 90f }, List(3) { 90f }, lines).arrangement)
        // Wrapping is not used when any label would need three lines.
        assertEquals(ChoicePlan(ChoiceArrangement.GRID, 2),
            planChoices(300f, 2f, List(4) { 150f }, List(4) { 20f }, { _, w -> if (w < 90f) 3 else 2 }))
    }
}
