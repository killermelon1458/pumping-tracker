package app.pumping.scenario

import app.pumping.PumpingApp
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** One synthetic scenario: stable [id] (its folder), owner-facing text, and how its isolated stores are prepared. */
internal class ScenarioSpec(
    val id: String,
    val title: String,
    val summary: String,
    val version: Int,
    val prepare: suspend (app: PumpingApp, anchor: LocalDate, zone: ZoneId) -> JSONObject,
)

internal object ScenarioCatalog {
    val entries: List<ScenarioSpec> = listOf(
        full("full-ml", "Full tracking history · mL, 24-hour", "mL", true),
        full("full-oz", "Full tracking history · oz, 12-hour", "oz", false),
    )

    fun find(id: String?) = entries.firstOrNull { it.id == id }

    private fun full(id: String, title: String, unit: String, clock24: Boolean) = ScenarioSpec(id, title,
        "Six weeks of invented pumps, feeds and Stash: every pump type, split and power sessions, every feed source, " +
            "linked bags, partial withdrawals, transfers, expiry and archived equipment.", FullTrackingDataset.VERSION,
    ) { app, anchor, zone ->
        val result = FullTrackingDataset.generate(app.repository, app.settings,
            FullTrackingDataset.Options(anchor, zone, unit, clock24))
        JSONObject().put("sessions", result.sessions.size).put("feedings", result.feedings.size).put("bags", result.bags.size)
    }

    /** Prepares [spec] in this (scenario) process's stores once; the marker records version, anchor and counts. */
    suspend fun prepare(app: PumpingApp, spec: ScenarioSpec) {
        val stores = requireNotNull(app.scenario) { "Not a scenario process" }
        require(stores.id == spec.id)
        val marker = File(stores.folder, ScenarioFiles.READY)
        if (marker.isFile) return
        val zone = ZoneId.systemDefault()
        val anchor = LocalDate.now(zone).minusDays(1)
        val summary = spec.prepare(app, anchor, zone)
        val partial = File(stores.folder, "${ScenarioFiles.READY}.partial")
        partial.writeText(JSONObject().put("scenario", spec.id).put("version", spec.version).put("anchor", anchor.toString())
            .put("zone", zone.id).put("summary", summary).toString())
        check(partial.renameTo(marker))
    }

    fun marker(folder: File): JSONObject? =
        File(folder, ScenarioFiles.READY).takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
}
