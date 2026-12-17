package app.pumping.ui

import androidx.compose.runtime.Composable
import app.pumping.ui.lab.DesignLab

/**
 * GUI identity only (`-PpumpingGuiDevelopment=true`). The laboratory receives nothing but the app's current
 * dark-mode value (read only) and a close callback: no view model, repository, settings store or runtime.
 */
internal const val designLabAvailable: Boolean = true

@Composable
internal fun DesignLabScreen(appDark: Boolean, close: () -> Unit) = DesignLab(appDark, close)
