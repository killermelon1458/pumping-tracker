package app.pumping.sync.preview

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.pumping.PumpingApp
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.ResultCode
import app.pumping.sync.transport.OpaqueSocketTransport
import app.pumping.sync.transport.RouteKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Explicitly enabled synthetic LAN sending. No listener or real tracking database is opened. */
class PreviewSyncJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val address = destination(this) ?: return false
        val observe = (application as PumpingApp).observability::connection
        running[params.jobId] = scope.launch {
            val result = try {
                withTimeoutOrNull(20_000) {
                    SecurePreview.open(this@PreviewSyncJob, observe = observe).use { preview ->
                        preview.recoverInbox()
                        val peer = kotlinx.coroutines.withContext(Dispatchers.IO) { preview.activeRelationship() }
                        OpaqueSocketTransport(observe = observe).use { transport ->
                            val route = transport.route(RouteKind.IP, address, 38493)
                            val batch = preview.pending(peer).take(3)
                            for (group in batch) preview.send(peer, group, route)
                            if (preview.pending(peer).isEmpty()) ResultCode.SUCCESS else ResultCode.PENDING
                        }
                    }
                } ?: ResultCode.TIMEOUT
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                ResultCode.FAILURE
            }
            running.remove(params.jobId)
            observe(ObservationEvent(Observation.SECURE_BACKGROUND_SYNC, result))
            // The OS-periodic job provides future retries. An event run may request OS backoff.
            jobFinished(params, params.jobId == IMMEDIATE && result != ResultCode.SUCCESS && destination(this@PreviewSyncJob) != null)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return destination(this) != null
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val IMMEDIATE = 38493
        private const val PERIODIC = 38494
        private fun preferences(context: Context) = context.getSharedPreferences("synthetic-sync-job", MODE_PRIVATE)
        internal fun destination(context: Context): String? = preferences(context).getString("destination", null)

        internal fun configure(context: Context, destination: String?) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            preferences(context).edit().putString("destination", destination).apply()
            scheduler.cancel(IMMEDIATE)
            scheduler.cancel(PERIODIC)
            if (destination != null) {
                val info = builder(context, PERIODIC).setPeriodic(15 * 60_000L).build()
                scheduler.schedule(info)
                trigger(context)
            }
        }

        internal fun trigger(context: Context) {
            if (destination(context) == null) return
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(IMMEDIATE) == null) {
                scheduler.schedule(builder(context, IMMEDIATE).setMinimumLatency(2_000)
                    .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
            }
        }

        private fun builder(context: Context, id: Int) =
            JobInfo.Builder(id, ComponentName(context, PreviewSyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
    }
}
