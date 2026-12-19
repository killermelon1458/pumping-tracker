package app.pumping.scenario

import android.app.Application
import app.pumping.ScenarioStores

/** Every non-GUI build and every release: synthetic scenarios do not exist, so no scenario code is compiled. */
internal const val scenariosAvailable: Boolean = false

@Suppress("UNUSED_PARAMETER")
internal fun openScenarioStores(app: Application): ScenarioStores? = null
