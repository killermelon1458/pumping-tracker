package app.pumping.ui.lab

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.pumping.BuildConfig

/*
 * Candidate semantic theme for Pumping and future tracker products (design laboratory, not yet a standard).
 *
 * Components read colors only through MaterialTheme.colorScheme and LocalLabRoles, and sizes only through
 * LocalLabTokens. A product chooses its palette once (LabProductTheme.DEFAULT, set at build time); nothing in a
 * component names pink or blue.
 */

enum class LabPalette(val label: String) { PINK("Pink"), BLUE("Blue"), TEAL("Teal") }

enum class LabMode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

/**
 * Group layout candidates. The enum names are the stable internal IDs (also A/B/C in earlier reports); the labels
 * are provisional neutral product names. Design provenance is recorded only in docs/gui/DESIGN_LAB.md.
 */
enum class LabLayout(val short: String, val label: String, val summary: String) {
    CONTINUOUS("A", "Flow", "One continuous rounded group per section, with inset dividers"),
    SEGMENTED("B", "Mosaic", "Separate rows with small gaps and connected outer corners"),
    HYBRID("C", "Harmony", "Continuous groups with circular category icons and colored headings"),
}

/**
 * Lab-wide component implementation (design tooling only). CURRENT keeps the 1.6.30-gui lab components; NATIVE uses
 * maintained Material 3 Expressive components through the same wrappers. Material 3 1.5.0 is used in both.
 */
enum class LabComponentStyle(val label: String, val summary: String) {
    CURRENT("Current", "The lab's existing components (1.6.30-gui)"),
    NATIVE("Native Expressive", "Material 3 Expressive components through the same wrappers"),
}

/** Light-mode surface treatment. Independent of palette, layout, density and component style; dark mode is unchanged. */
enum class LabLightSurface(val label: String, val summary: String) {
    STANDARD("Standard", "The existing light theme: near-white surfaces"),
    LINEN("Linen", "Warm ivory and linen surfaces"),
    MIST("Mist", "Soft neutral gray surfaces"),
    PAPER("Paper", "Muted paper lightly tinted by the accent color"),
}

enum class LabDensity(val label: String) { COMFORTABLE("Comfortable"), COMPACT("Compact") }

/** Build-time product palette: one source of truth, from the Gradle property `pumpingGuiPalette`. */
object LabProductTheme {
    val DEFAULT: LabPalette = LabPalette.entries.firstOrNull { it.name.equals(BuildConfig.LAB_PRODUCT_PALETTE, true) }
        ?: LabPalette.PINK
}

/** Roles Material's scheme does not name. Status roles stay fixed across palettes so meaning never changes. */
@Immutable
data class LabRoles(
    val group: Color,
    val divider: Color,
    val heading: Color,
    val supporting: Color,
    val iconContainer: Color,
    val accentAlt: Color,
    val success: Color, val successContainer: Color, val onSuccessContainer: Color,
    val warning: Color, val warningContainer: Color, val onWarningContainer: Color,
    val info: Color, val infoContainer: Color, val onInfoContainer: Color,
    val destructive: Color, val onDestructive: Color, val destructiveContainer: Color, val onDestructiveContainer: Color,
    val dark: Boolean,
)

/** Dimension tokens. Touch targets never drop below 48dp, in either density. */
@Immutable
data class LabTokens(
    val page: Dp,
    val groupGap: Dp,
    val segmentGap: Dp,
    val outerCorner: Dp,
    val innerCorner: Dp,
    val rowMinHeight: Dp,
    val rowVertical: Dp,
    val rowHorizontal: Dp,
    val iconBox: Dp,
    val iconGap: Dp,
)

fun labTokens(density: LabDensity) = when (density) {
    LabDensity.COMFORTABLE -> LabTokens(16.dp, 20.dp, 3.dp, 24.dp, 6.dp, 64.dp, 14.dp, 16.dp, 40.dp, 14.dp)
    LabDensity.COMPACT -> LabTokens(12.dp, 14.dp, 2.dp, 20.dp, 5.dp, 52.dp, 8.dp, 14.dp, 34.dp, 12.dp)
}

/** Style choices that differ by layout family. Content, state and components are shared. */
@Immutable
data class LabStyle(
    val layout: LabLayout,
    val segmented: Boolean,
    val circularIcons: Boolean,
    val coloredHeadings: Boolean,
    val dividers: Boolean,
)

fun labStyle(layout: LabLayout) = when (layout) {
    LabLayout.CONTINUOUS -> LabStyle(layout, segmented = false, circularIcons = false, coloredHeadings = false, dividers = true)
    LabLayout.SEGMENTED -> LabStyle(layout, segmented = true, circularIcons = true, coloredHeadings = true, dividers = false)
    LabLayout.HYBRID -> LabStyle(layout, segmented = false, circularIcons = true, coloredHeadings = true, dividers = true)
}

