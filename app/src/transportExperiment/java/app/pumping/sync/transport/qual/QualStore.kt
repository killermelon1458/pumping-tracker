package app.pumping.sync.transport.qual

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent qualification results (research only). One JSON object per line in
 * no_backup/qualification/results.jsonl: test, outcome (PASS, FAIL, UNSUPPORTED, CANCELLED, INTERRUPTED),
 * timings and diagnostic fields. A marker file records the test in progress, so a test cut short by process
 * death is recorded as INTERRUPTED on the next start instead of disappearing.
 *
 * Contents: synthetic test metrics only. No addresses, names, tokens, keys or record contents are stored.
 * The lab harness reads the same file over USB (run-as cat), so manual and automated runs share one format.
 */
internal object QualStore {
    private fun folder(context: Context) = File(context.noBackupFilesDir, "qualification").apply { mkdirs() }
    fun resultsFile(context: Context) = File(folder(context), "results.jsonl")
    private fun marker(context: Context) = File(folder(context), "running.json")
    private fun stamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    @Synchronized fun begin(context: Context, test: String, params: JSONObject = JSONObject()): String {
        val id = UUID.randomUUID().toString().take(8)
        marker(context).writeText(JSONObject().put("id", id).put("test", test).put("started", stamp())
            .put("startedWallMs", System.currentTimeMillis()).put("params", params).toString())
        return id
    }

    @Synchronized fun finish(context: Context, id: String, test: String, outcome: String, detail: JSONObject) {
        val row = JSONObject().put("id", id).put("time", stamp()).put("test", test).put("outcome", outcome)
            .put("detail", detail)
        resultsFile(context).appendText(row.toString() + "\n")
        marker(context).takeIf { it.exists() && runCatching { JSONObject(it.readText()).optString("id") }.getOrNull() == id }?.delete()
    }

    /** Records a test left running by a previous process as INTERRUPTED. Returns its name, if any. */
    @Synchronized fun recoverInterrupted(context: Context): String? {
        val file = marker(context)
        if (!file.exists()) return null
        val running = runCatching { JSONObject(file.readText()) }.getOrNull()
        file.delete()
        running ?: return null
        val detail = JSONObject().put("started", running.optString("started"))
            .put("reason", "The app process ended while the test was running (process death, force stop or reboot)")
            .put("params", running.optJSONObject("params") ?: JSONObject())
        resultsFile(context).appendText(JSONObject().put("id", running.optString("id")).put("time", stamp())
            .put("test", running.optString("test")).put("outcome", "INTERRUPTED").put("detail", detail).toString() + "\n")
        return running.optString("test")
    }

    /**
     * Result row written by the woken (sleeping) phone itself after a wake-triggered session: executor, route,
     * power state at the time, and minutes since wake was allowed (the long-idle test). Metrics only.
     */
    @Synchronized fun recordWoken(context: Context, outcome: String, executor: String, transport: String, session: String,
                                  durationMs: Long, armedWallMs: Long) {
        val power = PowerStatus.snapshot(context)
        val detail = JSONObject().put("exec", executor).put("transport", transport).put("durationMs", durationMs)
            .put("saver", power.opt("batterySaver")).put("doze", power.opt("deviceIdle"))
            .put("bucket", power.opt("standbyBucket")).put("plugged", power.opt("plugged"))
            .put("minutesSinceWakeAllowed", if (armedWallMs > 0) (System.currentTimeMillis() - armedWallMs) / 60_000 else JSONObject.NULL)
            .put("session", session.take(400))
        if (outcome != "SUCCESS") detail.put("failure", outcome)
        resultsFile(context).appendText(JSONObject().put("id", UUID.randomUUID().toString().take(8)).put("time", stamp())
            .put("test", "woken-sync").put("outcome", if (outcome == "SUCCESS") "PASS" else "FAIL").put("detail", detail)
            .toString() + "\n")
    }

    fun results(context: Context): List<JSONObject> = resultsFile(context).takeIf { it.exists() }?.readLines()
        ?.mapNotNull { line -> runCatching { JSONObject(line) }.getOrNull() }.orEmpty()

    @Synchronized fun clear(context: Context) {
        resultsFile(context).delete()
        marker(context).delete()
    }

    /** Transport build number, application version and exact source commit of the installed APK. */
    fun build(context: Context): JSONObject = JSONObject()
        .put("transportBuild", app.pumping.ui.DevBuildInfo.transportBuild(context) ?: JSONObject.NULL)
        .put("versionName", app.pumping.BuildConfig.VERSION_NAME).put("versionCode", app.pumping.BuildConfig.VERSION_CODE)
        .put("sourceCommit", app.pumping.ui.DevBuildInfo.transportCommit(context) ?: JSONObject.NULL)

    fun device(): JSONObject = JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
        .put("api", Build.VERSION.SDK_INT).put("release", Build.VERSION.RELEASE)

    /** Copyable plain-text summary: one line per result, newest last. */
    fun summary(context: Context, header: String): String = buildString {
        appendLine(header)
        results(context).takeLast(40).forEach { r ->
            val d = r.optJSONObject("detail") ?: JSONObject()
            val keys = listOf("cycles", "successes", "completeMs", "medianCompleteMs", "medianConnectMs", "fdDelta", "route", "transport",
                "completed", "exec", "minutesSinceWakeAllowed", "reason", "note", "failure", "saver")
                .filter { d.has(it) }.joinToString(" ") { "$it=${d.opt(it)}" }
            appendLine("${r.optString("time")} ${r.optString("test")} ${r.optString("outcome")} $keys".trim())
        }
    }

    /** Full export bundle: device, capability and power snapshot, results, and the wake and battery logs. */
    fun export(context: Context, snapshot: JSONObject): String = JSONObject()
        .put("format", "pumping-transport-qualification/1").put("exported", stamp()).put("build", build(context)).put("device", device())
        .put("snapshot", snapshot).put("results", JSONArray(results(context)))
        .put("wakeLog", JSONArray(logLines(File(context.noBackupFilesDir, "ble-wake.log"))))
        .put("batteryLog", JSONArray(logLines(File(context.noBackupFilesDir, "battery-run.log"))))
        .toString(2)

    private fun logLines(file: File): List<String> = file.takeIf { it.exists() }?.readLines()?.takeLast(400).orEmpty()
}
