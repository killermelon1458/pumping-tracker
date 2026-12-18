package app.pumping.ui

import androidx.compose.runtime.Composable
import app.pumping.ui.lab.DesignLab
import app.pumping.ui.lab.LabAppearance
import app.pumping.ui.lab.LabEntry
import app.pumping.ui.shell.AppearanceChoice
import app.pumping.ui.foundation.ProductPalette

/**
 * GUI identity only (`-PpumpingGuiDevelopment=true`). The gallery and playground receive the app's current appearance
 * (read only) and a close callback: no view model, repository, settings store or runtime.
 */
internal const val designLabAvailable: Boolean = true

/** [entry]: "gallery" or "playground". */
@Composable
internal fun DesignLabScreen(entry: String, appearance: AppearanceChoice, palette: ProductPalette, dark: Boolean, close: () -> Unit) =
    DesignLab(LabAppearance(palette, dark, appearance.layout, appearance.light, appearance.icons),
        if (entry == "playground") LabEntry.PLAYGROUND else LabEntry.GALLERY, close)
