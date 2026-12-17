package app.pumping.ui.lab

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/* ---------- Page scaffold ---------- */

/** Page with a Back control, title and a persistent "Demo" marker. Content scrolls; width is capped for tablets. */
@Composable
fun LabPage(
    title: String,
    scroll: androidx.compose.foundation.ScrollState,
    onBack: () -> Unit,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val t = LocalLabTokens.current
    // At large font scales the badge moves under the title, so long titles are never broken mid-word.
    val largeText = LocalDensity.current.fontScale >= 1.3f
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack, Modifier.testTag("lab-back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Column(Modifier.weight(1f).padding(end = if (largeText) 12.dp else 0.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
                if (largeText) DemoBadge(Modifier.padding(top = 4.dp))
            }
            if (!largeText) DemoBadge(Modifier.padding(end = 12.dp))
        }
        Box(Modifier.fillMaxSize().verticalScroll(scroll), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = t.page).padding(bottom = 32.dp, top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(t.groupGap),
                content = content,
            )
        }
    }
}

@Composable
fun DemoBadge(modifier: Modifier = Modifier) {
    Surface(modifier, shape = CircleShape, color = LocalLabRoles.current.warningContainer,
        contentColor = LocalLabRoles.current.onWarningContainer) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Science, null, Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Demo", style = MaterialTheme.typography.labelMedium)
        }
    }
}

/* ---------- Groups ---------- */

enum class Accent { PRIMARY, ALT, SUCCESS, WARNING, INFO, NEUTRAL, DESTRUCTIVE }

@Composable
fun accentColor(accent: Accent): Color {
    val r = LocalLabRoles.current
    return when (accent) {
        Accent.PRIMARY -> MaterialTheme.colorScheme.primary
        Accent.ALT -> r.accentAlt
        Accent.SUCCESS -> r.success
        Accent.WARNING -> r.warning
        Accent.INFO -> r.info
        Accent.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
        Accent.DESTRUCTIVE -> r.destructive
    }
}

class LabGroupScope {
    internal val rows = mutableListOf<Pair<Boolean, @Composable () -> Unit>>()
    /** [leading] says whether the row has a leading icon, so dividers can start at the text. */
    fun row(leading: Boolean = true, content: @Composable () -> Unit) { rows += leading to content }
}

/**
 * A settings section. The same rows render as one continuous surface with inset dividers (A, C) or as
 * separate segments with small gaps and connected outer corners (B).
 */
@Composable
fun LabGroup(
    heading: String? = null,
    modifier: Modifier = Modifier,
    headingColor: Color? = null,
    footer: String? = null,
    content: LabGroupScope.() -> Unit,
) {
    val style = LocalLabStyle.current
    val t = LocalLabTokens.current
    val r = LocalLabRoles.current
    val scope = LabGroupScope().apply(content)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (heading != null) Text(
            heading,
            Modifier.padding(start = t.rowHorizontal, top = 2.dp).semantics { heading() },
            style = if (style.coloredHeadings) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
            color = headingColor ?: if (style.coloredHeadings) r.heading else r.supporting,
        )
        val count = scope.rows.size
        if (style.segmented) {
            Column(verticalArrangement = Arrangement.spacedBy(t.segmentGap)) {
                scope.rows.forEachIndexed { i, (_, row) ->
                    val big = t.outerCorner; val small = t.innerCorner
                    val shape = RoundedCornerShape(
                        topStart = if (i == 0) big else small, topEnd = if (i == 0) big else small,
                        bottomStart = if (i == count - 1) big else small, bottomEnd = if (i == count - 1) big else small,
                    )
                    Surface(shape = shape, color = r.group, modifier = Modifier.fillMaxWidth().clip(shape)) { row() }
                }
            }
        } else {
            val shape = RoundedCornerShape(t.outerCorner)
            Surface(shape = shape, color = r.group, modifier = Modifier.fillMaxWidth().clip(shape)) {
                Column {
                    val inset = t.rowHorizontal + if (scope.rows.any { it.first }) iconSlot() + t.iconGap else 0.dp
                    scope.rows.forEachIndexed { i, (_, row) ->
                        row()
                        if (style.dividers && i < count - 1) HorizontalDivider(Modifier.padding(start = inset, end = t.rowHorizontal),
                            thickness = 1.dp, color = r.divider)
                    }
                }
            }
        }
        if (footer != null) Text(footer, Modifier.padding(horizontal = t.rowHorizontal),
            style = MaterialTheme.typography.bodySmall, color = r.supporting)
    }
}

