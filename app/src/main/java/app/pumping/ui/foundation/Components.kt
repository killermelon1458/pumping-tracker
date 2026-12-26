package app.pumping.ui.foundation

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

/**
 * Page with a Back control, title, optional subtitle and trailing marker. Content scrolls inside an [AdaptivePane],
 * so readable width is capped on wide windows. [trailing] (for example a status or "Demo" marker) moves under the
 * title at large font scales so long titles are never broken mid-word.
 */
@Composable
fun AppPage(
    title: String,
    scroll: androidx.compose.foundation.ScrollState,
    onBack: (() -> Unit)?,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    backTag: String = "page-back",
    insets: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val t = LocalAppTokens.current
    val largeText = LocalDensity.current.fontScale >= 1.3f
    // The page paints its own background, so it also supplies the matching content color: a host without a
    // Surface (a standalone activity such as Synchronization) would otherwise draw titles and icons black (PT-0038).
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(if (insets) Modifier.systemBarsPadding() else Modifier)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onBack, Modifier.testTag(backTag)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            else Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(end = if (largeText || trailing == null) 12.dp else 0.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = LocalAppRoles.current.supporting)
                if (largeText && trailing != null) Box(Modifier.padding(top = 4.dp)) { trailing() }
            }
            if (!largeText && trailing != null) Box(Modifier.padding(end = 12.dp)) { trailing() }
        }
        Box(Modifier.fillMaxSize().verticalScroll(scroll), contentAlignment = Alignment.TopCenter) {
            AdaptivePane {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = t.page).padding(bottom = 32.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(t.groupGap),
                    content = content,
                )
            }
        }
    }
    }
}

/* ---------- Groups ---------- */

enum class Accent { PRIMARY, ALT, SUCCESS, WARNING, INFO, NEUTRAL, DESTRUCTIVE }

