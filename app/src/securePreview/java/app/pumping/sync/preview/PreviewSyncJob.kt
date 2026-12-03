package app.pumping.sync.preview

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.os.UserManager
import android.os.PersistableBundle
import app.pumping.PumpingApp
import app.pumping.observability.Observation
import app.pumping.observability.LocalObservability.TestScope
import app.pumping.observability.ObservationEvent
import app.pumping.observability.ResultCode
import app.pumping.sync.transport.AndroidIpDiscovery
import app.pumping.sync.transport.OpaqueSocketTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import us.voidpoint.arqs.e2ee.RelationshipId
import app.pumping.sync.transport.OpaqueRoute

/** One opted-in, bounded unmetered pass over the same isolated store and route policy as the preview. */
class PreviewSyncJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        // JobScheduler binds only jobs registered by this app. The test slot uses a dedicated job ID.
        val slot = if (params.jobId == FIXTURE) params.extras.getString("fixtureSlot")
            ?.takeIf { it.matches(Regex("arqs[a-z0-9]{5,12}")) } ?: return false else "device"
        if (!getSystemService(UserManager::class.java).isUserUnlocked) return false
        if (slot == "device" && !enabled(this)) return false
        val observe = (application as PumpingApp).observability.testObserver(TestScope.SYNTHETIC_SYNC)
        running[params.jobId] = scope.launch {
            val started = syncClock()
            if (params.jobId != PERIODIC) {
                val scheduled = if (slot == "device") preferences(this@PreviewSyncJob).getLong("scheduledElapsed", 0)
                    else params.extras.getLong("scheduledElapsed")
                if (scheduled in 1..started) observe.timing(Observation.PREVIEW_JOB_DELAY, scheduled)
            }
            val result = try {
                if (!storeLease.tryLock()) ResultCode.SKIPPED
                else try {
                    withTimeoutOrNull(20_000) { advance(slot, observe) } ?: ResultCode.TIMEOUT
                } finally {
                    storeLease.unlock()
                }
            } catch (cancel: CancellationException) {
                observe.timing(Observation.SECURE_BACKGROUND_SYNC, started, ResultCode.CANCELLED)
                throw cancel
            } catch (_: Exception) {
                ResultCode.FAILURE
            }
            running.remove(params.jobId)
            observe.timing(Observation.SECURE_BACKGROUND_SYNC, started, result)
            jobFinished(params, params.jobId == IMMEDIATE &&
                result in setOf(ResultCode.PENDING, ResultCode.FAILURE, ResultCode.TIMEOUT) && enabled(this@PreviewSyncJob))
        }
        return true
    }

    private suspend fun advance(slot: String, observe: (ObservationEvent) -> Unit): ResultCode {
        val lanEnabled = slot == "device" && getSharedPreferences("preview-lan", MODE_PRIVATE).getBoolean("enabled", true)
        val relay = previewRelay(this, observe, slot)?.takeIf { it.enabled() }
        if (!lanEnabled && relay == null) return ResultCode.SKIPPED
        SecurePreview.open(this, slot, observe).use { preview ->
            preview.recoverInbox()
            OpaqueSocketTransport(observe = observe).use { socket ->
                val lan = PreviewLan(AndroidIpDiscovery(this), this, observe)
                val direct: (suspend (RelationshipId) -> OpaqueRoute?)? = if (lanEnabled) { peer ->
                    lan.connect(preview, peer, preview.peerRoute(peer), destination(this), socket,
                        allowDiscovery = false) {}
                } else null
                val coordinator = PreviewCoordinator(observe)
                var outcome = coordinator.advance(preview, direct, relay, pollDue = true, checkDirect = true)
                repeat(2) {
                    if (outcome.needsDirectFollowup || outcome.receivedViaRelay > 0 || outcome.pending > outcome.custody &&
                        (outcome.directProgress || outcome.relayReceipts > 0 || outcome.custody > 0)) {
                        outcome = coordinator.advance(preview, direct, relay, pollDue = true, checkDirect = true)
                    }
                }
                return when {
                    !outcome.paired -> ResultCode.SKIPPED
                    outcome.pending > outcome.custody || outcome.needsDirectFollowup -> ResultCode.PENDING
                    outcome.relay != null && outcome.relay != ResultCode.SUCCESS -> outcome.relay
                    else -> ResultCode.SUCCESS
                }
            }
        }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return params.jobId != FIXTURE && enabled(this)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val IMMEDIATE = 38493
        private const val PERIODIC = 38494
        internal const val FIXTURE = 38495
        internal val storeLease = Mutex()
        private fun preferences(context: Context) = context.getSharedPreferences("synthetic-sync-job", MODE_PRIVATE)
        internal fun destination(context: Context): String? = preferences(context).getString("destination", null)
        internal fun enabled(context: Context): Boolean =
            preferences(context).getBoolean("enabled", destination(context) != null)

        internal fun configure(context: Context, enabled: Boolean, destination: String?) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            preferences(context).edit().putBoolean("enabled", enabled).putString("destination", destination).apply()
            scheduler.cancel(IMMEDIATE)
            scheduler.cancel(PERIODIC)
            if (enabled) {
                ensureRecovery(context)
                trigger(context)
            }
        }

        internal fun ensureRecovery(context: Context) {
            if (!enabled(context)) return
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(PERIODIC)?.isPersisted != true) {
                scheduler.schedule(builder(context, PERIODIC).setPeriodic(15 * 60_000L)
                    .setPersisted(true).build())
            }
        }

        internal fun trigger(context: Context) {
            if (!enabled(context)) return
            ensureRecovery(context)
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(IMMEDIATE) == null) {
                preferences(context).edit().putLong("scheduledElapsed", syncClock()).apply()
                scheduler.schedule(builder(context, IMMEDIATE).setMinimumLatency(2_000)
                    .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
            }
        }

        internal fun fixtureJob(context: Context, slot: String): JobInfo =
            builder(context, FIXTURE).setMinimumLatency(2_000).setExtras(PersistableBundle().apply {
                putString("fixtureSlot", slot)
                putLong("scheduledElapsed", syncClock())
            }).build()

        private fun builder(context: Context, id: Int) =
            JobInfo.Builder(id, ComponentName(context, PreviewSyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
    }
}

/** The normal tracking shell only wakes the explicitly opted-in synthetic store. */
class PreviewResumeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "app.pumping.sync.TRACKING_RESUMED") PreviewSyncJob.trigger(context)
    }
}
