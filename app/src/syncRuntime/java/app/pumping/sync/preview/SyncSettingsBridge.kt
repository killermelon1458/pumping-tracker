package app.pumping.sync.preview

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.pumping.PumpingApp
import app.pumping.data.Settings
import app.pumping.ui.SyncSettingsPageSource

/**
 * Hosts [SyncSettingsScreen] as a Settings page (followup 17 CP8), loaded by name from the main source set. It keeps
 * the former activity's lifecycle duties: the screen's foreground synchronization pass while it is started, and, when
 * the user leaves the page (not on rotation or a layout change), cancelling a displayed pairing invitation and
 * starting the next visit with fresh pairing state, as a new activity would. No runtime, engine or consent change.
 */
object SyncSettingsBridge {
    @JvmStatic
    fun create(context: Context): SyncSettingsPageSource {
        val runtime = TrackingSyncRuntime.get(context)
        return object : SyncSettingsPageSource {
            @Composable
            override fun Page(onBack: (() -> Unit)?, leaving: () -> Boolean) {
                val activityContext = LocalContext.current
                val app = activityContext.applicationContext as PumpingApp
                val settings by app.settings.settings.collectAsStateWithLifecycle(Settings())
                val pairing = viewModel<PairingUiState>(key = "settings-synchronization")
                val owner = remember { "synchronization:settings:${System.identityHashCode(pairing)}" }
                val isLeaving by rememberUpdatedState(leaving)
                val lifecycle = LocalLifecycleOwner.current.lifecycle
                DisposableEffect(lifecycle, pairing) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_START -> runtime.setForeground(owner, true)
                            Lifecycle.Event.ON_STOP -> runtime.setForeground(owner, false)
                            else -> Unit
                        }
                    }
                    lifecycle.addObserver(observer)
                    onDispose {
                        lifecycle.removeObserver(observer)
                        runtime.setForeground(owner, false)
                        val activity = activityContext.findActivity()
                        if (activity?.isChangingConfigurations != true && (activity?.isFinishing == true || isLeaving())) {
                            pairing.offered?.let(runtime::cancelDisplayedInvitation)
                            pairing.reset()
                        }
                    }
                }
                SyncSettingsScreen(runtime, settings, pairing, onBack)
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
