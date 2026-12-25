package app.pumping.sync.preview

import app.pumping.sync.MAX_ORIGIN_LENGTH
import app.pumping.sync.SyncProgress
import org.json.JSONObject

/** Each import written before followup 22 added an origin for good. */
private const val MAX_ORIGINS = 256

internal enum class FreshnessCheck { VERIFIED, RECEIVED, DIFFERENT, CHECKPOINT_REQUIRED }

internal fun SyncProgress.json(): JSONObject = JSONObject()
    .put("dataset", dataset)
    .put("through", JSONObject(through))
    .put("tips", JSONObject(tips))
    .put("checkpoint", checkpoint ?: JSONObject.NULL)
    .put("complete", complete)

internal fun readProgress(raw: JSONObject): SyncProgress {
    val through = raw.getJSONObject("through")
    val tips = raw.getJSONObject("tips")
    require(through.length() <= MAX_ORIGINS && tips.length() <= through.length())
    val positions = through.keys().asSequence().associateWith {
        require(it.length in 1..MAX_ORIGIN_LENGTH)
        through.getLong(it).also { sequence -> require(sequence > 0) }
    }
    val digests = tips.keys().asSequence().associateWith {
        require(it in positions)
        tips.getString(it).also(::requireDigest)
    }
    return SyncProgress(raw.getString("dataset"), positions, digests,
        if (raw.isNull("checkpoint")) null else raw.getString("checkpoint").also(::requireDigest),
        raw.getBoolean("complete"))
}

private fun requireDigest(digest: String) {
    require(digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' })
}
