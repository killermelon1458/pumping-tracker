package app.pumping.observability

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import app.pumping.BuildConfig
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class Observation {
    APP_START, DATABASE_OPEN, UNCAUGHT_ERROR, ACTION_ERROR, BACKUP_IMPORT, BACKUP_ERROR, REMINDER_RECEIVER,
    IP_EXCHANGE, DIRECT_EXCHANGE, ROUTE_SKIPPED, ROUTE_FALLBACK, LOGICAL_EXCHANGE,
    NSD_DISCOVERY, DIRECT_DISCOVERY, DIRECT_GROUP, RELAY_SEND, RELAY_POLL,
    SYNC_GROUP, CHECKPOINT, LAB_FOREGROUND, SECURE_ACCEPTANCE, SECURE_RELAY_CYCLE, SECURE_BACKGROUND_SYNC,
    PREVIEW_LOCAL_COMMIT, PREVIEW_OUTBOX_READY, PREVIEW_SCHEDULE, PREVIEW_CONNECT,
    PREVIEW_EXCHANGE, PREVIEW_AUTHENTICATE, PREVIEW_APPLY, PREVIEW_UI_UPDATE, PREVIEW_RECEIPT, RELAY_ACK, RELAY_CUSTODY_TO_RECEIPT, PREVIEW_JOB_DELAY, PREVIEW_RECONCILIATION, PREVIEW_TRIGGER,
    PREVIEW_LIFECYCLE, PREVIEW_PAIRING, PREVIEW_RELAY_ACTIVATION, PREVIEW_LISTENER, PREVIEW_STORE_OPEN,
    RELAY_ELIGIBILITY, RELAY_ROUTE_ENROLLMENT, RELAY_IDENTITY, RELAY_PEER_ROUTE
}

enum class ResultCode {
    STARTED, SUCCESS, FAILURE, UNAVAILABLE, PERMISSION, BUSY, TIMEOUT, DISCONNECTED,
    INVALID, CANCELLED, SKIPPED, PENDING, DUPLICATE, QUEUED, EMPTY, BACKGROUND, FOREGROUND
}

enum class PathKind { IP, WIFI_DIRECT, ARQS }
enum class AddressFamily { IPV4, IPV6 }

/** The recording boundary accepts no free text, IDs, addresses, exceptions, or payloads. */
data class ObservationEvent(
    val operation: Observation,
    val result: ResultCode,
    val path: PathKind? = null,
    val family: AddressFamily? = null,
    val durationMs: Long? = null,
    val bytes: Int? = null,
    val fromPath: PathKind? = null,
)

class LocalObservability(context: Context, val engineeringBuild: Boolean = BuildConfig.CONNECTION_ANALYTICS) {
    enum class Stream { DIAGNOSTICS, CONNECTIONS }
    enum class TestScope { SYNTHETIC_SYNC, TRANSPORT_LAB, TRACKING_INTERFACE }