@Composable
fun accentColor(accent: Accent): Color {
    val r = LocalAppRoles.current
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

class GroupScope {
    internal val rows = mutableListOf<Pair<Boolean, @Composable () -> Unit>>()
    /** [leading] says whether the row has a leading icon, so dividers can start at the text. */
    fun row(leading: Boolean = true, content: @Composable () -> Unit) { rows += leading to content }
}

/**
 * A settings section. The same rows render as one continuous surface with inset dividers (A, C) or as
 * separate segments with small gaps and connected outer corners (B).
 */
@Composable
fun AppGroup(
    heading: String? = null,
    modifier: Modifier = Modifier,
    headingColor: Color? = null,
    footer: String? = null,
    content: GroupScope.() -> Unit,
) {
    val style = LocalGroupTreatment.current
    val t = LocalAppTokens.current
    val r = LocalAppRoles.current
    val scope = GroupScope().apply(content)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (heading != null) Text(
            heading,
            Modifier.padding(start = t.rowHorizontal, top = 2.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = headingColor ?: r.heading,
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
            val shape = RoundedCornerShape(if (style.card) t.outerCorner else 0.dp)
            Surface(shape = shape, color = if (style.card) r.group else Color.Transparent, modifier = Modifier.fillMaxWidth().clip(shape)) {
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
private fun iconSlot() = LocalAppTokens.current.iconBox

/** The color an icon of [accent] gets under the current icon style. Warning and destructive keep their meaning color. */
@Composable
fun iconTint(accent: Accent): Color =
    if (LocalIconStyle.current == IconStyle.COLORFUL || accent == Accent.WARNING || accent == Accent.DESTRUCTIVE) accentColor(accent)
    else MaterialTheme.colorScheme.onSurfaceVariant

/** Leading icon in a circular container. Same geometry in every group and icon style; only the tint follows [IconStyle]. */
@Composable
fun LeadingIcon(icon: ImageVector, accent: Accent) {
    val color = iconTint(accent)
    Box(Modifier.size(LocalAppTokens.current.iconBox).background(color.copy(alpha = if (LocalAppRoles.current.dark) 0.2f else 0.14f), CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(22.dp), tint = color)
    }
}

/**
 * Separated section for consequential actions: a warning icon and "Danger zone" heading in the destructive color, set
 * apart by spacing, so the meaning never depends on color alone. Each action inside still needs its own confirmation.
 */
@Composable
fun DangerZone(content: GroupScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
            Icon(Icons.Outlined.WarningAmber, null, tint = LocalAppRoles.current.destructive, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text("Danger zone", style = MaterialTheme.typography.titleSmall, color = LocalAppRoles.current.destructive,
                modifier = Modifier.semantics { heading() }.testTag("danger-zone"))
        }
        AppGroup(content = content)
    }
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
    val t = LocalAppTokens.current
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
    Text(summary, style = MaterialTheme.typography.bodyMedium, color = LocalAppRoles.current.supporting)

/** Opens another page. Chevron, ripple and the "Open" action label make the navigation explicit. */
@Composable
fun NavRow(
    title: String,
    summary: String? = null,
    icon: ImageVector? = null,
    accent: Accent = Accent.PRIMARY,
    value: String? = null,
    tag: String = "nav-$title",
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    // [selected]: the page currently shown beside a list (two-pane layouts); marked by a tint and by semantics.
    val mark = if (selected) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)).semantics { this.selected = true } else Modifier
    RowFrame(mark.clickable(role = Role.Button, onClickLabel = "Open", onClick = onClick).testTag(tag), icon, accent, true, {
        if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = LocalAppRoles.current.accentText)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = LocalAppRoles.current.supporting)
    }) {
        RowTitle(title)
        if (summary != null) RowSummary(summary)
    }
}

/** An action on a managed item ([ItemRow]): a text button with a stable tag and an optional spoken description. */
data class RowAction(val label: String, val tag: String, val description: String? = null, val onClick: () -> Unit)

/**
 * A managed item (a pump, a formula): its name and summary open it; its actions (Edit, Archive…) sit on the right when
 * the row has room at the current text size, otherwise beneath the name. Compact: no card per item.
 */
@Composable
fun ItemRow(
    title: String,
    summary: String?,
    icon: ImageVector?,
    accent: Accent = Accent.PRIMARY,
    tag: String,
    actions: List<RowAction>,
    clickLabel: String = "Edit",
    onClick: () -> Unit,
) {
    val t = LocalAppTokens.current
    val font = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val buttons: @Composable () -> Unit = {
        actions.forEach { a ->
            TextButton(a.onClick, modifier = Modifier.heightIn(min = 48.dp).testTag(a.tag)
                .then(if (a.description != null) Modifier.semantics { contentDescription = a.description } else Modifier),
                shapes = ButtonDefaults.shapes(), colors = ButtonDefaults.textButtonColors(contentColor = LocalAppRoles.current.accentText)) {
                Text(a.label, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    val main: @Composable (Modifier) -> Unit = { m ->
        Box(m) {
            RowFrame(Modifier.clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick).testTag(tag), icon, accent, true, null) {
                RowTitle(title)
                if (summary != null) RowSummary(summary)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Side by side needs room for the name plus the buttons at this text size; otherwise the actions stack.
        if (maxWidth >= 300.dp * font + 80.dp * (actions.size - 2).coerceAtLeast(0)) {
            Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                main(Modifier.weight(1f)); buttons()
            }
        } else Column(Modifier.fillMaxWidth()) {
            main(Modifier.fillMaxWidth())
            FlowRow(Modifier.fillMaxWidth().padding(start = t.rowHorizontal + if (icon != null) t.iconBox + t.iconGap - 12.dp else 0.dp,
                end = 8.dp, bottom = 4.dp)) { buttons() }
        }
    }
}

/** The whole row adds a new item ("Add new pump"): a plus icon and accent title, never a small corner button. */
@Composable
fun AddRow(title: String, summary: String? = null, tag: String, onClick: () -> Unit) {
    RowFrame(Modifier.clickable(role = Role.Button, onClick = onClick).testTag(tag), Icons.Outlined.Add, Accent.PRIMARY, true, null) {
        RowTitle(title, LocalAppRoles.current.accentText)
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
    /** Accessibility label replacing the read-out title, for screens whose existing contract names the switch. */
    description: String? = null,
) {
    Column {
        RowFrame(
            Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).testTag("switch-$title")
                .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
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
    val t = LocalAppTokens.current
    val start = t.rowHorizontal + if (indented) iconSlot() + t.iconGap else 0.dp
    Column(Modifier.fillMaxWidth().padding(start = start, end = t.rowHorizontal, bottom = t.rowVertical)) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.Info, null, Modifier.size(18.dp).padding(top = 2.dp), tint = LocalAppRoles.current.info)
            Spacer(Modifier.width(6.dp))
            Text(reason, style = MaterialTheme.typography.bodySmall, color = LocalAppRoles.current.supporting)
        }
        if (actionLabel != null && action != null) AppTextButton(actionLabel, action, Icons.AutoMirrored.Filled.KeyboardArrowRight)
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

/** A titled row whose control sits beneath the text, for segmented choices inside a group. */
@Composable
fun ChoiceRow(title: String, summary: String? = null, icon: ImageVector? = null, accent: Accent = Accent.PRIMARY, control: @Composable () -> Unit) {
    val t = LocalAppTokens.current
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

/** Read-only fact with its explanation beneath: "7 pumps", "1 new · 6 already here". Announced as one item. */
@Composable
fun FactRow(title: String, summary: String? = null, icon: ImageVector? = null, accent: Accent = Accent.NEUTRAL, tag: String = "fact-$title") {
    RowFrame(Modifier.semantics(mergeDescendants = true) {}.testTag(tag), icon, accent, true, null) { RowTitle(title); if (summary != null) RowSummary(summary) }
}

/** A row holding free-form content (buttons, status, fields) with the group's padding. */
@Composable
fun ContentRow(content: @Composable ColumnScope.() -> Unit) {
    val t = LocalAppTokens.current
    Column(Modifier.fillMaxWidth().padding(horizontal = t.rowHorizontal, vertical = t.rowVertical),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/* ---------- Buttons ---------- */

/** Most important action on a surface. At most one per area. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
                     enabled: Boolean = true, busy: Boolean = false, busyText: String = text) {
    Button(onClick, modifier = modifier.heightIn(min = 48.dp).testTag("primary-$text"), enabled = enabled && !busy, shapes = ButtonDefaults.shapes()) {
        ButtonContent(if (busy) busyText else text, icon, busy)
    }
}

/** Independent secondary action. */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
                       enabled: Boolean = true, busy: Boolean = false, busyText: String = text) {
    OutlinedButton(onClick, modifier = modifier.heightIn(min = 48.dp).testTag("secondary-$text"), enabled = enabled && !busy, shapes = ButtonDefaults.shapes()) {
        ButtonContent(if (busy) busyText else text, icon, busy)
    }
}

/** Low-emphasis contextual action: weight, icon and spacing distinguish it from a sentence. */
@Composable
fun AppTextButton(text: String, onClick: () -> Unit, icon: ImageVector? = null, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val content: @Composable RowScope.() -> Unit = {
        Text(text, style = MaterialTheme.typography.labelLarge)
        if (icon != null) { Spacer(Modifier.width(4.dp)); Icon(icon, null, Modifier.size(18.dp)) }
    }
    TextButton(onClick, modifier = modifier.heightIn(min = 48.dp).testTag("text-$text"), enabled = enabled, shapes = ButtonDefaults.shapes(),
        colors = ButtonDefaults.textButtonColors(contentColor = LocalAppRoles.current.accentText), content = content)
}

/** Destructive entry point: error color plus a warning icon and specific wording, never color alone. */
@Composable
fun DestructiveButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, filled: Boolean = false, enabled: Boolean = true) {
    val r = LocalAppRoles.current
    val shapes = ButtonDefaults.shapes()
    if (filled) {
        val colors = ButtonDefaults.buttonColors(containerColor = r.destructive, contentColor = r.onDestructive)
        val m = modifier.heightIn(min = 48.dp).testTag("destructive-$text")
        Button(onClick, modifier = m, enabled = enabled, shapes = shapes, colors = colors) { ButtonContent(text, Icons.Outlined.DeleteForever, false) }
    } else {
        val border = BorderStroke(1.dp, if (enabled) r.destructive else MaterialTheme.colorScheme.outlineVariant)
        val colors = ButtonDefaults.outlinedButtonColors(contentColor = r.destructive)
        val m = modifier.heightIn(min = 48.dp).testTag("destructive-$text")
        OutlinedButton(onClick, modifier = m, enabled = enabled, shapes = shapes, colors = colors, border = border) { ButtonContent(text, Icons.Outlined.WarningAmber, false) }
    }
}

@Composable
private fun ButtonContent(text: String, icon: ImageVector?, busy: Boolean) {
    if (busy) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
    else if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
    Text(text)
}

/** Compact recognizable action with a content description and a full 48dp target. */
@Composable
fun AppIconButton(icon: ImageVector, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick, modifier = Modifier.testTag("icon-$description"), enabled = enabled, shapes = IconButtonDefaults.shapes()) { Icon(icon, description) }
}

/** Prose with an inline document link: underlined and announced as a link. */
@Composable
fun LinkText(before: String, link: String, after: String, onClick: () -> Unit) {
    val color = LocalAppRoles.current.accentText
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
    val r = LocalAppRoles.current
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
fun AppProgress(label: String, done: Int? = null, total: Int? = null) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        val determinate = done != null && total != null && total > 0
        if (determinate) LinearWavyProgressIndicator({ done!!.toFloat() / total!! }, Modifier.fillMaxWidth().testTag("progress"))
        else LinearWavyProgressIndicator(Modifier.fillMaxWidth().testTag("progress"))
    }
}

/* ---------- Text field ---------- */

/**
 * Native filled text field with label, helper or error text, busy and disabled states. [onCommit] runs on IME Done and
 * when focus leaves. Numeric keyboards come from [keyboard]. Inside an editor whose layout is being edited, fields are
 * inert (same rule as the real editors).
 */
@Composable
fun AppTextField(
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
    TextField(value, onChange, m, label = { Text(label) }, enabled = interactive, singleLine = lines == 1, minLines = lines,
        isError = error != null, keyboardOptions = options, keyboardActions = actions, trailingIcon = trailing, supportingText = supporting)
}

/* ---------- Dialogs ---------- */

enum class ActionKind { PRIMARY, SECONDARY, TEXT, DESTRUCTIVE }

data class DialogAction(val label: String, val kind: ActionKind, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * Decision dialog. The body scrolls; actions stay visible. Two short actions sit side by side when they fit;
 * otherwise, and always for three actions, they stack as full-width buttons with 8dp spacing (no large padding).
 */
@Composable
fun AppDialog(
    title: String,
    onDismiss: () -> Unit,
    actions: List<DialogAction>,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    tag: String = "app-dialog",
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
                        color = LocalAppRoles.current.divider)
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
        ActionKind.PRIMARY -> PrimaryButton(a.label, a.onClick, modifier, enabled = a.enabled)
        ActionKind.SECONDARY -> SecondaryButton(a.label, a.onClick, modifier, enabled = a.enabled)
        ActionKind.TEXT -> AppTextButton(a.label, a.onClick, enabled = a.enabled, modifier = modifier)
        ActionKind.DESTRUCTIVE -> DestructiveButton(a.label, a.onClick, modifier, filled = true, enabled = a.enabled)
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
