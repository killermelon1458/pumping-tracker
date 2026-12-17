package app.pumping.ui.lab

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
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

enum class LabLayout(val short: String, val label: String, val summary: String) {
    CONTINUOUS("A", "Continuous", "One rounded group per section with inset dividers (Samsung / current Pumping)"),
    SEGMENTED("B", "Segmented", "Separate rows with small gaps and connected outer corners (K Archiver)"),
    HYBRID("C", "Hybrid", "Pumping's continuous groups with circular category icons and colored headings"),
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

fun labColorScheme(palette: LabPalette, dark: Boolean): ColorScheme {
    val s = seed(palette)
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
        secondary = s.lightAlt, secondaryContainer = Color(0xFFE6E1E6), onSecondaryContainer = Color(0xFF1D1B20),
        background = s.lightBackground, onBackground = Color(0xFF1F1A1D),
        surface = s.lightBackground, onSurface = Color(0xFF1F1A1D),
        surfaceVariant = s.lightVariant, onSurfaceVariant = Color(0xFF4F4449),
        outline = Color(0xFF7F7379), outlineVariant = Color(0xFFD2C2C9),
        error = Color(0xFFBA1A1A), onError = Color.White,
    )
}

fun labRoles(palette: LabPalette, dark: Boolean): LabRoles {
    val scheme = labColorScheme(palette, dark)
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
        group = Color.White, divider = Color(0xFFE3D7DD), heading = scheme.primary, supporting = Color(0xFF4F4449),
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
fun LabTheme(palette: LabPalette, dark: Boolean, layout: LabLayout, density: LabDensity, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = labColorScheme(palette, dark), typography = labTypography()) {
        CompositionLocalProvider(
            LocalLabRoles provides labRoles(palette, dark),
            LocalLabTokens provides labTokens(density),
            LocalLabStyle provides labStyle(layout),
            content = content,
        )
    }
}
