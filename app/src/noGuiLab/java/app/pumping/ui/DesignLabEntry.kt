package app.pumping.ui

import androidx.compose.runtime.Composable
import app.pumping.ui.foundation.ProductPalette
import app.pumping.ui.shell.AppearanceChoice

/** Every non-GUI build: the gallery and playground do not exist, so no entry, route or lab code is compiled. */
internal const val designLabAvailable: Boolean = false

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun DesignLabScreen(entry: String, appearance: AppearanceChoice, palette: ProductPalette, dark: Boolean, close: () -> Unit) = Unit
