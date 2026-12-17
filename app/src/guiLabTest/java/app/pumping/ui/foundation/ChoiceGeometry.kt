package app.pumping.ui.foundation

import app.pumping.ui.foundation.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Measured geometry of a rendered connected choice: one entry per option, with its bounds and its label's text layout.
 * [problems] lists every rule violation (mid-word break, ellipsis/overflow, unequal heights or widths within a row,
 * touch target under 48dp, option outside the container). An empty list means the group is coherent.
 */
data class ChoiceCell(val label: String, val bounds: Rect, val lines: List<String>, val overflow: Boolean)

fun ComposeContentTestRule.choiceCells(tag: String, keys: List<String>, labels: List<String>): List<ChoiceCell> =
    keys.zip(labels).map { (key, label) ->
        val node = onNode(hasTestTag("$tag-$key"), useUnmergedTree = true)
        val bounds = node.getBoundsInRoot().let { Rect(it.left.value, it.top.value, it.right.value, it.bottom.value) }
        val textNode = onNode(hasText(label) and hasAnyAncestor(hasTestTag("$tag-$key")), useUnmergedTree = true)
        val text = textNode.fetchSemanticsNode()
        val tb = textNode.getBoundsInRoot()
        val results = mutableListOf<TextLayoutResult>()
        text.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        val layout = results.first()
        val lines = (0 until layout.lineCount).map { label.substring(layout.getLineStart(it), layout.getLineEnd(it)) }
        // Clipped: an ellipsized line, text missing from the laid-out lines, or label bounds outside the cell.
        val clipped = (0 until layout.lineCount).any { layout.isLineEllipsized(it) } || lines.joinToString("") != label ||
            tb.left.value < bounds.left - 0.75f || tb.right.value > bounds.right + 0.75f ||
            tb.top.value < bounds.top - 0.75f || tb.bottom.value > bounds.bottom + 0.75f
        ChoiceCell(label, bounds, lines, clipped)
    }

fun choiceProblems(cells: List<ChoiceCell>, container: Rect? = null, minTarget: Dp = 48.dp, tolerance: Float = 0.75f): List<String> {
    val out = mutableListOf<String>()
    cells.forEach { c ->
        // A line may end only at a word boundary: the next line must start a new word.
        c.lines.dropLast(1).forEachIndexed { i, line ->
            val next = c.lines[i + 1]
            if (!line.endsWith(" ") && !line.endsWith("-") && !next.startsWith(" ")) out += "'${c.label}' breaks mid-word: ${c.lines}"
        }
        if (c.overflow) out += "'${c.label}' is clipped or ellipsized"
        if (c.bounds.height + tolerance < minTarget.value) out += "'${c.label}' is ${c.bounds.height}dp tall (< ${minTarget.value})"
        if (container != null && (c.bounds.left < container.left - tolerance || c.bounds.right > container.right + tolerance))
            out += "'${c.label}' lies outside the container"
    }
    // Rows: cells whose vertical extents overlap belong to the same visual row.
    val rows = mutableListOf<MutableList<ChoiceCell>>()
    cells.sortedBy { it.bounds.top }.forEach { c ->
        val row = rows.firstOrNull { r -> r.any { it.bounds.top < c.bounds.bottom - tolerance && c.bounds.top < it.bounds.bottom - tolerance } }
        if (row != null) row += c else rows += mutableListOf(c)
    }
    rows.forEach { row ->
        if (row.maxOf { it.bounds.top } - row.minOf { it.bounds.top } > tolerance)
            out += "misaligned tops in a row: " + row.joinToString { "${it.label}=${it.bounds.top}" }
        if (row.maxOf { it.bounds.height } - row.minOf { it.bounds.height } > tolerance)
            out += "unequal heights in a row: " + row.joinToString { "${it.label}=${it.bounds.height}" }
        if (row.size > 1 && row.maxOf { it.bounds.width } - row.minOf { it.bounds.width } > tolerance)
            out += "unequal widths in a row: " + row.joinToString { "${it.label}=${it.bounds.width}" }
    }
    return out
}
