package app.pumping.ui.foundation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** How a [ChoiceGroup] arranged its options for the space and text it measured (docs/gui/GUI_STANDARD.md §3). */
enum class ChoiceArrangement { ROW, WRAPPED_ROW, GRID, LIST }

/** [check]: whether every cell reserves room for the selection check (else the filled container and semantics show it). */
data class ChoicePlan(val arrangement: ChoiceArrangement, val columns: Int, val check: Boolean = true)

/** Exposed for tests and accessibility tooling: the arrangement a rendered group chose. */
val ChoiceArrangementKey = SemanticsPropertyKey<ChoiceArrangement>("ChoiceArrangement")
private var SemanticsPropertyReceiver.choiceArrangement by ChoiceArrangementKey

/** Horizontal space every option reserves besides its label: padding on both sides, plus the check when shown. */
internal val ChoicePadding = 10.dp
internal val ChoiceCheck = 18.dp
internal val ChoiceCheckGap = 6.dp
internal val PlainChrome = ChoicePadding * 2 + 2.dp
internal val CheckChrome = PlainChrome + ChoiceCheck + ChoiceCheckGap

/**
 * Pure layout decision, from measured text (all values in dp).
 * [singleLine]: each label's unwrapped width. [longestWord]: each label's widest word. [lines]: how many lines a label
 * needs at a given text width (word-boundary wrapping). Options never shrink, truncate or break inside a word.
 * Each arrangement is tried with the selection check reserved in every cell, then without it (the filled container,
 * weight and radio semantics still show the selection), before falling back to the next arrangement.
 */
fun planChoices(
    available: Float, gap: Float, singleLine: List<Float>, longestWord: List<Float>, lines: (index: Int, textWidth: Float) -> Int,
    checkChrome: Float = CheckChrome.value, plainChrome: Float = PlainChrome.value,
): ChoicePlan {
    val n = singleLine.size
    fun text(columns: Int, chrome: Float) = (available - gap * (columns - 1)) / columns - chrome
    fun fitsOneLine(columns: Int, chrome: Float) = text(columns, chrome) >= singleLine.max()
    fun fitsWrapped(columns: Int, chrome: Float) = text(columns, chrome).let { w -> w >= longestWord.max() && singleLine.indices.all { lines(it, w) <= 2 } }
    val chromes = listOf(true to checkChrome, false to plainChrome)
    if (n <= 1) return ChoicePlan(ChoiceArrangement.ROW, 1)
    for ((check, chrome) in chromes) if (fitsOneLine(n, chrome)) return ChoicePlan(ChoiceArrangement.ROW, n, check)
    for ((check, chrome) in chromes) if (fitsWrapped(n, chrome)) return ChoicePlan(ChoiceArrangement.WRAPPED_ROW, n, check)
    // An equal grid only when every row is full (2×2, 2×3, 3×2): no orphaned option, no uneven cells.
    for (columns in n - 1 downTo 2) if (n % columns == 0) for ((check, chrome) in chromes)
        if (fitsOneLine(columns, chrome) || fitsWrapped(columns, chrome)) return ChoicePlan(ChoiceArrangement.GRID, columns, check)
    return ChoicePlan(ChoiceArrangement.LIST, 1, fitsWrapped(1, checkChrome) || fitsOneLine(1, checkChrome))
}

/**
 * Connected single choice for a small set (2–6) of exclusive options: native Material 3 Expressive connected
 * ToggleButtons. The layout comes from measured labels at the current font scale and the available width:
 * one row → one row wrapped at word boundaries (≤ 2 lines) → equal grid → vertical list. Every cell in a row has the
 * same width and height; the selection check's space is reserved in every cell, so selecting never changes geometry.
 * Selection is shown by the filled container, the check icon and semantics (radio role, selected state).
 */