    private val preferences = context.getSharedPreferences("local-observability", Context.MODE_PRIVATE)
    private val diagnosticsState = MutableStateFlow(preferences.getBoolean("verbose", false))
    val verbose = diagnosticsState.asStateFlow()
    private val analyticsState = MutableStateFlow(engineeringBuild && preferences.getBoolean("connection", true))
    val analytics = analyticsState.asStateFlow()
    private val lock = ReentrantLock()
    private val diagnostics by lazy { LocalJournal(File(context.noBackupFilesDir, "diagnostics.json"), false) }
    private val connections by lazy { LocalJournal(File(context.noBackupFilesDir, "connection-metrics.json"), true) }
    private val testJournals by lazy { TestScope.entries.associateWith {
        LocalJournal(File(context.noBackupFilesDir, "test-${it.name.lowercase(java.util.Locale.ROOT)}.json"), true)
    } }
    private val writer = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(64))
    private val droppedDiagnostic = AtomicLong()
    private val droppedConnection = AtomicLong()
    private val diagnosticEpoch = AtomicLong()
    private val connectionEpoch = AtomicLong()

    fun setVerbose(enabled: Boolean) {
        diagnosticsState.value = enabled
        preferences.edit().putBoolean("verbose", enabled).apply()
    }

    fun setAnalytics(enabled: Boolean) = lock.withLock {
        if (!engineeringBuild) return
        connectionEpoch.incrementAndGet()
        analyticsState.value = enabled
        preferences.edit().putBoolean("connection", enabled).apply()
    }

    fun diagnostic(operation: Observation, result: ResultCode, critical: Boolean = false) {
        if (critical || verbose.value) record(Stream.DIAGNOSTICS, ObservationEvent(operation, result))
    }

    fun connection(event: ObservationEvent) {
        if (analytics.value) record(Stream.CONNECTIONS, event)
        if (verbose.value) record(Stream.DIAGNOSTICS, event)
    }

    fun testObserver(scope: TestScope): (ObservationEvent) -> Unit = { event ->
        if (analytics.value) record(Stream.CONNECTIONS, event, scope)
        if (verbose.value) record(Stream.DIAGNOSTICS, event)
    }

    fun testReport(scope: TestScope, state: JSONObject): String = lock.withLock {
        val journal = testJournals.getValue(scope)
        journal.snapshot()
            .put("schema", 1)
            .put("scope", scope.name)
            .put("build", BuildConfig.VERSION_NAME)
            .put("versionCode", BuildConfig.VERSION_CODE)
            .put("package", BuildConfig.APPLICATION_ID)
            .put("api", Build.VERSION.SDK_INT)
            .put("exportedAt", Instant.now().toString())
            .put("enabled", analytics.value)
            .put("summary", journal.summary())
            .put("omittedSinceProcessStart", droppedConnection.get())
            .put("state", state)
            .toString(2)
    }

    /** Best effort before the previous crash handler terminates the process. */
    fun recordCrash() {
        if (!lock.tryLock()) return
        try {
            runCatching { diagnostics.add(ObservationEvent(Observation.UNCAUGHT_ERROR, ResultCode.FAILURE)) }
        } finally {
            lock.unlock()
        }
    }

    private fun journal(stream: Stream) = if (stream == Stream.DIAGNOSTICS) diagnostics else connections
    private fun epoch(stream: Stream) = if (stream == Stream.DIAGNOSTICS) diagnosticEpoch else connectionEpoch
    private fun omitted(stream: Stream) = if (stream == Stream.DIAGNOSTICS) droppedDiagnostic else droppedConnection

    private fun record(stream: Stream, event: ObservationEvent, scope: TestScope? = null) {
        val generation = epoch(stream).get()
        try {
            writer.execute {
                lock.withLock {
                    if (epoch(stream).get() != generation || stream == Stream.CONNECTIONS && !analytics.value) return@withLock
                    runCatching {
                        journal(stream).add(event)
                        scope?.let { testJournals.getValue(it).add(event) }
                    }.onFailure { omitted(stream).incrementAndGet() }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            omitted(stream).incrementAndGet()
        }
    }

    fun clear(stream: Stream) = lock.withLock {
        epoch(stream).incrementAndGet()
        journal(stream).clear()
        if (stream == Stream.CONNECTIONS) testJournals.values.forEach(LocalJournal::clear)
        omitted(stream).set(0)
    }

    fun export(stream: Stream, out: OutputStream) {
        val snapshot = lock.withLock {
            journal(stream).snapshot()
                .put("schema", 1)
                .put("build", BuildConfig.VERSION_NAME)
                .put("api", Build.VERSION.SDK_INT)
                .put("exportedAt", Instant.now().toString())
                .put("enabled", if (stream == Stream.DIAGNOSTICS) verbose.value else analytics.value)
                .put("omittedSinceProcessStart", omitted(stream).get())
                .put("summary", if (stream == Stream.CONNECTIONS) journal(stream).summary() else "Application diagnostics")
                .toString(2)
        }
        out.write(snapshot.toByteArray(Charsets.UTF_8))
    }

    fun connectionSummary(): String = lock.withLock { connections.summary() }
}

internal class LocalJournal(
    file: File,
    private val aggregate: Boolean,
    private val now: () -> Instant = Instant::now,
    private val detailLimit: Int = 256,
) {
    private val disk = AtomicFile(file)
    private fun load(): JSONObject = try {
        if (disk.baseFile.length() > MAX_BYTES) JSONObject()
        else JSONObject(String(disk.readFully(), Charsets.UTF_8))
    } catch (_: Exception) {
        JSONObject()
    }

    fun add(event: ObservationEvent) {
        val time = now()
        val state = load()
        val stored = state.optJSONArray("events") ?: JSONArray()
        val oldest = time.minusSeconds(DETAIL_DAYS * 86_400L).epochSecond
        val retained = (0 until stored.length()).mapNotNull(stored::optJSONObject)
            .filter { it.optLong("epochMinute") * 60 >= oldest }
        val row = JSONObject()
            .put("epochMinute", time.epochSecond / 60)
            .put("operation", event.operation.name)
            .put("result", event.result.name)
        event.path?.let { row.put("transport", it.name) }
        event.fromPath?.let { row.put("fromTransport", it.name) }
        event.family?.let { row.put("family", it.name) }
        val duration = event.durationMs?.coerceIn(0L, 86_400_000L)
        duration?.let { row.put("durationMs", it) }
        event.bytes?.let { row.put("bytes", it.coerceIn(0, 32 * 1024 * 1024)) }
        val detail = (retained + row).takeLast(detailLimit)
        state.put("events", JSONArray(detail))
        state.put("omittedDetails", state.optLong("omittedDetails") + stored.length() + 1 - detail.size)
        if (aggregate) aggregate(state, event, duration, time)
        val bytes = state.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= MAX_BYTES)
        val stream = disk.startWrite()
        try {
            stream.write(bytes)
            disk.finishWrite(stream)
        } catch (failure: Exception) {
            disk.failWrite(stream)
            throw failure
        }
    }

    private fun aggregate(state: JSONObject, event: ObservationEvent, duration: Long?, time: Instant) {
        val days = state.optJSONObject("daily") ?: JSONObject()
        val day = time.atOffset(ZoneOffset.UTC).toLocalDate()
        val cutoff = day.minusDays(AGGREGATE_DAYS - 1).toString()
        days.keys().asSequence().toList().filter { it < cutoff }.forEach(days::remove)
        val current = days.optJSONObject(day.toString()) ?: JSONObject()
        val route = if (event.fromPath != null) "${event.fromPath.name}→${event.path?.name ?: "NONE"}"
            else event.path?.name ?: "NONE"
        val key = "${event.operation.name}/$route/${event.result.name}"
        val actualKey = if (current.has(key) || current.length() < 48) key else "OTHER"
        val counts = current.optJSONArray(actualKey) ?: JSONArray(listOf(0, 0, 0, 0, 0, 0, 0))
        counts.put(0, counts.optLong(0) + 1)
        counts.put(1, counts.optLong(1) + (event.bytes ?: 0).coerceIn(0, 32 * 1024 * 1024))
        if (duration != null) {
            val bin = when {
                duration < 100 -> 2
                duration < 500 -> 3
                duration < 2_000 -> 4
                duration < 5_000 -> 5
                else -> 6
            }
            counts.put(bin, counts.optLong(bin) + 1)
        }
        current.put(actualKey, counts)
        days.put(day.toString(), current)
        state.put("daily", days)
        state.put("aggregateColumns", JSONArray(listOf("count", "bytes", "lt100ms", "100to499ms", "500to1999ms", "2000to4999ms", "ge5000ms")))
    }

    fun summary(): String {
        val days = snapshot().optJSONObject("daily") ?: return "No connection observations recorded."
        val totals = sortedMapOf<String, Long>()
        for (day in days.keys()) {
            val values = days.getJSONObject(day)
            for (key in values.keys()) totals.merge(key, values.getJSONArray(key).getLong(0), Long::plus)
        }
        if (totals.isEmpty()) return "No connection observations recorded."
        return buildString {
            appendLine("Transport observations. Logical exchanges and socket attempts are counted separately.")
            for ((operation, path) in listOf(Observation.IP_EXCHANGE to PathKind.IP,
                Observation.DIRECT_EXCHANGE to PathKind.WIFI_DIRECT)) {
                val matching = totals.filterKeys { it.startsWith("${operation.name}/${path.name}/") }
                val measured = matching.filterKeys {
                    it.substringAfterLast('/') !in setOf("STARTED", "CANCELLED")
                }.values.sum()
                if (measured > 0) {
                    val success = matching["${operation.name}/${path.name}/SUCCESS"] ?: 0
                    appendLine("${path.name} successful attempts $success of $measured finished attempts, excluding cancellations.")
                }
            }
            totals.entries.forEach { (key, count) -> appendLine("${key.replace("/", " · ")} — $count") }
        }.trimEnd()
    }

    fun snapshot(): JSONObject {
        val state = load()
        val time = now()
        val entries = state.optJSONArray("events") ?: JSONArray()
        val cutoff = time.minusSeconds(DETAIL_DAYS * 86_400L).epochSecond / 60
        val kept = (0 until entries.length()).mapNotNull(entries::optJSONObject)
            .filter { it.optLong("epochMinute") >= cutoff }
        state.put("events", JSONArray(kept))
        state.put("omittedDetails", state.optLong("omittedDetails") + entries.length() - kept.size)
        state.put("detailCoverageStart", kept.minOfOrNull { it.getLong("epochMinute") }
            ?.let { Instant.ofEpochSecond(it * 60).toString() } ?: JSONObject.NULL)
        state.put("detailCoverageEnd", kept.maxOfOrNull { it.getLong("epochMinute") }
            ?.let { Instant.ofEpochSecond(it * 60).toString() } ?: JSONObject.NULL)
        val days = state.optJSONObject("daily")
        val dayCutoff = time.atOffset(ZoneOffset.UTC).toLocalDate().minusDays(AGGREGATE_DAYS - 1).toString()
        days?.keys()?.asSequence()?.toList()?.filter { it < dayCutoff }?.forEach(days::remove)
        return state
    }
    fun clear() = disk.delete()

    companion object {
        const val MAX_BYTES = 512 * 1024
        private const val DETAIL_DAYS = 30L
        private const val AGGREGATE_DAYS = 90L
    }
}