val LocalLabRoles = staticCompositionLocalOf<LabRoles> { error("LabTheme missing") }
val LocalLabTokens = staticCompositionLocalOf { labTokens(LabDensity.COMFORTABLE) }
val LocalLabStyle = staticCompositionLocalOf { labStyle(LabLayout.HYBRID) }
val LocalLabComponentStyle = staticCompositionLocalOf { LabComponentStyle.CURRENT }

/** Light surface tokens: page background, group/card surface, card variant, divider, text and supporting text. */
@Immutable
data class LabSurfaceTokens(
    val background: Color, val group: Color, val variant: Color, val divider: Color,
    val onSurface: Color, val supporting: Color, val outline: Color, val outlineVariant: Color, val neutralContainer: Color,
)

private fun mix(a: Color, b: Color, t: Float) = Color(
    red = a.red + (b.red - a.red) * t, green = a.green + (b.green - a.green) * t, blue = a.blue + (b.blue - a.blue) * t)

fun labLightSurface(palette: LabPalette, light: LabLightSurface): LabSurfaceTokens {
    val s = seed(palette)
    return when (light) {
        LabLightSurface.STANDARD -> LabSurfaceTokens(s.lightBackground, Color.White, s.lightVariant, Color(0xFFE3D7DD),
            Color(0xFF1F1A1D), Color(0xFF4F4449), Color(0xFF7F7379), Color(0xFFD2C2C9), Color(0xFFE6E1E6))
        LabLightSurface.LINEN -> LabSurfaceTokens(Color(0xFFF3EEE5), Color(0xFFFBF8F2), Color(0xFFE9E2D5), Color(0xFFDCD3C3),
            Color(0xFF2B2620), Color(0xFF5A5145), Color(0xFF857A6B), Color(0xFFD3C9B8), Color(0xFFE7DFD1))
        LabLightSurface.MIST -> LabSurfaceTokens(Color(0xFFE9EBEE), Color(0xFFF6F7F8), Color(0xFFDFE2E6), Color(0xFFD2D6DB),
            Color(0xFF1E2124), Color(0xFF4A4F55), Color(0xFF767B82), Color(0xFFC8CDD3), Color(0xFFDCDFE4))
        LabLightSurface.PAPER -> LabSurfaceTokens(mix(Color(0xFFEFEBE4), s.lightContainer, 0.22f), mix(Color(0xFFF8F6F1), s.lightContainer, 0.10f),
            mix(Color(0xFFE5E0D7), s.lightContainer, 0.25f), mix(Color(0xFFD6CFC4), s.lightContainer, 0.20f),
            Color(0xFF29242A), Color(0xFF544B52), Color(0xFF80767D), mix(Color(0xFFD2CAC2), s.lightContainer, 0.2f),
            mix(Color(0xFFE5E0D7), s.lightContainer, 0.30f))
    }
}

private data class Seed(
    val lightPrimary: Color, val lightContainer: Color, val lightOnContainer: Color, val lightBackground: Color, val lightVariant: Color,
    val darkPrimary: Color, val darkOnPrimary: Color, val darkContainer: Color, val darkOnContainer: Color,
    val lightAlt: Color, val darkAlt: Color,
)

private fun seed(palette: LabPalette) = when (palette) {
    // Existing Pumping colors: dark pink EA63A6 and light 9F2864, Stash blue as the alternate accent.
    LabPalette.PINK -> Seed(Color(0xFF9F2864), Color(0xFFFFD8E8), Color(0xFF3E0021), Color(0xFFFFF8FA), Color(0xFFF1E6EC),
        Color(0xFFEA63A6), Color(0xFF3E0021), Color(0xFF7E1550), Color(0xFFFFD8E8), Color(0xFF12688F), Color(0xFF5EB9EB))
    LabPalette.BLUE -> Seed(Color(0xFF0B5FA5), Color(0xFFD3E4FF), Color(0xFF001C38), Color(0xFFF8F9FF), Color(0xFFE2E8F2),
        Color(0xFF9FCAFF), Color(0xFF003259), Color(0xFF00497F), Color(0xFFD3E4FF), Color(0xFF7A4F96), Color(0xFFDDB8F6))
    LabPalette.TEAL -> Seed(Color(0xFF006B5D), Color(0xFF9EF2DF), Color(0xFF00201B), Color(0xFFF4FBF8), Color(0xFFDDEAE5),
        Color(0xFF52DBC1), Color(0xFF00382F), Color(0xFF005045), Color(0xFF9EF2DF), Color(0xFF8A4B66), Color(0xFFFFB0CE))
}

