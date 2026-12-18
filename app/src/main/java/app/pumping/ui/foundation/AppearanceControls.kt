package app.pumping.ui.foundation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Choice controls for appearance properties (docs/gui/GUI_STANDARD.md §3). Each shows what it selects (a swatch, a
 * surface sample, a miniature of the group geometry) and falls back from equal cells in one row to a list of full
 * rows when the measured labels do not fit, so nothing is clipped, broken mid-word or shrunk.
 */

/** True when [labels] fit one per equal cell across [available] at the current font scale (cell padding [chrome]). */
@Composable
private fun cellsFit(available: Dp, labels: List<String>, gap: Dp, chrome: Dp, minCell: Dp): Boolean {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = MaterialTheme.typography.labelLarge
    val widest = labels.maxOf { with(density) { measurer.measure(it, style).size.width.toDp() } }
    val cell = (available - gap * (labels.size - 1)) / labels.size
    return cell >= maxOf(minCell, widest + chrome)
}

/** A palette choice: circular swatches in the palette's accent for the current mode, with names and radio semantics. */
@Composable
fun PaletteSwatches(selected: ProductPalette, dark: Boolean, onSelect: (ProductPalette) -> Unit, tag: String = "palette") {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val row = cellsFit(maxWidth, ProductPalette.entries.map { it.label }, 8.dp, 16.dp, 72.dp)
        val swatch: @Composable (ProductPalette) -> Unit = { p ->
            val color = appColorScheme(p, dark).primary
            Box(Modifier.size(40.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
                if (p == selected) Icon(Icons.Filled.Check, null, Modifier.size(22.dp), tint = appColorScheme(p, dark).onPrimary)
            }
        }
        if (row) Row(Modifier.fillMaxWidth().selectableGroup().testTag("$tag-row"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProductPalette.entries.forEach { p ->
                Column(
                    Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                        .selectable(p == selected, role = Role.RadioButton) { onSelect(p) }.testTag("$tag-${p.name}").padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    swatch(p)
                    Text(p.label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                        color = if (p == selected) LocalAppRoles.current.accentText else MaterialTheme.colorScheme.onSurface)
                }
            }
        } else Column(Modifier.fillMaxWidth().selectableGroup().testTag("$tag-list")) {
            ProductPalette.entries.forEach { p ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp))
                    .selectable(p == selected, role = Role.RadioButton) { onSelect(p) }.testTag("$tag-${p.name}").padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    swatch(p)
                    Text(p.label, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/**
 * Light surface choice as selectable rows, each with a sample of the surface it selects (page, card and accent).
 * Rows (not a 2x2 grid) give every option a full line for its name and description at any width or font scale.
 */
@Composable
fun LightSurfaceRows(selected: LightSurface, palette: ProductPalette, onSelect: (LightSurface) -> Unit, tag: String = "light") {
    Column(Modifier.fillMaxWidth().selectableGroup().testTag("$tag-group")) {
        LightSurface.entries.forEach { surface ->
            val t = lightSurfaceTokens(palette, surface)
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp))
                .selectable(surface == selected, role = Role.RadioButton) { onSelect(surface) }.testTag("$tag-${surface.name}")
                .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // Sample: the page color with a card and an accent line, as the surface renders them.
                Box(Modifier.size(width = 52.dp, height = 40.dp).clip(RoundedCornerShape(8.dp)).background(t.background)
                    .border(1.dp, t.outlineVariant, RoundedCornerShape(8.dp)).padding(6.dp)) {
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(5.dp)).background(t.group)) {
                        Box(Modifier.padding(5.dp).size(width = 22.dp, height = 4.dp).background(appColorScheme(palette, false).primary, CircleShape))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(surface.label, style = MaterialTheme.typography.bodyLarge)
                    Text(surface.summary, style = MaterialTheme.typography.bodyMedium, color = LocalAppRoles.current.supporting)
                }
                RadioButton(surface == selected, null)
            }
        }
    }
}

/** Group style choice: a miniature of each geometry, in equal tiles when they fit, else rows with the miniature. */
@Composable
fun GroupStyleChoice(selected: GroupLayout, onSelect: (GroupLayout) -> Unit, tag: String = "layout") {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tiles = cellsFit(maxWidth, GroupLayout.entries.map { it.label }, 8.dp, 24.dp, 88.dp)
        if (tiles) Row(Modifier.fillMaxWidth().selectableGroup().testTag("$tag-tiles"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupLayout.entries.forEach { l ->
                val chosen = l == selected
                Surface(
                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).selectable(chosen, role = Role.RadioButton) { onSelect(l) }.testTag("$tag-${l.name}"),
                    shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(if (chosen) 2.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        GroupMiniature(l, Modifier.fillMaxWidth().height(56.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (chosen) { Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = LocalAppRoles.current.accentText); Spacer(Modifier.width(4.dp)) }
                            Text(l.label, style = MaterialTheme.typography.labelLarge,
                                color = if (chosen) LocalAppRoles.current.accentText else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        } else Column(Modifier.fillMaxWidth().selectableGroup().testTag("$tag-list")) {
            GroupLayout.entries.forEach { l ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp))
                    .selectable(l == selected, role = Role.RadioButton) { onSelect(l) }.testTag("$tag-${l.name}").padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(width = 64.dp, height = 48.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.background).padding(4.dp)) {
                        GroupMiniature(l, Modifier.fillMaxSize())
                    }
                    Text(l.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    RadioButton(l == selected, null)
                }
            }
        }
    }
}

/** A drawing of [layout]'s geometry: three rows as a plain list, as tiles, or on one card. Decorative. */
@Composable
fun GroupMiniature(layout: GroupLayout, modifier: Modifier) {
    val r = LocalAppRoles.current
    val line = r.supporting.copy(alpha = 0.55f)
    val divider = r.divider
    val card = r.group
    val treatment = groupTreatment(layout)
    Canvas(modifier) {
        val rows = 3
        val gap = if (treatment.segmented) size.height * 0.07f else 0f
        val rowH = (size.height - gap * (rows - 1)) / rows
        val radius = CornerRadius(size.height * 0.16f)
        if (treatment.card && !treatment.segmented) drawRoundRect(card, size = size, cornerRadius = radius)
        for (i in 0 until rows) {
            val top = i * (rowH + gap)
            if (treatment.segmented) drawRoundRect(card, Offset(0f, top), Size(size.width, rowH),
                cornerRadius = CornerRadius(if (i == 0 || i == rows - 1) radius.x else radius.x * 0.3f))
            drawRoundRect(line, Offset(size.width * 0.1f, top + rowH * 0.4f), Size(size.width * 0.55f, rowH * 0.2f), CornerRadius(rowH * 0.1f))
            if (treatment.dividers && i < rows - 1) drawLine(divider, Offset(size.width * 0.08f, top + rowH), Offset(size.width * 0.92f, top + rowH), 2f)
        }
    }
}
