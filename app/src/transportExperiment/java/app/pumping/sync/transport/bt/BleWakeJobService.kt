package app.pumping.sync.transport.bt

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import kotlinx.coroutines.Job
import org.json.JSONObject

/**
 * Research only (cycle 3): runs the woken peer's connect-back session in a JobScheduler job that the BLE
 * wake broadcast schedules, instead of inside the broadcast's goAsync() window.
 *
 * Executors (wake config "exec"):
 * - `job-exp`        expedited, no network constraint (L2CAP needs no IP network)
 * - `job-exp-net`    expedited, any network (the documented Battery Saver / Doze network bypass)
 * - `job-exp-local`  expedited, a network request without the INTERNET capability (LAN without internet)
 * - `job-regular`    ordinary job, any network
 *
 * Admission is unchanged: WakeGate decides in the receiver before anything is scheduled, so untrusted
 * advertisements cannot spend expedited quota beyond the gate's bounds. A single fixed job id means at
 * most one pending session job. Requires API 31 for expedited jobs; older releases report UNSUPPORTED.
 */
class BleWakeJobService : JobService() {
    private var session: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId == MAINTENANCE_JOB_ID) {
            BleWake.refresh(applicationContext, "maintenance")
            return false
        }
        val started = SystemClock.elapsedRealtime()
        val extras = params.extras
        val received = extras.getLong("received")
        val exec = extras.getString("exec") ?: "?"
        val handoff = synchronized(Companion) { pending.also { pending = null } }
        val expedited = if (Build.VERSION.SDK_INT >= 31) params.isExpeditedJob else false
        val network = params.network
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val caps = network?.let { connectivity?.getNetworkCapabilities(it) }
        BleWake.append(this, "job start exec=$exec scheduleToStartMs=${started - received} expedited=$expedited " +
            "network=${network != null} internetCap=${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)} " +
            "validated=${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)} " +
            "restrictBackground=${connectivity?.restrictBackgroundStatus} handoff=${handoff != null}")
        val late = started - received > STALE_START_MS
        if (handoff == null || late) {
            // The initiator's opportunity (about 30 s) is over, or the process died between scheduling and
            // starting and the scan result is gone. Give up (bounded) rather than dialling nobody.
            BleWake.append(this, "session result=${if (handoff == null) "NO_HANDOFF" else "STARTED_LATE"} exec=$exec " +
                "scheduleToStartMs=${started - received} expedited=$expedited")
            if (handoff != null && handoff.config.optBoolean("qualification")) runCatching {
                app.pumping.sync.transport.qual.QualStore.recordWoken(applicationContext, "STARTED_LATE", execLabel(exec, expedited),
                    "none", "scheduleToStartMs=${started - received}", started - received, handoff.config.optLong("armedWallMs", 0))
            }
            BleWakeReceiver.releaseBusy()
            return false
        }
        session = BleWakeReceiver().connectBack(applicationContext, handoff.slot, handoff.config, handoff.device,
            handoff.advert, received, execLabel(exec, expedited)) { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val reason = if (Build.VERSION.SDK_INT >= 31) params.stopReason else -1
        BleWake.append(this, "job stopped stopReason=$reason")
        session?.cancel()
        return false
    }

    private fun execLabel(exec: String, expedited: Boolean) =
        // An expedited request that runs as a regular job means the app had no expedited quota left.
        if (exec.startsWith("job-exp") && Build.VERSION.SDK_INT >= 31 && !expedited) "$exec(no-quota)" else exec

    internal class Handoff(val slot: String, val config: JSONObject, val device: BluetoothDevice,
                           val advert: BleRendezvous.Advert)

    companion object {
        private const val JOB_ID = 0x7057
        /** The initiator's opportunity lasts about 30 s; a session that starts later has nobody to meet. */
        internal const val STALE_START_MS = 25_000L

        /** Hourly re-registration of the wake scan while wake assistance is enabled (see BleWake.refresh). */
        internal const val MAINTENANCE_JOB_ID = 0x7058
        private const val MAINTENANCE_PERIOD_MS = 60 * 60_000L

        internal fun scheduleMaintenance(context: Context) = runCatching {
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(MAINTENANCE_JOB_ID, ComponentName(context, BleWakeJobService::class.java))
                    .setPeriodic(MAINTENANCE_PERIOD_MS, 15 * 60_000L).setPersisted(true).build())
        }.getOrDefault(JobScheduler.RESULT_FAILURE)

        internal fun cancelMaintenance(context: Context) {
            runCatching { context.getSystemService(JobScheduler::class.java).cancel(MAINTENANCE_JOB_ID) }
        }

        internal fun cancel(context: Context) {
            runCatching { context.getSystemService(JobScheduler::class.java).cancel(JOB_ID) }
            synchronized(Companion) { pending = null }
        }
        private var pending: Handoff? = null

        @android.annotation.SuppressLint("NewApi") // expedited executors are gated on API 31 above
        /** Returns a JobScheduler result code, or -2 when this release cannot run expedited jobs. */
        internal fun schedule(context: Context, requested: String, slot: String, config: JSONObject, device: BluetoothDevice,
                              advert: BleRendezvous.Advert, received: Long): Int {
            // job-auto (qualification app default): expedited, with a network requirement only when the request offers
            // the home network (the measured Battery Saver bypass), so Bluetooth-only wakes never wait for a network.
            val exec = if (requested == "job-auto") (if (advert.lan) "job-exp-net" else "job-exp") else requested
            if (Build.VERSION.SDK_INT < 31 && (exec.startsWith("job-exp") || requested == "job-auto")) return -2
            synchronized(Companion) { pending = Handoff(slot, config, device, advert) }
            val builder = JobInfo.Builder(JOB_ID, ComponentName(context, BleWakeJobService::class.java))
                .setExtras(PersistableBundle().apply { putLong("received", received); putString("exec", exec) })
            when (exec) {
                "job-exp" -> builder.setExpedited(true)
                "job-exp-net" -> builder.setExpedited(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                "job-exp-local" -> builder.setExpedited(true).setRequiredNetwork(NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build())
                "job-regular" -> builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                else -> return -3
            }
            return runCatching { context.getSystemService(JobScheduler::class.java).schedule(builder.build()) }
                .getOrElse { BleWake.append(context, "job schedule failed ${it.javaClass.simpleName}"); -1 }
        }
    }
}
