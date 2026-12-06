package app.pumping

import android.app.Activity
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import org.json.JSONObject
import java.io.File

/** Maintains Android's temporary local-only hotspot in the test APK's independent process. */
class PhysicalHotspotFixtureActivity : Activity() {
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val slot = intent.getStringExtra("slot")?.takeIf { it.matches(Regex("[a-f0-9]{12}")) }
        if (slot == null) {
            finish()
            return
        }
        setContentView(TextView(this).apply { text = "Pumping temporary hotspot fixture" })
        fun publish(result: JSONObject) {
            val destination = File(filesDir, "physical-hotspot-$slot.json")
            val partial = File(filesDir, "physical-hotspot-$slot.partial")
            partial.writeText(result.toString())
            check(partial.renameTo(destination))
        }
        val wifi = getSystemService(WifiManager::class.java)
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(value: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = value
                    val (name, passphrase) = if (Build.VERSION.SDK_INT >= 30) {
                        value.softApConfiguration.let { it.ssid to it.passphrase }
                    } else @Suppress("DEPRECATION") value.wifiConfiguration.let { it?.SSID to it?.preSharedKey }
                    publish(JSONObject().put("ssid", name).put("passphrase", passphrase))
                }
                override fun onFailed(reason: Int) {
                    publish(JSONObject().put("reason", reason))
                }
            }, Handler(Looper.getMainLooper()))
        } catch (_: SecurityException) {
            publish(JSONObject().put("reason", "permission"))
        }
    }

    override fun onDestroy() {
        reservation?.close()
        super.onDestroy()
    }
}
