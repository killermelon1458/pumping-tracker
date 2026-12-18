package app.pumping.ui.foundation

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

/*
 * Shared semantic theme (docs/gui/GUI_STANDARD.md §4). Components read colors only through MaterialTheme.colorScheme
 * and LocalAppRoles, and sizes only through LocalAppTokens. A product supplies its palette once, at composition
 * time (Pumping: pink); nothing in a component names pink or blue.
 */

enum class ProductPalette(val label: String) { PINK("Pink"), BLUE("Blue"), TEAL("Teal") }

/** Theme mode. SYSTEM follows Android's dark theme setting. Enum names are stable IDs. */
enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

/**
 * Group layout candidates. The enum names are the stable internal IDs (also A/B/C in earlier reports); the labels
 * are provisional neutral product names. Design provenance is recorded only in docs/gui/DESIGN_LAB.md.
 */
enum class GroupLayout(val short: String, val label: String, val summary: String) {
    CONTINUOUS("A", "Flow", "Plain rows on the page, separated by dividers"),
    SEGMENTED("B", "Mosaic", "Each row a separate tile, with small gaps and rounded outer corners"),
    HYBRID("C", "Harmony", "Rows grouped on one rounded card, with dividers"),
}

/**
 * Icon coloration, independent of group style and palette. Enum names are stable IDs. Colorful tints each icon with
 * its meaning (primary, alternate, success, warning, information); Monochrome uses one neutral tone. Destructive and
 * warning icons keep their color in both, and meaning never depends on color alone (text always states it).
 */
enum class IconStyle(val label: String, val summary: String) {
    COLORFUL("Colorful", "Icons use their accent and meaning colors"),
    MONOCHROME("Monochrome", "Icons use one neutral tone; warnings and destructive actions keep their color"),
}

/** Light-mode surface treatment. Independent of palette, layout and density; dark mode is unchanged. Enum names are stable IDs. */
enum class LightSurface(val label: String, val summary: String) {
    STANDARD("Standard", "The existing light theme: near-white surfaces"),
    LINEN("Linen", "Warm ivory and linen surfaces"),
    MIST("Mist", "Soft neutral gray surfaces"),
    PAPER("Paper", "Muted paper lightly tinted by the accent color"),
}

enum class UiDensity(val label: String) { COMFORTABLE("Comfortable"), COMPACT("Compact") }

