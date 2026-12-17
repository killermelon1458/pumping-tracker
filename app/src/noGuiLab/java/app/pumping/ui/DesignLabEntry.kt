package app.pumping.ui

import androidx.compose.runtime.Composable

/** Every non-GUI build: the design laboratory does not exist, so no entry, route or lab code is compiled. */
internal const val designLabAvailable: Boolean = false

@Composable
internal fun DesignLabScreen(appDark: Boolean, close: () -> Unit) = Unit