@Composable
private fun iconSlot() = if (LocalLabStyle.current.circularIcons) LocalLabTokens.current.iconBox else 24.dp

@Composable
fun LeadingIcon(icon: ImageVector, accent: Accent) {
    val color = accentColor(accent)
    if (LocalLabStyle.current.circularIcons) {
        Box(Modifier.size(LocalLabTokens.current.iconBox).background(color.copy(alpha = if (LocalLabRoles.current.dark) 0.2f else 0.14f), CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = color)
        }
    } else Icon(icon, null, Modifier.size(24.dp), tint = if (accent == Accent.DESTRUCTIVE) color else MaterialTheme.colorScheme.onSurfaceVariant)
}

/* ---------- Rows ---------- */

@Composable
private fun RowFrame(
    modifier: Modifier,
    icon: ImageVector?,
    accent: Accent,
    enabled: Boolean,
    trailing: @Composable (RowScope.() -> Unit)?,
    text: @Composable ColumnScope.() -> Unit,
) {
    val t = LocalLabTokens.current
    Row(
        modifier.fillMaxWidth().heightIn(min = t.rowMinHeight).padding(horizontal = t.rowHorizontal, vertical = t.rowVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(Modifier.dim(enabled)) { LeadingIcon(icon, accent) }
            Spacer(Modifier.width(t.iconGap))
        }
        Column(Modifier.weight(1f).dim(enabled), verticalArrangement = Arrangement.spacedBy(2.dp), content = text)
        if (trailing != null) { Spacer(Modifier.width(12.dp)); trailing() }
    }
}

private fun Modifier.dim(enabled: Boolean) = if (enabled) this else this.alpha(0.45f)

@Composable
private fun RowTitle(title: String, color: Color = MaterialTheme.colorScheme.onSurface) =
    Text(title, style = MaterialTheme.typography.bodyLarge, color = color)

@Composable
private fun RowSummary(summary: String) =
    Text(summary, style = MaterialTheme.typography.bodyMedium, color = LocalLabRoles.current.supporting)

/** Opens another page. Chevron, ripple and the "Open" action label make the navigation explicit. */
@Composable
fun NavRow(
    title: String,
    summary: String? = null,
    icon: ImageVector? = null,
    accent: Accent = Accent.PRIMARY,
    value: String? = null,
    tag: String = "nav-$title",
    onClick: () -> Unit,
) {
    RowFrame(Modifier.clickable(role = Role.Button, onClickLabel = "Open", onClick = onClick).testTag(tag), icon, accent, true, {
        if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = LocalLabRoles.current.supporting)
    }) {
        RowTitle(title)
        if (summary != null) RowSummary(summary)
    }
}

/**
 * Persistent on/off setting. The whole row toggles; the thumb shows a check when on so state does not depend on
 * color. A disabled switch always states why and, when the cause can be resolved, offers the way to resolve it.
 */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    summary: String? = null,
    icon: ImageVector? = null,
    accent: Accent = Accent.PRIMARY,
    enabled: Boolean = true,
    reason: String? = null,
    resolveLabel: String? = null,
    resolve: (() -> Unit)? = null,
) {
    Column {
        RowFrame(
            Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).testTag("switch-$title"),
            icon, accent, enabled,
            {
                Switch(checked, null, enabled = enabled, thumbContent = if (checked) {
                    { Icon(Icons.Filled.Check, null, Modifier.size(SwitchDefaults.IconSize)) }
                } else null)
            },
        ) {
            RowTitle(title)
            if (summary != null) RowSummary(summary)
        }
        if (!enabled && reason != null) PrerequisiteNote(reason, resolveLabel, resolve, icon != null)
    }
}

/** Explains a disabled control's cause and, where possible, the action that resolves it. */
@Composable
fun PrerequisiteNote(reason: String, actionLabel: String?, action: (() -> Unit)?, indented: Boolean = true) {
    val t = LocalLabTokens.current
    val start = t.rowHorizontal + if (indented) iconSlot() + t.iconGap else 0.dp
    Column(Modifier.fillMaxWidth().padding(start = start, end = t.rowHorizontal, bottom = t.rowVertical)) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.Info, null, Modifier.size(18.dp).padding(top = 2.dp), tint = LocalLabRoles.current.info)
            Spacer(Modifier.width(6.dp))
            Text(reason, style = MaterialTheme.typography.bodySmall, color = LocalLabRoles.current.supporting)
        }
        if (actionLabel != null && action != null) LabTextButton(actionLabel, action, Icons.AutoMirrored.Filled.KeyboardArrowRight)
    }
}

