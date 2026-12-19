package app.pumping.sync.preview

import android.content.Context
import android.content.Intent
import app.pumping.BuildConfig
import app.pumping.legal.SyncConsentSource
import app.pumping.legal.SyncConsentState

/**
 * Terms & Privacy's view of remote authorization (followup 17 CP7), loaded by name from the main source set. Reads the
 * existing grant for the selected relay origin; the review intent opens [TrackingSynchronizationActivity] in its
 * authorize-only mode, which shows the existing authorization dialog and grant and nothing else.
 */
object SyncConsentBridge {
    @JvmStatic
    fun create(context: Context): SyncConsentSource {
        val runtime = TrackingSyncRuntime.get(context)
        return object : SyncConsentSource {
            override fun state(): SyncConsentState {
                val options = runtime.options.value
                val authorized = runtime.hasRemoteAuthorization(options.relayOrigin)
                return SyncConsentState(options.relayOrigin, authorized, BuildConfig.DEBUG,
                    waiting = options.enabled && options.remote && !options.paused && !authorized)
            }
            override fun reviewIntent(context: Context): Intent =
                Intent(context, TrackingSynchronizationActivity::class.java).putExtra(TrackingSynchronizationActivity.AUTHORIZE_ONLY, true)
        }
    }
}
