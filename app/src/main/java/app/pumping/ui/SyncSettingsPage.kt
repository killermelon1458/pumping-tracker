package app.pumping.ui

import android.content.Context
import androidx.compose.runtime.Composable
import app.pumping.BuildConfig

/**
 * Settings → Synchronization as a Settings page (followup 17 CP8): the runtime's own Synchronization screen, hosted in
 * the Settings detail pane. Only builds with the synchronization runtime have one.
 */
interface SyncSettingsPageSource {
    /**
     * The screen. [onBack] null on two panes. [leaving] tells, when the page closes, whether the user left it (rather
     * than the layout recomposing), so a displayed pairing invitation is cancelled exactly when the former activity
     * would have cancelled it.
     */
    @Composable
    fun Page(onBack: (() -> Unit)?, leaving: () -> Boolean)
}

fun syncSettingsPageSource(context: Context): SyncSettingsPageSource? = if (!BuildConfig.TRACKING_SYNC || app.pumping.isScenarioProcess(context)) null else runCatching {
    Class.forName("app.pumping.sync.preview.SyncSettingsBridge")
        .getMethod("create", Context::class.java).invoke(null, context.applicationContext) as SyncSettingsPageSource
}.getOrNull()