/** Mutually exclusive options as radio rows: explicit selected state for every option. */
@Composable
fun RadioRows(options: List<Pair<String, String?>>, selected: String, onSelect: (String) -> Unit) {
    Column(Modifier.selectableGroup()) {
        options.forEach { (option, detail) ->
            RowFrame(Modifier.selectable(option == selected, role = Role.RadioButton) { onSelect(option) }.testTag("radio-$option"),
                null, Accent.PRIMARY, true, null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(option == selected, null)
                    Spacer(Modifier.width(12.dp))
                    Column { RowTitle(option); if (detail != null) RowSummary(detail) }
                }
            }
        }
    }
}

/**
 * Connected choice for a small set of exclusive options. Current: SegmentedButton row. Native: connected
 * ToggleButtons (Expressive button group shapes). Both expose radio semantics and 48dp targets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> SegmentedChoice(
    options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier,
    tag: String = "segment", tagKey: (T) -> String = label,
) {
    if (LocalLabComponentStyle.current == LabComponentStyle.NATIVE) {
        Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            options.forEachIndexed { i, option ->
                val on = option == selected
                ToggleButton(
                    checked = on, onCheckedChange = { onSelect(option) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { role = Role.RadioButton; this.selected = on }
                        .testTag("$tag-${tagKey(option)}"),
                    shapes = when (i) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    // The check is dropped on long labels so they are not truncated; the filled container and
                    // shape still show the selection, and semantics announce it.
                    if (on && label(option).length <= 10) { Icon(Icons.Filled.Check, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)) }
                    Text(label(option), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
        return
    }
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { i, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                modifier = Modifier.heightIn(min = 48.dp).testTag("$tag-${tagKey(option)}"),
                label = { Text(label(option), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center) },
            )
        }
    }
}

/**
 * Several independent selections (multi-select). Current: FilterChips. Native: separate (unconnected) ToggleButtons.
 * Each option keeps checkbox semantics and a 48dp target.
 */
@Composable
fun LabChoiceChips(options: List<String>, isSelected: (String) -> Boolean, onToggle: (String) -> Unit,
                   enabled: Boolean = true, tag: String = "chip") {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { option ->
            val on = isSelected(option)
            if (LocalLabComponentStyle.current == LabComponentStyle.NATIVE)
                ToggleButton(on, { onToggle(option) }, Modifier.heightIn(min = 48.dp).testTag("$tag-$option"), enabled = enabled) {
                    if (on) { Icon(Icons.Filled.Check, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)) }
                    Text(option)
                }
            else FilterChip(on, { onToggle(option) }, { Text(option) }, Modifier.heightIn(min = 48.dp).testTag("$tag-$option"), enabled = enabled,
                leadingIcon = if (on) { { Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) } } else null)
        }
    }
}

/** A titled row whose control sits beneath the text, for segmented choices inside a group. */
@Composable
fun ChoiceRow(title: String, summary: String? = null, icon: ImageVector? = null, accent: Accent = Accent.PRIMARY, control: @Composable () -> Unit) {
    val t = LocalLabTokens.current
    Column(Modifier.fillMaxWidth().padding(bottom = t.rowVertical)) {
        RowFrame(Modifier, icon, accent, true, null) { RowTitle(title); if (summary != null) RowSummary(summary) }
        Box(Modifier.padding(horizontal = t.rowHorizontal)) { control() }
    }
}

/** Read-only information. No ripple, no chevron, ordinary text color: it does not look actionable. */
@Composable
fun InfoRow(title: String, value: String, icon: ImageVector? = null, accent: Accent = Accent.NEUTRAL) {
    RowFrame(Modifier.semantics(mergeDescendants = true) {}, icon, accent, true, {
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }) { RowSummary(title) }
}

