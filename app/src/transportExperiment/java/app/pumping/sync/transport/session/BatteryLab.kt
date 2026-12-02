package app.pumping.sync.transport.session

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import app.pumping.sync.preview.SecurePreview
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Unattended battery-qualification support (experiment builds only). Not a product scheduler.
 *
 * A run is configured over USB, then the phones are physically unplugged. On the initiator, a
 * workload driver uses inexact allow-while-idle alarms (bounded, at most one per interval, stopping at
 * the end time) to stand in for "the caregiver opens the app" or "saves a record". Every tick appends
 * one bounded line of battery and power state plus the opportunity outcome to a local log, which is
 * collected after the phones are reconnected. The driver's own alarm wakeups are part of the measured
 * workload and are reported as such.
 *
 * Profiles: `idle` (sample only, no radio work), `advertise` (bounded request with no responder:
 * an unsuccessful discovery), `sync` (bounded request to a registered responder; every
 * [seedEvery]-th tick first commits one synthetic record).
 */
internal object BatteryLab {
    private const val REQUEST = 4712
    private const val MAX_LINES = 2_000

    fun log(context: Context) = File(context.noBackupFilesDir, "battery-run.log")
    private fun configFile(context: Context) = File(context.noBackupFilesDir, "battery-run.json")

    fun sample(context: Context): JSONObject {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val manager = context.getSystemService(BatteryManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        return JSONObject()
            .put("level", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1))
            .put("plugged", battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1))
            .put("tempDeciC", battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1))
            .put("chargeCounterUah", manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER))
            .put("currentNowUa", manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW))
            .put("idle", power.isDeviceIdleMode).put("lightIdle", runCatching {
                PowerManager::class.java.getMethod("isLightDeviceIdleMode").invoke(power) as Boolean
            }.getOrNull() ?: JSONObject.NULL)
            .put("interactive", power.isInteractive).put("saver", power.isPowerSaveMode)
    }

    @Synchronized fun append(context: Context, value: JSONObject) {
        val log = log(context)
        if (log.exists() && log.readLines().size >= MAX_LINES) return
        log.appendText(value.put("wallMs", System.currentTimeMillis()).put("elapsedMs", SystemClock.elapsedRealtime()).toString() + "\n")
    }

    private fun alarm(context: Context, create: Boolean): PendingIntent? = PendingIntent.getBroadcast(context, REQUEST,
        Intent(context, BatteryLabReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE))

    fun start(context: Context, profile: String, slot: String?, intervalMinutes: Long, hours: Double, seedEvery: Int): JSONObject {
        require(profile in setOf("idle", "advertise", "sync") && intervalMinutes in 5..240 && hours > 0 && hours <= 48)
        require(profile == "idle" || slot != null)
        val config = JSONObject().put("profile", profile).put("slot", slot ?: JSONObject.NULL)
            .put("intervalMs", intervalMinutes * 60_000).put("endWallMs", System.currentTimeMillis() + (hours * 3_600_000).toLong())
            .put("seedEvery", seedEvery).put("tick", 0)
        configFile(context).writeText(config.toString())
        log(context).delete()
        append(context, JSONObject().put("event", "start").put("profile", profile).put("sample", sample(context)))
        schedule(context, intervalMinutes * 60_000)
        return config
    }

    fun schedule(context: Context, delayMs: Long) {
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + delayMs, alarm(context, true)!!)
    }

    fun stop(context: Context) {
        alarm(context, false)?.let { context.getSystemService(AlarmManager::class.java).cancel(it); it.cancel() }
        configFile(context).delete()
        append(context, JSONObject().put("event", "stop").put("sample", sample(context)))
    }

    fun config(context: Context): JSONObject? = configFile(context).takeIf { it.exists() }?.let { JSONObject(it.readText()) }
    fun saveConfig(context: Context, config: JSONObject) = configFile(context).writeText(config.toString())
}

class BatteryLabReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val config = BatteryLab.config(context) ?: return
        if (System.currentTimeMillis() > config.getLong("endWallMs")) {
            BatteryLab.append(context, JSONObject().put("event", "end").put("sample", BatteryLab.sample(context)))
            return
        }
        val tick = config.getInt("tick") + 1
        BatteryLab.saveConfig(context, config.put("tick", tick))
        BatteryLab.schedule(context, config.getLong("intervalMs"))
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val line = JSONObject().put("event", "tick").put("tick", tick).put("before", BatteryLab.sample(app))
            try {
                val profile = config.getString("profile")
                if (profile != "idle") {
                    val slot = config.getString("slot")
                    val seedEvery = config.getInt("seedEvery")
                    if (profile == "sync" && seedEvery > 0 && tick % seedEvery == 0) {
                        SecurePreview.open(app, slot, {}).use { it.seed() }
                        line.put("seeded", 1)
                    }
                    // "advertise" uses the same request; with no registered responder it is an unsuccessful discovery.
                    line.put("opportunity", OpenSyncInitiator(app, slot, l2cap = true, lan = false, timeoutMillis = 30_000,
                        lowLatency = true).run())
                }
            } catch (failure: Exception) {
                line.put("failure", failure.javaClass.simpleName)
            } finally {
                line.put("after", BatteryLab.sample(app)).put("cpuMs", Process.getElapsedCpuTime())
                BatteryLab.append(app, line)
                pending.finish()
            }
        }
    }
}
