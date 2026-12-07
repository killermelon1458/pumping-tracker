package app.pumping.sync.transport.qual

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.pumping.PumpingApp
import app.pumping.sync.transport.bt.BleRendezvous
import app.pumping.sync.transport.bt.BleWakeJobService
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android 8 and 9 have no public BLE L2CAP API (API 29) and no expedited jobs (API 31). The qualification
 * screen must still open, explain what is unsupported, and record UNSUPPORTED rather than crash. These checks
 * run on the host; the lab phones are API 32 and 34, so this path cannot be exercised on them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = PumpingApp::class)
class OlderAndroidQualificationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Config(sdk = [26, 28])
    @Test fun screenOpensAndExplainsWhyBluetoothTestsAreUnsupported() {
        val activity = Robolectric.buildActivity(QualificationActivity::class.java).setup().get()
        assertFalse(activity.isFinishing)
        val reason = QualRunner.blocker(context)
        assertNotNull("older releases must report a blocker, not attempt L2CAP", reason)
        val caps = PowerStatus.capabilities(context)
        assertEquals(false, caps.getBoolean("expeditedJobs"))
        assertTrue(caps.getString("report").contains("l2capApi=false"))
        val power = PowerStatus.snapshot(context)
        assertEquals("unavailable (API < 28)".takeIf { android.os.Build.VERSION.SDK_INT < 28 } ?: power.getString("standbyBucket"),
            power.getString("standbyBucket"))
    }

    @Config(sdk = [26, 30])
    @Test fun expeditedExecutorsReportUnsupportedBelowApi31SoTheWakeFallsBack() {
        val device = context.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
            .getRemoteDevice("00:11:22:33:44:55") // synthetic test address, never dialled
        val advert = BleRendezvous.Advert(2, BleRendezvous.FLAG_L2CAP, 0x80, byteArrayOf(1, 2, 3, 4))
        assertEquals(-2, BleWakeJobService.schedule(context, "job-auto", "slot", JSONObject(), device, advert, 0L))
        assertEquals(-2, BleWakeJobService.schedule(context, "job-exp", "slot", JSONObject(), device, advert, 0L))
    }

    @Config(sdk = [34])
    @Test fun currentReleaseScreenOpensToo() {
        val activity = Robolectric.buildActivity(QualificationActivity::class.java).setup().get()
        assertFalse(activity.isFinishing)
        assertEquals(true, PowerStatus.capabilities(context).getBoolean("expeditedJobs"))
    }
}