/** A row holding free-form content (buttons, status, fields) with the group's padding. */
@Composable
fun ContentRow(content: @Composable ColumnScope.() -> Unit) {
    val t = LocalLabTokens.current
    Column(Modifier.fillMaxWidth().padding(horizontal = t.rowHorizontal, vertical = t.rowVertical),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/* ---------- Buttons ---------- */

/** Most important action on a surface. At most one per area. */
@Composable
fun LabPrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
                     enabled: Boolean = true, busy: Boolean = false, busyText: String = text) {
    if (native()) Button(onClick, modifier = modifier.heightIn(min = 48.dp).testTag("primary-$text"), enabled = enabled && !busy, shapes = ButtonDefaults.shapes()) {
        ButtonContent(if (busy) busyText else text, icon, busy)
    } else Button(onClick, modifier.heightIn(min = 48.dp).testTag("primary-$text"), enabled = enabled && !busy) {
        ButtonContent(if (busy) busyText else text, icon, busy)
    }
}

/** Independent secondary action. */
@Composable
fun LabSecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
                       enabled: Boolean = true, busy: Boolean = false, busyText: String = text) {
    if (native()) OutlinedButton(onClick, modifier = modifier.heightIn(min = 48.dp).testTag("secondary-$text"), enabled = enabled && !busy, shapes = ButtonDefaults.shapes()) {
        ButtonContent(if (busy) busyText else text, icon, busy)
    } else OutlinedButton(onClick, modifier.heightIn(min = 48.dp).testTag("secondary-$text"), enabled = enabled && !busy) {
        ButtonContent(if (busy) busyText else text, icon, busy)
    }
}

/** Low-emphasis contextual action: weight, icon and spacing distinguish it from a sentence. */
@Composable
fun LabTextButton(text: String, onClick: () -> Unit, icon: ImageVector? = null, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val content: @Composable RowScope.() -> Unit = {
        Text(text, style = MaterialTheme.typography.labelLarge)
        if (icon != null) { Spacer(Modifier.width(4.dp)); Icon(icon, null, Modifier.size(18.dp)) }
    }
    if (native()) TextButton(onClick, modifier = modifier.heightIn(min = 48.dp).testTag("text-$text"), enabled = enabled, shapes = ButtonDefaults.shapes(), content = content)
    else TextButton(onClick, modifier.heightIn(min = 48.dp).testTag("text-$text"), enabled = enabled, content = content)
}

/** Destructive entry point: error color plus a warning icon and specific wording, never color alone. */
@Composable
fun LabDestructiveButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, filled: Boolean = false, enabled: Boolean = true) {
    val r = LocalLabRoles.current
    val shapes = if (native()) ButtonDefaults.shapes() else null
    if (filled) {
        val colors = ButtonDefaults.buttonColors(containerColor = r.destructive, contentColor = r.onDestructive)
        val m = modifier.heightIn(min = 48.dp).testTag("destructive-$text")
        if (shapes != null) Button(onClick, modifier = m, enabled = enabled, shapes = shapes, colors = colors) { ButtonContent(text, Icons.Outlined.DeleteForever, false) }
        else Button(onClick, m, enabled = enabled, colors = colors) { ButtonContent(text, Icons.Outlined.DeleteForever, false) }
    } else {
        val border = BorderStroke(1.dp, if (enabled) r.destructive else MaterialTheme.colorScheme.outlineVariant)
        val colors = ButtonDefaults.outlinedButtonColors(contentColor = r.destructive)
        val m = modifier.heightIn(min = 48.dp).testTag("destructive-$text")
        if (shapes != null) OutlinedButton(onClick, modifier = m, enabled = enabled, shapes = shapes, colors = colors, border = border) { ButtonContent(text, Icons.Outlined.WarningAmber, false) }
        else OutlinedButton(onClick, m, enabled = enabled, colors = colors, border = border) { ButtonContent(text, Icons.Outlined.WarningAmber, false) }
    }
}

@Composable
internal fun native() = LocalLabComponentStyle.current == LabComponentStyle.NATIVE

@Composable
private fun ButtonContent(text: String, icon: ImageVector?, busy: Boolean) {
    if (busy) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
    else if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
    Text(text)
}

/** Compact recognizable action with a content description and a full 48dp target. */
@Composable
fun LabIconButton(icon: ImageVector, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    if (native()) IconButton(onClick, modifier = Modifier.testTag("icon-$description"), enabled = enabled, shapes = IconButtonDefaults.shapes()) { Icon(icon, description) }
    else IconButton(onClick, Modifier.testTag("icon-$description"), enabled = enabled) { Icon(icon, description) }
}