/** Roles Material's scheme does not name. Status roles stay fixed across palettes so meaning never changes. */
@Immutable
data class AppRoles(
    val group: Color,
    val divider: Color,
    val heading: Color,
    /** Small accent-colored text (links, text buttons, values, headings) on page and group surfaces: >= 4.5:1. */
    val accentText: Color,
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
data class AppTokens(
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

fun appTokens(density: UiDensity) = when (density) {
    UiDensity.COMFORTABLE -> AppTokens(16.dp, 20.dp, 3.dp, 24.dp, 6.dp, 64.dp, 14.dp, 16.dp, 40.dp, 14.dp)
    UiDensity.COMPACT -> AppTokens(12.dp, 14.dp, 2.dp, 20.dp, 5.dp, 52.dp, 8.dp, 14.dp, 34.dp, 12.dp)
}

/**
 * Group geometry for a group style: surface, row separation and spacing only. It never changes colors, icons or text
 * (followup 16: group styles must not act as mini themes).
 */
@Immutable
data class GroupTreatment(
    val layout: GroupLayout,
    /** Rows sit on a group surface (a card or tiles); false = plain rows on the page. */
    val card: Boolean,
    val segmented: Boolean,
    val dividers: Boolean,
)

fun groupTreatment(layout: GroupLayout) = when (layout) {
    GroupLayout.CONTINUOUS -> GroupTreatment(layout, card = false, segmented = false, dividers = true)
    GroupLayout.SEGMENTED -> GroupTreatment(layout, card = true, segmented = true, dividers = false)
    GroupLayout.HYBRID -> GroupTreatment(layout, card = true, segmented = false, dividers = true)
}

val LocalAppRoles = staticCompositionLocalOf<AppRoles> { error("AppTheme missing") }
val LocalAppTokens = staticCompositionLocalOf { appTokens(UiDensity.COMFORTABLE) }
val LocalGroupTreatment = staticCompositionLocalOf { groupTreatment(GroupLayout.HYBRID) }
val LocalIconStyle = staticCompositionLocalOf { IconStyle.COLORFUL }

/** Light surface tokens: page background, group/card surface, card variant, divider, text and supporting text. */
@Immutable
data class SurfaceTokens(
    val background: Color, val group: Color, val variant: Color, val divider: Color,
    val onSurface: Color, val supporting: Color, val outline: Color, val outlineVariant: Color, val neutralContainer: Color,
)

private fun mix(a: Color, b: Color, t: Float) = Color(
    red = a.red + (b.red - a.red) * t, green = a.green + (b.green - a.green) * t, blue = a.blue + (b.blue - a.blue) * t)

fun lightSurfaceTokens(palette: ProductPalette, light: LightSurface): SurfaceTokens {
    val s = seed(palette)
    return when (light) {
        LightSurface.STANDARD -> SurfaceTokens(s.lightBackground, Color.White, s.lightVariant, Color(0xFFE3D7DD),
            Color(0xFF1F1A1D), Color(0xFF4F4449), Color(0xFF7F7379), Color(0xFFD2C2C9), Color(0xFFE6E1E6))
        LightSurface.LINEN -> SurfaceTokens(Color(0xFFF3EEE5), Color(0xFFFBF8F2), Color(0xFFE9E2D5), Color(0xFFDCD3C3),
            Color(0xFF2B2620), Color(0xFF5A5145), Color(0xFF857A6B), Color(0xFFD3C9B8), Color(0xFFE7DFD1))
        LightSurface.MIST -> SurfaceTokens(Color(0xFFE9EBEE), Color(0xFFF6F7F8), Color(0xFFDFE2E6), Color(0xFFD2D6DB),
            Color(0xFF1E2124), Color(0xFF4A4F55), Color(0xFF767B82), Color(0xFFC8CDD3), Color(0xFFDCDFE4))
        LightSurface.PAPER -> SurfaceTokens(mix(Color(0xFFEFEBE4), s.lightContainer, 0.22f), mix(Color(0xFFF8F6F1), s.lightContainer, 0.10f),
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

private fun seed(palette: ProductPalette) = when (palette) {
    // Existing Pumping colors: dark pink EA63A6 and light 9F2864, Stash blue as the alternate accent.
    ProductPalette.PINK -> Seed(Color(0xFF9F2864), Color(0xFFFFD8E8), Color(0xFF3E0021), Color(0xFFFFF8FA), Color(0xFFF1E6EC),
        Color(0xFFEA63A6), Color(0xFF3E0021), Color(0xFF7E1550), Color(0xFFFFD8E8), Color(0xFF12688F), Color(0xFF5EB9EB))
    ProductPalette.BLUE -> Seed(Color(0xFF0B5FA5), Color(0xFFD3E4FF), Color(0xFF001C38), Color(0xFFF8F9FF), Color(0xFFE2E8F2),
        Color(0xFF9FCAFF), Color(0xFF003259), Color(0xFF00497F), Color(0xFFD3E4FF), Color(0xFF7A4F96), Color(0xFFDDB8F6))
    ProductPalette.TEAL -> Seed(Color(0xFF006B5D), Color(0xFF9EF2DF), Color(0xFF00201B), Color(0xFFF4FBF8), Color(0xFFDDEAE5),
        Color(0xFF52DBC1), Color(0xFF00382F), Color(0xFF005045), Color(0xFF9EF2DF), Color(0xFF8A4B66), Color(0xFFFFB0CE))
}

fun appColorScheme(palette: ProductPalette, dark: Boolean, light: LightSurface = LightSurface.STANDARD): ColorScheme {
    val s = seed(palette)
    val l = lightSurfaceTokens(palette, light)
    return if (dark) darkColorScheme(
        primary = s.darkPrimary, onPrimary = s.darkOnPrimary,
        primaryContainer = s.darkContainer, onPrimaryContainer = s.darkOnContainer,
        secondary = s.darkAlt, secondaryContainer = Color(0xFF3A3A3E), onSecondaryContainer = Color(0xFFE5E1E6),
        background = Color(0xFF1A1A1A), onBackground = Color(0xFFE5DFE1),
        surface = Color(0xFF202022), onSurface = Color(0xFFE5DFE1), // the app's existing dark surface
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

/**
 * Colors for screens not yet migrated to the shared components (until Phase 4: Pump, Feeding, Stash, Stats, Profile and
 * their editors). Dark and Standard light reproduce the app's 1.6.32 scheme exactly, with other roles at Material
 * defaults as before. Another light surface replaces only the surface family, so those screens follow the choice
 * without any other visual change.
 */
fun currentScreensColorScheme(palette: ProductPalette, dark: Boolean, light: LightSurface = LightSurface.STANDARD): ColorScheme {
    val s = seed(palette)
    if (dark) return darkColorScheme(
        primary = s.darkPrimary, secondary = s.darkAlt,
        background = Color(0xFF1A1A1A), surface = Color(0xFF202022), surfaceVariant = Color(0xFF2D2D2D),
        onSurface = Color(0xFFE5DFE1), onSurfaceVariant = Color(0xFFC3BFC2),
    )
    if (light == LightSurface.STANDARD) return lightColorScheme(
        primary = s.lightPrimary, secondary = s.lightAlt,
        background = s.lightBackground, surface = Color.White, surfaceVariant = s.lightVariant,
    )
    val l = lightSurfaceTokens(palette, light)
    return lightColorScheme(
        primary = s.lightPrimary, secondary = s.lightAlt,
        background = l.background, onBackground = l.onSurface,
        surface = l.group, onSurface = l.onSurface,
        surfaceVariant = l.variant, onSurfaceVariant = l.supporting,
        outline = l.outline, outlineVariant = l.outlineVariant,
        surfaceContainerLowest = l.group, surfaceContainerLow = l.group, surfaceContainer = l.variant,
        surfaceContainerHigh = l.variant, surfaceContainerHighest = l.variant,
    )
}

fun appRoles(palette: ProductPalette, dark: Boolean, light: LightSurface = LightSurface.STANDARD): AppRoles {
    val scheme = appColorScheme(palette, dark, light)
    val l = lightSurfaceTokens(palette, light)
    return if (dark) AppRoles(
        // Pink's dark primary (EA63A6) is 4.48:1 on group cards; small accent text uses a lighter tone of the same hue.
        group = Color(0xFF2D2D2D), divider = Color(0xFF45434A), heading = darkAccentText(palette, scheme.primary),
        accentText = darkAccentText(palette, scheme.primary), supporting = Color(0xFFC3BFC2),
        iconContainer = scheme.primary.copy(alpha = 0.18f), accentAlt = scheme.secondary,
        success = Color(0xFF7BD88F), successContainer = Color(0xFF1E4D2B), onSuccessContainer = Color(0xFFC9F5D2),
        warning = Color(0xFFFFC86B), warningContainer = Color(0xFF5A4300), onWarningContainer = Color(0xFFFFE08F),
        info = Color(0xFF9ECAFF), infoContainer = Color(0xFF1F3A57), onInfoContainer = Color(0xFFD1E4FF),
        destructive = Color(0xFFFFB4AB), onDestructive = Color(0xFF690005),
        destructiveContainer = Color(0xFF93000A), onDestructiveContainer = Color(0xFFFFDAD6),
        dark = true,
    ) else AppRoles(
        group = l.group, divider = l.divider, heading = scheme.primary, accentText = scheme.primary, supporting = l.supporting,
        iconContainer = scheme.primary.copy(alpha = 0.12f), accentAlt = scheme.secondary,
        success = Color(0xFF1B6E33), successContainer = Color(0xFFC9F5D2), onSuccessContainer = Color(0xFF00210B),
        warning = Color(0xFF7A5900), warningContainer = Color(0xFFFFE08F), onWarningContainer = Color(0xFF261A00),
        info = Color(0xFF2160A0), infoContainer = Color(0xFFD6E6FF), onInfoContainer = Color(0xFF001D36),
        destructive = Color(0xFFBA1A1A), onDestructive = Color.White,
        destructiveContainer = Color(0xFFFFDAD6), onDestructiveContainer = Color(0xFF410002),
        dark = false,
    )
}

/** Dark-mode accent text: the primary hue, lightened only where the primary itself is under 4.5:1 on group cards. */
private fun darkAccentText(palette: ProductPalette, primary: Color) = when (palette) {
    ProductPalette.PINK -> Color(0xFFF07AB4) // 5.34:1 on group cards, 6.75:1 on the page
    else -> primary
}

/** Hierarchy comes from size and weight, not only from accent hue. */
private fun appTypography(): Typography {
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
fun AppTheme(
    palette: ProductPalette, dark: Boolean, layout: GroupLayout = GroupLayout.HYBRID, density: UiDensity = UiDensity.COMFORTABLE,
    light: LightSurface = LightSurface.STANDARD,
    icons: IconStyle = IconStyle.COLORFUL,
    content: @Composable () -> Unit,
) {
    val scheme = appColorScheme(palette, dark, light)
    // Expressive motion; Compose honors the system animation scale (including "remove animations").
    MaterialTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), typography = appTypography()) {
        CompositionLocalProvider(
            LocalAppRoles provides appRoles(palette, dark, light),
            LocalAppTokens provides appTokens(density),
            LocalGroupTreatment provides groupTreatment(layout),
            LocalIconStyle provides icons,
            content = content,
        )
    }
}
