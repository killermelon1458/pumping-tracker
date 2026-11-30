package app.pumping.data

import org.json.JSONObject

/** Reject unrecognized schema additions rather than silently losing them during a round trip. */
internal fun validateNativeBackupFields(root: JSONObject, version: Int) {
    fun fields(j: JSONObject, allowed: Set<String>) {
        require(j.keys().asSequence().all { it in allowed }) {
            "Backup contains unsupported fields; use a newer Pumping version. Nothing was imported."
        }
    }
    fields(root, setOf("format", "version", "preferences_snapshot", "deletions", "sessions", "bags",
        "movements", "legacy_records", "legacy_metadata", "legacy_preferences") + (if (version >= 3) setOf("pump_profiles") else emptySet()) + (if (version >= 4) setOf("session_phases") else emptySet()) + (if (version >= 5) setOf("feedings", "formula_profiles", "feeding_withdrawals") else emptySet()) + (if(version>=7)setOf("sync_business") else emptySet()))
    val sessionFields = setOf("id", "start", "end", "activeSeconds", "volume", "left", "right",
        "notes", "mode", "created", "updated") + (if (version >= 2) setOf("breastfedBefore") else emptySet()) +
        (if (version >= 3) setOf("pumpProfileId") else emptySet()) +
        (if (version >= 4) setOf("powerStatus", "elapsedKnown") else emptySet())
    val schemas = mapOf(
        "sessions" to sessionFields,
        "bags" to setOf("id", "number", "stored", "initial", "location", "expires", "notes", "sourceSession") + (if(version>=7)setOf("originId") else emptySet()),
        "movements" to setOf("id", "bagId", "time", "kind", "delta", "notes", "oldLocation", "newLocation"),
        "deletions" to setOf("kind", "id"),
        "legacy_records" to setOf("kind", "id", "json", "projection", "zone"),
        "legacy_metadata" to setOf("id", "json"),
    )
    if (version >= 4) {
        val phases = root.getJSONArray("session_phases")
        require(phases.length() <= 100000)
        for (i in 0 until phases.length()) fields(phases.getJSONObject(i), setOf("id", "sessionId", "position", "kind", "seconds"))
    }
    if (version >= 3) {
        val profiles = root.getJSONArray("pump_profiles")
        require(profiles.length() <= 100000)
        for (i in 0 until profiles.length()) fields(profiles.getJSONObject(i),
            setOf("id", "type", "nickname", "customType", "brand", "model", "notes", "archived"))
    }
    schemas.forEach { (key, schema) ->
        if (root.has(key)) {
            val array = root.getJSONArray(key)
            require(array.length() <= 100000) { "Too many backup records" }
            for (i in 0 until array.length()) fields(array.getJSONObject(i), schema)
        }
    }
    root.optJSONObject("legacy_preferences")?.let { fields(it, setOf("id", "token", "json")) }
}