/** Prose with an inline document link: underlined and announced as a link. */
@Composable
fun LinkText(before: String, link: String, after: String, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    val text = buildAnnotatedString {
        append(before)
        withLink(LinkAnnotation.Clickable(link, TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline,
            fontWeight = FontWeight.Medium))) { onClick() }) { append(link) }
        append(after)
    }
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

/* ---------- Status ---------- */

enum class StatusKind { SUCCESS, INFO, WARNING, ERROR, PAUSED, PENDING }

@Composable
private fun statusColors(kind: StatusKind): Triple<Color, Color, ImageVector> {
    val r = LocalLabRoles.current
    return when (kind) {
        StatusKind.SUCCESS -> Triple(r.successContainer, r.onSuccessContainer, Icons.Outlined.CheckCircle)
        StatusKind.INFO -> Triple(r.infoContainer, r.onInfoContainer, Icons.Outlined.Info)
        StatusKind.WARNING -> Triple(r.warningContainer, r.onWarningContainer, Icons.Outlined.WarningAmber)
        StatusKind.ERROR -> Triple(r.destructiveContainer, r.onDestructiveContainer, Icons.Outlined.ErrorOutline)
        StatusKind.PAUSED -> Triple(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, Icons.Outlined.PauseCircle)
        StatusKind.PENDING -> Triple(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, Icons.Outlined.Schedule)
    }
}

/** Stable status label: icon + words, not a control (no ripple, no button role). */
@Composable
fun StatusChip(kind: StatusKind, label: String, busy: Boolean = false) {
    val (bg, fg, icon) = statusColors(kind)
    Surface(shape = CircleShape, color = bg, contentColor = fg, modifier = Modifier.semantics(mergeDescendants = true) {}) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            if (busy) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = fg)
            else Icon(icon, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Banner for information, warnings and errors, with an optional action. */
@Composable
fun StatusBanner(kind: StatusKind, title: String, body: String? = null, actionLabel: String? = null, action: (() -> Unit)? = null) {
    val (bg, fg, icon) = statusColors(kind)
    Surface(shape = RoundedCornerShape(16.dp), color = bg, contentColor = fg, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, null, Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium)
                if (actionLabel != null && action != null)
                    TextButton(action, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = fg)) {
                        Text(actionLabel, style = MaterialTheme.typography.labelLarge, textDecoration = TextDecoration.None)
                        Spacer(Modifier.width(4.dp)); Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp))
                    }
            }
        }
    }
}

/** Determinate progress with a text count; indeterminate when [total] is null. */
@Composable
fun LabProgress(label: String, done: Int? = null, total: Int? = null) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        val determinate = done != null && total != null && total > 0
        if (native()) {
            if (determinate) LinearWavyProgressIndicator({ done!!.toFloat() / total!! }, Modifier.fillMaxWidth().testTag("progress-native"))
            else LinearWavyProgressIndicator(Modifier.fillMaxWidth().testTag("progress-native"))
        } else if (determinate) LinearProgressIndicator({ done!!.toFloat() / total!! }, Modifier.fillMaxWidth().testTag("progress-current"))
        else LinearProgressIndicator(Modifier.fillMaxWidth().testTag("progress-current"))
    }
}

/* ---------- Text field ---------- */

/**
 * Field with label, helper or error text, busy and disabled states. Current: outlined field with the lab's 16dp corners.
 * Native: Material's filled text field with its default shape. [onCommit] runs on IME Done and when focus leaves.
 * Inside an editor whose layout is being edited, fields are inert (same rule as the real editors).
 */
