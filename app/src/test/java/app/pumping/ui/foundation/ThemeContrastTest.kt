package app.pumping.ui.foundation

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shared theme: contrast for every palette × {dark, light × each light surface}, status roles, tokens. */
class ThemeContrastTest {
    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance() + 0.05, b.luminance() + 0.05).sortedDescending()
        return (hi / lo).toDouble()
    }

    @Test fun statusRolesDoNotDependOnPalette() {
        for (dark in listOf(false, true)) {
            val base = appRoles(ProductPalette.PINK, dark)
            ProductPalette.entries.forEach { p ->
                val r = appRoles(p, dark)
                assertEquals(base.success, r.success); assertEquals(base.warning, r.warning)
                assertEquals(base.destructive, r.destructive); assertEquals(base.info, r.info)
            }
        }
    }

    @Test fun textRolesMeetContrastInEveryPaletteAndMode() {
        for (p in ProductPalette.entries) for (dark in listOf(false, true)) for (light in LightSurface.entries) {
            if (dark && light != LightSurface.STANDARD) continue
            val s = appColorScheme(p, dark, light); val r = appRoles(p, dark, light)
            val where = "$p dark=$dark light=$light"
            assertTrue("onPrimary $where", contrast(s.onPrimary, s.primary) >= 4.5)
            assertTrue("onPrimaryContainer $where", contrast(s.onPrimaryContainer, s.primaryContainer) >= 4.5)
            assertTrue("onSurface on group $where", contrast(s.onSurface, r.group) >= 4.5)
            assertTrue("supporting on group $where", contrast(r.supporting, r.group) >= 4.5)
            assertTrue("supporting on background $where", contrast(r.supporting, s.background) >= 4.5)
            assertTrue("supporting on card variant $where", contrast(s.onSurfaceVariant, s.surfaceVariant) >= 4.5)
            // Small accent text uses accentText, with headroom over 4.5:1 on every page, group and card surface.
            // primary itself is for fills, large text and icons (>= 3:1); dark Pink primary is 4.48:1 on group cards.
            listOf("group" to r.group, "background" to s.background, "surface" to s.surface, "card variant" to s.surfaceVariant).forEach { (name, bg) ->
                assertTrue("accentText on $name $where: ${contrast(r.accentText, bg)}", contrast(r.accentText, bg) >= 4.7)
            }
            assertTrue("primary on group, large text and icons $where", contrast(s.primary, r.group) >= 3.0)
            assertTrue("primary text on background $where", contrast(s.primary, s.background) >= 4.5)
            assertTrue("heading on background $where", contrast(r.heading, s.background) >= 4.5)
            assertTrue("destructive on group $where", contrast(r.destructive, r.group) >= 4.5)
            listOf(r.successContainer to r.onSuccessContainer, r.warningContainer to r.onWarningContainer,
                r.infoContainer to r.onInfoContainer, r.destructiveContainer to r.onDestructiveContainer).forEach { (bg, fg) ->
                assertTrue("status container $where", contrast(fg, bg) >= 4.5)
            }
        }
    }

    @Test fun darkModeIgnoresTheLightSurfaceChoice() {
        for (p in ProductPalette.entries) for (light in LightSurface.entries)
            assertEquals(appColorScheme(p, true).toString(), appColorScheme(p, true, light).toString())
    }

    @Test fun lightSurfacesAreDistinctAndSofterThanStandard() {
        for (p in ProductPalette.entries) {
            val groups = LightSurface.entries.map { appRoles(p, false, it).group }
            assertEquals(groups.size, groups.toSet().size)
            for (light in LightSurface.entries - LightSurface.STANDARD)
                assertTrue("$p $light", appColorScheme(p, false, light).background.luminance() < appColorScheme(p, false).background.luminance())
        }
    }

    @Test fun touchTargetsNeverShrinkBelow48dpInEitherDensity() {
        UiDensity.entries.forEach { assertTrue(appTokens(it).rowMinHeight.value >= 48f) }
    }


    @Test fun darkPinkAccentTextIsCorrectedWithoutChangingThePrimaryFill() {
        val r = appRoles(ProductPalette.PINK, true); val s = appColorScheme(ProductPalette.PINK, true)
        assertEquals(Color(0xFFEA63A6), s.primary) // the brand fill stays
        assertTrue(contrast(s.primary, r.group) < 4.5) // the measured defect: 4.48:1
        assertTrue(contrast(r.accentText, r.group) >= 5.0) // corrected: 5.34:1
        assertEquals(r.accentText, r.heading)
    }

    @Test fun darkBaselineMatchesTheExistingAppColors() {
        val s = appColorScheme(ProductPalette.PINK, true)
        assertEquals(Color(0xFF1A1A1A), s.background); assertEquals(Color(0xFF202022), s.surface)
        assertEquals(Color(0xFF2D2D2D), s.surfaceVariant); assertEquals(Color(0xFF5EB9EB), s.secondary)
    }

    @Test fun screensNotYetMigratedKeepThe1632ColorsInDarkAndStandardLight() {
        val d = currentScreensColorScheme(ProductPalette.PINK, dark = true)
        val ref = androidx.compose.material3.darkColorScheme(primary = Color(0xFFEA63A6), secondary = Color(0xFF5EB9EB),
            background = Color(0xFF1A1A1A), surface = Color(0xFF202022), surfaceVariant = Color(0xFF2D2D2D),
            onSurface = Color(0xFFE5DFE1), onSurfaceVariant = Color(0xFFC3BFC2))
        assertEquals(ref.toString(), d.toString())
        val l = currentScreensColorScheme(ProductPalette.PINK, dark = false, LightSurface.STANDARD)
        val lref = androidx.compose.material3.lightColorScheme(primary = Color(0xFF9F2864), secondary = Color(0xFF12688F),
            background = Color(0xFFFFF8FA), surface = Color.White, surfaceVariant = Color(0xFFF1E6EC))
        assertEquals(lref.toString(), l.toString())
        // Another light surface changes only the surface family.
        val paper = currentScreensColorScheme(ProductPalette.PINK, dark = false, LightSurface.PAPER)
        assertEquals(lref.primary, paper.primary); assertEquals(lref.secondary, paper.secondary)
        assertTrue(paper.background != lref.background)
        assertEquals(d.toString(), currentScreensColorScheme(ProductPalette.PINK, dark = true, LightSurface.PAPER).toString())
    }
}
