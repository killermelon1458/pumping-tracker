package app.pumping

import org.json.JSONObject

/** Remove fields introduced in v7 when deriving fixtures for older readers. */
internal fun JSONObject.asHistoricalBackup(version: Int): JSONObject = apply {
    require(version in 1..6)
    put("version", version)
    remove("sync_business")
    optJSONArray("bags")?.let { bags ->
        for (i in 0 until bags.length()) bags.getJSONObject(i).remove("originId")
    }
}
