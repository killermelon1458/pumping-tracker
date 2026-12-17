package app.pumping.ui.foundation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Adaptive layout policy (docs/gui/GUI_STANDARD.md, goal 2). Decisions come from the space the window actually has
 * (measured constraints inside system bars and the keyboard), never from the device model.
 */

enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

@Immutable
data class WindowSpace(val width: Dp, val height: Dp) {
    val widthClass = when { width < 600.dp -> WidthClass.COMPACT; width < 840.dp -> WidthClass.MEDIUM; else -> WidthClass.EXPANDED }
    /** Short windows (landscape phones, split screen): compact chrome, scroll whole pages. */
    val short = height < 480.dp
    /** Enough room for list and detail side by side with readable widths in both panes. */
    val twoPane = width >= TwoPaneMinWidth
}

val TwoPaneMinWidth = 700.dp

val LocalWindowSpace = compositionLocalOf<WindowSpace?> { null }

/** Measures the space this content actually receives and provides it as [LocalWindowSpace]. Used by the shell root. */
@Composable
fun ProvideWindowSpace(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier) {
        CompositionLocalProvider(LocalWindowSpace provides WindowSpace(maxWidth, maxHeight), content = content)
    }
}

/** The measured window space, or the configuration's screen size outside a shell (previews, tests). */
@Composable
fun rememberWindowSpace(): WindowSpace = LocalWindowSpace.current
    ?: LocalConfiguration.current.let { WindowSpace(it.screenWidthDp.dp, it.screenHeightDp.dp) }

/** Caps readable content width and centers it, so small controls are never stretched edge to edge on wide windows. */
@Composable
fun AdaptivePane(maxWidth: Dp = 640.dp, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = maxWidth).fillMaxWidth(), content = content)
    }
}

/**
 * List/detail. With room for two panes (measured width ≥ [TwoPaneMinWidth]) both are shown, the list at a readable
 * fixed share; otherwise one pane at a time: the detail when [showDetail], else the list. The caller owns selection
 * state, so resizing or rotating keeps the same selection and Back behavior (Back closes the detail first on phones).
 */
@Composable
fun ListDetail(
    showDetail: Boolean,
    list: @Composable (twoPane: Boolean) -> Unit,
    detail: @Composable (twoPane: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val width = maxWidth
        val twoPane = width >= TwoPaneMinWidth
        if (twoPane) Row(Modifier.fillMaxSize().testTag("list-detail-two-pane")) {
            Box(Modifier.width((width * 0.38f).coerceIn(300.dp, 400.dp)).fillMaxHeight().testTag("list-pane")) { list(true) }
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.weight(1f).fillMaxHeight().testTag("detail-pane")) { detail(true) }
        } else Box(Modifier.fillMaxSize().testTag("list-detail-single-pane")) { if (showDetail) detail(false) else list(false) }
    }
}