fun labColorScheme(palette: LabPalette, dark: Boolean, light: LabLightSurface = LabLightSurface.STANDARD): ColorScheme {
    val s = seed(palette)
    val l = labLightSurface(palette, light)
    return if (dark) darkColorScheme(
        primary = s.darkPrimary, onPrimary = s.darkOnPrimary,
        primaryContainer = s.darkContainer, onPrimaryContainer = s.darkOnContainer,
        secondary = s.darkAlt, secondaryContainer = Color(0xFF3A3A3E), onSecondaryContainer = Color(0xFFE5E1E6),
        background = Color(0xFF1A1A1A), onBackground = Color(0xFFE5DFE1),
        surface = Color(0xFF1A1A1A), onSurface = Color(0xFFE5DFE1),
        surfaceVariant = Color(0xFF2D2D2D), onSurfaceVariant = Color(0xFFC3BFC2),
        outline = Color(0xFF8E8A8D), outlineVariant = Color(0xFF45434A),
        error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    ) else lightColorScheme(
        primary = s.lightPrimary, onPrimary = Color.White,
        primaryContainer = s.lightContainer, onPrimaryContainer = s.lightOnContainer,
        secondary = s.lightAlt, secondaryContainer = l.neutralContainer, onSecondaryContainer = Color(0xFF1D1B20),
        background = l.background, onBackground = l.onSurface,
        surface = l.background, onSurface = l.onSurface,
        surfaceVariant = l.variant, onSurfaceVariant = l.supporting,
        outline = l.outline, outlineVariant = l.outlineVariant,
        surfaceContainerLowest = l.group, surfaceContainerLow = l.group, surfaceContainer = l.variant,
        surfaceContainerHigh = l.variant, surfaceContainerHighest = l.variant,
        error = Color(0xFFBA1A1A), onError = Color.White,
    )
}

fun labRoles(palette: LabPalette, dark: Boolean, light: LabLightSurface = LabLightSurface.STANDARD): LabRoles {
    val scheme = labColorScheme(palette, dark, light)
    val l = labLightSurface(palette, light)
    return if (dark) LabRoles(
        group = Color(0xFF2D2D2D), divider = Color(0xFF45434A), heading = scheme.primary, supporting = Color(0xFFC3BFC2),
        iconContainer = scheme.primary.copy(alpha = 0.18f), accentAlt = scheme.secondary,
        success = Color(0xFF7BD88F), successContainer = Color(0xFF1E4D2B), onSuccessContainer = Color(0xFFC9F5D2),
        warning = Color(0xFFFFC86B), warningContainer = Color(0xFF5A4300), onWarningContainer = Color(0xFFFFE08F),
        info = Color(0xFF9ECAFF), infoContainer = Color(0xFF1F3A57), onInfoContainer = Color(0xFFD1E4FF),
        destructive = Color(0xFFFFB4AB), onDestructive = Color(0xFF690005),
        destructiveContainer = Color(0xFF93000A), onDestructiveContainer = Color(0xFFFFDAD6),
        dark = true,
    ) else LabRoles(
        group = l.group, divider = l.divider, heading = scheme.primary, supporting = l.supporting,
        iconContainer = scheme.primary.copy(alpha = 0.12f), accentAlt = scheme.secondary,
        success = Color(0xFF1B6E33), successContainer = Color(0xFFC9F5D2), onSuccessContainer = Color(0xFF00210B),
        warning = Color(0xFF7A5900), warningContainer = Color(0xFFFFE08F), onWarningContainer = Color(0xFF261A00),
        info = Color(0xFF2160A0), infoContainer = Color(0xFFD6E6FF), onInfoContainer = Color(0xFF001D36),
        destructive = Color(0xFFBA1A1A), onDestructive = Color.White,
        destructiveContainer = Color(0xFFFFDAD6), onDestructiveContainer = Color(0xFF410002),
        dark = false,
    )
}

/** Hierarchy comes from size and weight, not only from accent hue. */
private fun labTypography(): Typography {
    val base = Typography()
    return base.copy(
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.copy(fontWeight = FontWeight.Medium),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun LabTheme(
    palette: LabPalette, dark: Boolean, layout: LabLayout, density: LabDensity,
    components: LabComponentStyle = LabComponentStyle.CURRENT, light: LabLightSurface = LabLightSurface.STANDARD,
    content: @Composable () -> Unit,
) {
    val scheme = labColorScheme(palette, dark, light)
    val locals: @Composable () -> Unit = {
        CompositionLocalProvider(
            LocalLabRoles provides labRoles(palette, dark, light),
            LocalLabTokens provides labTokens(density),
            LocalLabStyle provides labStyle(layout),
            LocalLabComponentStyle provides components,
            content = content,
        )
    }
    // One theme call in both modes, so switching never rebuilds the tree (drafts and local state survive). Native mode
    // uses the expressive motion scheme; Current keeps the standard one. Colors, type and shapes are the same.
    MaterialTheme(colorScheme = scheme,
        motionScheme = if (components == LabComponentStyle.NATIVE) MotionScheme.expressive() else MotionScheme.standard(),
        typography = labTypography(), content = locals)
}
