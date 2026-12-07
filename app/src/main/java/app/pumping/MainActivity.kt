package app.pumping

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import app.pumping.reminders.Reminders
import app.pumping.ui.*

class MainActivity : ComponentActivity() {
    private val model: PumpViewModel by viewModels()

    private fun trackingSyncVisibility(visible: Boolean) {
        if (BuildConfig.SYNC_INTERFACE_TEST_DATA) {
            sendBroadcast(Intent("app.pumping.sync.TRACKING_VISIBLE").setClassName(
                packageName, "app.pumping.sync.preview.TrackingSyncLifecycle",
            ).putExtra("visible", visible))
        }
    }

    override fun onStop() {
        trackingSyncVisibility(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        model.launch { model.app.reminders.restore(model.app) }
        trackingSyncVisibility(true)
        if (BuildConfig.SYNTHETIC_SYNC && !BuildConfig.SYNC_INTERFACE_TEST_DATA) {
            sendBroadcast(Intent("app.pumping.sync.TRACKING_RESUMED").setClassName(
                packageName, "app.pumping.sync.preview.PreviewResumeReceiver",
            ))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { PumpingRoot(model) }
        notificationOpened(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        notificationOpened(intent)
    }

    private fun notificationOpened(intent: Intent?) {
        val feedingToken=intent?.getStringExtra("feeding-notification-token").orEmpty()
        if(feedingToken.isNotEmpty()) {
            model.openFeeding.value=true
            model.launch { model.app.reminders.receive(model.app,Intent(Reminders.FEED_DISMISS).putExtra("token",feedingToken)) }
        }
        val token = intent?.getStringExtra("pump-notification-token").orEmpty()
        if (token.isNotEmpty())
            model.launch {
                model.app.reminders.receive(
                    model.app,
                    Intent(Reminders.DISMISS).putExtra("token", token),
                )
            }
    }
}