@Composable
fun <T> ChoiceGroup(
    options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier,
    tag: String = "segment", tagKey: (T) -> String = label, enabled: Boolean = true,
) {
    val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gap = ButtonGroupDefaults.ConnectedSpaceBetween
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val labels = options.map(label)
        val width = maxWidth
        val plan = remember(labels, width, density, style) {
            with(density) {
                fun measure(text: String, max: Int = Constraints.Infinity) =
                    measurer.measure(text, style, softWrap = max != Constraints.Infinity, constraints = Constraints(maxWidth = max))
                val single = labels.map { measure(it).size.width.toDp().value }
                val words = labels.map { l -> l.split(' ').filter { it.isNotEmpty() }.maxOf { measure(it).size.width.toDp().value } }
                planChoices(width.value, gap.value, single, words, { i, w -> measure(labels[i], w.dp.roundToPx().coerceAtLeast(1)).lineCount })
            }
        }
        val chrome = if (plan.check) CheckChrome else PlainChrome
        val textWidth = (width - gap * (plan.columns - 1)) / plan.columns - chrome
        Column(
            Modifier.fillMaxWidth().selectableGroup().testTag("$tag-group").semantics { choiceArrangement = plan.arrangement },
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            val rows = if (plan.arrangement == ChoiceArrangement.LIST) options.map { listOf(it) } else options.chunked(plan.columns)
            rows.forEachIndexed { r, row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEachIndexed { c, option ->
                        val shapes = if (plan.arrangement == ChoiceArrangement.LIST) listShapes(r, rows.size) else when {
                            row.size == 1 -> ToggleButtonDefaults.shapesFor(ButtonDefaults.MinHeight)
                            c == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            c == row.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        }
                        ChoiceCell(label(option), option == selected, plan.check, { onSelect(option) }, shapes, style, textWidth, enabled,
                            Modifier.weight(1f).fillMaxHeight().testTag("$tag-${tagKey(option)}"))
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceCell(text: String, on: Boolean, check: Boolean, onClick: () -> Unit, shapes: ToggleButtonShapes, style: TextStyle, textWidth: Dp,
                       enabled: Boolean, modifier: Modifier) {
    ToggleButton(
        checked = on, onCheckedChange = { onClick() },
        modifier = modifier.heightIn(min = 48.dp).semantics { role = Role.RadioButton; this.selected = on },
        enabled = enabled, shapes = shapes,
        contentPadding = PaddingValues(horizontal = ChoicePadding, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (on && check) { Icon(Icons.Filled.Check, null, Modifier.size(ChoiceCheck)); Spacer(Modifier.width(ChoiceCheckGap)) }
            // The label's width is fixed by the plan, not by the selection, so wrapping never changes on selection.
            Text(text, Modifier.widthIn(max = textWidth.coerceAtLeast(1.dp)), style = style, textAlign = TextAlign.Center, softWrap = true)
        }
    }
}

private fun listShapes(index: Int, count: Int): ToggleButtonShapes {
    val big = 20.dp; val small = 6.dp
    val shape = RoundedCornerShape(
        topStart = if (index == 0) big else small, topEnd = if (index == 0) big else small,
        bottomStart = if (index == count - 1) big else small, bottomEnd = if (index == count - 1) big else small,
    )
    return ToggleButtonShapes(shape = shape, pressedShape = RoundedCornerShape(small), checkedShape = shape)
}

/**
 * Several independent selections (multi-select): native separate ToggleButtons that flow onto further lines. Each
 * keeps checkbox semantics, a 48dp target and labels that wrap only at word boundaries within the available width.
 */
@Composable
fun MultiChoice(options: List<String>, isSelected: (String) -> Boolean, onToggle: (String) -> Unit,
                enabled: Boolean = true, tag: String = "chip") {
    val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val max = maxWidth
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEach { option ->
                val on = isSelected(option)
                ToggleButton(on, { onToggle(option) }, Modifier.heightIn(min = 48.dp).widthIn(max = max)
                    .semantics { role = Role.Checkbox }.testTag("$tag-$option"), enabled = enabled,
                    contentPadding = PaddingValues(horizontal = ChoicePadding, vertical = 6.dp)) {
                    if (on) { Icon(Icons.Filled.Check, null, Modifier.size(ChoiceCheck)); Spacer(Modifier.width(ChoiceCheckGap)) }
                    Text(option, style = style, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