@Composable
fun LabTextField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    helper: String? = null,
    error: String? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    lines: Int = 1,
    onCommit: (() -> Unit)? = null,
    tag: String = "field-$label",
    modifier: Modifier = Modifier,
) {
    val interactive = enabled && app.pumping.ui.LocalEditorInteraction.current
    val commit by rememberUpdatedState(onCommit)
    var hadFocus by remember { mutableStateOf(false) }
    val m = modifier.fillMaxWidth().testTag(tag).onFocusChanged {
        if (hadFocus && !it.isFocused && interactive) commit?.invoke()
        hadFocus = it.isFocused
    }
    val trailing: (@Composable () -> Unit)? = when {
        busy -> { { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) } }
        error != null -> { { Icon(Icons.Outlined.ErrorOutline, "Error") } }
        else -> null
    }
    val supporting: (@Composable () -> Unit)? = (error ?: helper)?.let { t -> { Text(t) } }
    val options = KeyboardOptions(keyboardType = keyboard, imeAction = if (onCommit != null) ImeAction.Done else ImeAction.Default)
    val actions = if (onCommit != null) KeyboardActions(onDone = { commit?.invoke() }) else KeyboardActions.Default
    if (native()) TextField(value, onChange, m, label = { Text(label) }, enabled = interactive, singleLine = lines == 1, minLines = lines,
        isError = error != null, keyboardOptions = options, keyboardActions = actions, trailingIcon = trailing, supportingText = supporting)
    else OutlinedTextField(value, onChange, m, label = { Text(label) }, enabled = interactive, singleLine = lines == 1, minLines = lines,
        isError = error != null, shape = RoundedCornerShape(16.dp), keyboardOptions = options, keyboardActions = actions,
        trailingIcon = trailing, supportingText = supporting)
}

/* ---------- Dialogs ---------- */

enum class ActionKind { PRIMARY, SECONDARY, TEXT, DESTRUCTIVE }

data class DialogAction(val label: String, val kind: ActionKind, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * Decision dialog. The body scrolls; actions stay visible. Two short actions sit side by side when they fit;
 * otherwise, and always for three actions, they stack as full-width buttons with 8dp spacing (no large padding).
 */
@Composable
fun LabDialog(
    title: String,
    onDismiss: () -> Unit,
    actions: List<DialogAction>,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    tag: String = "lab-dialog",
    body: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(16.dp).testTag(tag),
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 6.dp,
        ) {
            // On short windows (landscape phones) the whole dialog scrolls so the body is never squeezed out by
            // stacked actions; otherwise only the body scrolls and the actions stay visible.
            BoxWithConstraints {
                val short = maxHeight < 480.dp
                val outer = rememberScrollState()
                val scroll = rememberScrollState()
                Column(Modifier.then(if (short) Modifier.verticalScroll(outer) else Modifier).padding(top = 20.dp, bottom = 16.dp)) {
                    Column((if (short) Modifier else Modifier.weight(1f, fill = false).verticalScroll(scroll)).padding(horizontal = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (icon != null) Icon(icon, null, Modifier.align(Alignment.CenterHorizontally).size(28.dp),
                            tint = iconTint ?: MaterialTheme.colorScheme.primary)
                        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                        body()
                    }
                    // A divider marks a body that continues below the fold, so no choice is hidden unnoticed.
                    val more = if (short) outer.canScrollForward else scroll.canScrollForward
                    if (more && !short) HorizontalDivider(Modifier.padding(top = 8.dp).testTag("$tag-more"),
                        color = LocalLabRoles.current.divider)
                    Spacer(Modifier.height(if (more && !short) 8.dp else 16.dp))
                    DialogActions(actions)
                }
            }
        }
    }
}

@Composable
private fun DialogActions(actions: List<DialogAction>) {
    BoxWithConstraints(Modifier.padding(horizontal = 24.dp)) {
        val scale = LocalDensity.current.fontScale
        val side = actions.size <= 2 && maxWidth.value / scale >= 300f && actions.all { it.label.length <= 16 }
        if (side) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            actions.forEach { DialogButton(it, Modifier) }
        } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            actions.forEach { DialogButton(it, Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun DialogButton(a: DialogAction, modifier: Modifier) {
    when (a.kind) {
        ActionKind.PRIMARY -> LabPrimaryButton(a.label, a.onClick, modifier, enabled = a.enabled)
        ActionKind.SECONDARY -> LabSecondaryButton(a.label, a.onClick, modifier, enabled = a.enabled)
        ActionKind.TEXT -> TextButton(a.onClick, modifier.heightIn(min = 48.dp).testTag("text-${a.label}"), enabled = a.enabled) {
            Text(a.label, style = MaterialTheme.typography.labelLarge)
        }
        ActionKind.DESTRUCTIVE -> LabDestructiveButton(a.label, a.onClick, modifier, filled = true, enabled = a.enabled)
    }
}

/** Independent, initially unchecked acknowledgment. The whole row is the target. */
@Composable
fun AckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit, tag: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
            .toggleable(checked, role = Role.Checkbox, onValueChange = onChange).testTag(tag).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, null)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
