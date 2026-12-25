package app.pumping.ui.review

import app.pumping.data.*
import app.pumping.domain.Volume
import app.pumping.sync.*
import app.pumping.ui.bagLabel
import app.pumping.ui.clock
import app.pumping.ui.dateTime
import app.pumping.ui.quantity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONObject

/*
 * The words of conflict review (docs/gui/CONFLICT_REVIEW.md): record names, reasons and field values from stored rows.
 * No Compose here, so every sentence is unit tested.
 */

enum class ReviewKind { EDITS, EDIT_OR_DELETE, ROUTINE, CHOICES, DUPLICATE_RECORDS, DUPLICATE_WITHDRAWAL, BAG_NUMBER, OVERDRAWN, ALLOCATION, BACKUP, RESTORE }

internal val ReviewData.kind: ReviewKind get() = when {
    data.optString("reviewReason") == "IMPORT" -> ReviewKind.BACKUP
    data.optString("reviewReason") == "RESTORE" -> ReviewKind.RESTORE
    conflict.kind == "RESOLUTION" -> ReviewKind.CHOICES
    conflict.kind == "DELETE_EDIT" -> ReviewKind.EDIT_OR_DELETE
    conflict.kind == "INVENTORY" -> ReviewKind.OVERDRAWN
    conflict.kind == "ALLOCATION" -> ReviewKind.ALLOCATION
    conflict.kind == "SEMANTIC" -> when (data.optString("table")) {
        "movements" -> ReviewKind.DUPLICATE_WITHDRAWAL
        "bags" -> ReviewKind.BAG_NUMBER
        else -> ReviewKind.DUPLICATE_RECORDS
    }
    versions.any { v -> v.rows.values.any { it.table == "session_phases" } } && subjects.size == 1 -> ReviewKind.ROUTINE
    else -> ReviewKind.EDITS
}

internal fun noun(table: String) = when (table) {
    "sessions" -> "pump"; "feedings" -> "feed"; "bags" -> "bag"; "pump_profiles" -> "saved pump"
    "formula_profiles" -> "formula"; "shared_journey" -> "journey"; "movements" -> "withdrawal"; else -> "record"
}
internal fun nouns(table: String, count: Int) = "$count ${noun(table)}${if (count == 1) "" else "s"}"
internal fun String.capital() = replaceFirstChar(Char::uppercase)
internal val String.table get() = substringBefore('/')
internal fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key)
internal fun JSONObject.number(key: String): Long? = if (isNull(key)) null else optLong(key)

/** Records as one version would leave them: the current ones with [changes] applied. Parsed once, then indexed. */
internal class Records(val current: Map<String, SyncRow>, val changes: Map<String, SyncRow> = emptyMap()) {
    private val parsed = HashMap<String, JSONObject?>()
    private val tables = HashMap<String, List<JSONObject>>()
    fun row(token: String): JSONObject? = parsed.getOrPut(token) { (if (token in changes) changes[token] else current[token])?.value?.let(::JSONObject) }
    fun find(table: String, id: String?): JSONObject? = id?.let { row(recordToken(table, it)) }
    private fun all(table: String): List<JSONObject> = tables.getOrPut(table) {
        (current.keys.filter { it.table == table } + changes.keys.filter { it.table == table && it !in current }).mapNotNull(::row)
    }
    private val phases by lazy { all("session_phases").groupBy { it.getString("sessionId") } }
    private val bags by lazy { all("bags").groupBy { it.text("sourceSession") } }
    private val taken by lazy { all("feeding_withdrawals").filter { it.isNull("reversedAt") }.groupBy { it.text("feedingId") } }
    private val ledger by lazy { all("movements").groupBy { it.getString("bagId") } }
    fun phases(session: String) = phases[session].orEmpty().sortedBy { it.getInt("position") }
    fun linkedBags(session: String) = bags[session].orEmpty().sortedWith(compareBy({ it.getInt("number") }, { it.getLong("stored") }, { it.getString("location") }))
    fun withdrawals(feeding: String) = taken[feeding].orEmpty().sortedBy { it.getLong("time") }
    fun movements(bag: String) = ledger[bag].orEmpty().sortedBy { it.getLong("time") }
    fun remaining(bag: String) = movements(bag).sumOf { it.getLong("delta") }
    fun allBags() = all("bags")
}

/** One stored value of a record: [raw] decides equality; [exact] replaces [text] when different values read the same. */
class ReviewField(val key: String, val label: String, val raw: Any?, val text: String, val exact: String = text)

internal class ReviewText(val s: Settings, private val records: Map<String, SyncRow>, val peerName: String? = null) {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val bags by lazy {
        records.filterKeys { it.table == "bags" }.values.mapNotNull { r -> r.value?.let(::JSONObject) }.map(::bagOf)
    }
    private fun bagOf(j: JSONObject) = Bag(j.getString("id"), j.getInt("number"), j.getLong("stored"), j.getLong("initial"),
        j.getString("location"), j.getLong("expires"), originId = j.optString("originId"))

    fun amount(v: Long) = quantity(v, s)
    private fun exactAmount(v: Long) = "${Volume.format(v, s.displayUnit, 5)} ${s.displayUnit}"
    fun exactTime(t: Long) = Instant.ofEpochMilli(t).atZone(zone).let { z ->
        val seconds = if (s.clock24) "HH:mm:ss" else "h:mm:ss a"
        z.format(DateTimeFormatter.ofPattern("d MMM yyyy")) + " · " + z.format(DateTimeFormatter.ofPattern(if (t % 1000 == 0L) seconds else seconds.replace("ss", "ss.SSS")))
    }
    private fun date(text: String) = runCatching { LocalDate.parse(text).format(DateTimeFormatter.ofPattern("d MMM yyyy")) }.getOrDefault(text)

    /** "20 min", or with seconds when [exact] or when whole minutes would hide some. */
    fun duration(seconds: Long): String {
        val h = seconds / 3600; val m = seconds % 3600 / 60; val sec = seconds % 60
        return listOfNotNull(if (h > 0) "$h h" else null, if (m > 0 || (h == 0L && sec == 0L)) "$m min" else null, if (sec > 0) "$sec s" else null).joinToString(" ")
    }

    /** "Bag #4", with the origin suffix the Stash tab uses when two bags share a number. */
    fun bag(j: JSONObject?): String = if (j == null) "Bag" else {
        val b = bagOf(j)
        "Bag " + if (bags.any { it.id == b.id && it.number == b.number }) bagLabel(b, bags) else "#${b.number}"
    }

    private fun typeName(table: String, j: JSONObject?) = when (table) {
        "sessions" -> if (j?.text("powerStatus") == "POWER") "Power pump" else "Pump"
        "shared_journey" -> "Journey and goal"
        else -> noun(table).capital()
    }

    /** Type and the one fact that identifies the record: "Pump · 16 Dec 2026 · 07:00", "Bag #4", "Saved pump · Wearable". */
    fun title(token: String, r: Records): String {
        val j = r.row(token); val table = token.table
        if (j == null) return typeName(table, null)
        return when (table) {
            "sessions", "feedings" -> "${typeName(table, j)} · started ${dateTime(j.getLong("start"), s)}"
            "bags" -> bag(j)
            "pump_profiles" -> "Saved pump · ${j.getString("nickname")}"
            "formula_profiles" -> "Formula · ${j.getString("name")}"
            else -> typeName(table, j)
        }
    }

    /** What else helps to recognize it. */
    fun context(token: String, r: Records): String {
        val j = r.row(token) ?: return ""
        return when (token.table) {
            "sessions" -> listOfNotNull(amount(j.getLong("volume")), duration(j.getLong("activeSeconds")), pumpName(j.text("pumpProfileId"), r))
            "feedings" -> listOfNotNull(amount(j.getLong("total")), source(j.getString("source")), j.text("formulaName")?.ifBlank { null })
            "bags" -> listOf(amount(j.getLong("initial")), j.getString("location"), "stored ${dateTime(j.getLong("stored"), s)}")
            "pump_profiles" -> listOfNotNull(pumpType(j), listOf(j.getString("brand"), j.getString("model")).filter(String::isNotBlank).joinToString(" ").ifBlank { null })
            "formula_profiles" -> listOf(j.getString("brand"), j.getString("variant")).filter(String::isNotBlank)
            "shared_journey" -> listOf(j.getString("name")).filter(String::isNotBlank)
            else -> emptyList()
        }.joinToString(" · ")
    }

    /** One line that names a record anywhere in an outcome. */
    fun line(token: String, r: Records): String = listOf(title(token, r), when (token.table) {
        "sessions" -> r.row(token)?.let { amount(it.getLong("volume")) }
        "feedings" -> r.row(token)?.let { amount(it.getLong("total")) }
        "bags" -> r.row(token)?.let { "${amount(it.getLong("initial"))} · ${it.getString("location")}" }
        else -> null
    }).filterNotNull().joinToString(" · ")

    private fun pumpName(id: String?, r: Records) = id?.let { r.find("pump_profiles", it)?.getString("nickname") ?: "A pump that is no longer saved" }
    private fun pumpType(j: JSONObject): String = runCatching { PumpType.valueOf(j.getString("type")) }.getOrNull()
        ?.let { if (it == PumpType.OTHER) j.optString("customType").ifBlank { it.label } else it.label } ?: j.getString("type")
    private fun source(name: String) = runCatching { FeedingSource.valueOf(name).label }.getOrDefault(name)
    private fun yesNo(j: JSONObject, key: String) = if (j.optInt(key) != 0) "Yes" else "No"

    fun kindOfWithdrawal(kind: String) = if (kind == "Other") "Other use" else kind

    private fun phase(j: JSONObject) = "${if (j.getString("kind") == "PUMP") "Pump" else "Rest"} ${duration(j.getLong("seconds"))}"

    private class Fields(val j: JSONObject, val text: ReviewText) {
        val list = mutableListOf<ReviewField>(); val used = mutableSetOf("id", "created", "updated", "revision")
        fun add(key: String, label: String, value: String, exact: String = value, raw: Any? = j.opt(key)) {
            used += key; list += ReviewField(key, label, raw.toString(), value.ifBlank { "None" }, exact.ifBlank { "None" })
        }
        fun time(key: String, label: String) = j.number(key).let { t -> add(key, label, t?.let { dateTime(it, text.s) } ?: "Not recorded", t?.let(text::exactTime) ?: "Not recorded") }
        /** Left out unless some version has it: absent halves and sources would only add noise. */
        fun amount(key: String, label: String) = j.number(key).let { v -> add(key, label, v?.let(text::amount) ?: NONE, v?.let(text::exactAmount) ?: NONE) }
    }

    /** Every stored value of the record, labelled. A column without its own label is still listed (rule 2). */
    fun fields(token: String, r: Records): List<ReviewField> {
        val j = r.row(token) ?: return emptyList()
        val id = j.optString("id")
        val f = Fields(j, this)
        when (token.table) {
            "sessions" -> {
                f.amount("volume", "Amount"); f.amount("left", "Left"); f.amount("right", "Right")
                f.time("start", "Start"); f.time("end", if (j.optInt("elapsedKnown", 1) != 0) "End" else "End (estimated)")
                f.add("elapsedKnown", "End time", if (j.optInt("elapsedKnown", 1) != 0) "Recorded" else "Estimated")
                f.add("activeSeconds", "Pumping time", duration(j.getLong("activeSeconds")))
                val phases = r.phases(id)
                phases.forEachIndexed { i, p -> f.list += ReviewField("phase$i", "Interval ${i + 1}", p.getString("kind") + p.getLong("seconds"), phase(p)) }
                f.add("pumpProfileId", "Pump used", pumpName(j.text("pumpProfileId"), r) ?: NONE)
                f.add("powerStatus", "Type", when (j.getString("powerStatus")) { "POWER" -> "Power pump"; "NORMAL" -> "Regular pump"; else -> "Not specified" })
                f.add("breastfedBefore", "Breastfed before", when (j.getString("breastfedBefore")) { "YES" -> "Yes"; "NO" -> "No"; else -> "Not specified" })
                f.add("mode", "Logged with", if (j.getString("mode") == "MANUAL") "Manual entry" else "Timer")
                f.add("notes", "Notes", j.getString("notes"))
                val linked = r.linkedBags(id)
                f.list += ReviewField("bags", "Stash bags", linked.map { it.getString("id") }.toString(),
                    if (linked.isEmpty()) NONE else linked.joinToString("\n") { "${bag(it)} · ${amount(it.getLong("initial"))}" })
            }
            "feedings" -> {
                f.amount("total", "Amount")
                f.add("source", "Source", source(j.getString("source")))
                f.amount("breastMilk", "Breast milk"); f.amount("formula", "Formula amount")
                f.add("formulaName", "Formula", j.getString("formulaName"))
                f.add("formulaProfileId", "Saved formula", j.text("formulaProfileId")?.let { r.find("formula_profiles", it)?.getString("name") ?: "One that is no longer saved" } ?: NONE)
                f.time("start", "Start"); f.time("end", "End")
                f.add("breastfeeding", "Breastfeeding", yesNo(j, "breastfeeding")); f.amount("breastfeedingVolume", "Breastfeeding amount")
                f.add("notes", "Notes", j.getString("notes"))
                val taken = r.withdrawals(id)
                f.list += ReviewField("taken", "Taken from Stash", taken.map { it.getString("id") + it.getLong("amount") + it.text("bagId") }.toString(),
                    if (taken.isEmpty()) NONE else taken.joinToString("\n") { "${amount(it.getLong("amount"))} from bag #${it.getInt("bagNumber")}" })
            }
            "bags" -> {
                f.add("number", "Bag number", "#${j.getInt("number")}")
                f.amount("initial", "Amount stored")
                r.remaining(id).let { f.list += ReviewField("remaining", "Remaining", it, amount(it), exactAmount(it)) }
                f.add("location", "Location", j.getString("location"))
                f.time("stored", "Stored"); f.time("expires", "Estimated expiry")
                f.add("sourceSession", "From pump", j.text("sourceSession")?.let { p -> r.find("sessions", p)?.let { "Started ${dateTime(it.getLong("start"), s)}" } ?: "A pump that no longer exists" } ?: NONE)
                f.add("notes", "Notes", j.getString("notes"))
                f.used += "originId" // Which installation created it: bookkeeping, shown through the bag label.
            }
            "pump_profiles" -> {
                f.add("nickname", "Name", j.getString("nickname")); f.add("type", "Type", pumpType(j)); f.add("customType", "Custom type", j.getString("customType"))
                f.add("brand", "Brand", j.getString("brand")); f.add("model", "Model", j.getString("model"))
                f.add("archived", IN_LIST, if (j.optInt("archived") != 0) HIDDEN else "Yes"); f.add("notes", "Notes", j.getString("notes"))
            }
            "formula_profiles" -> {
                f.add("name", "Name", j.getString("name")); f.add("brand", "Brand", j.getString("brand")); f.add("variant", "Variant", j.getString("variant"))
                f.add("archived", IN_LIST, if (j.optInt("archived") != 0) HIDDEN else "Yes"); f.add("notes", "Notes", j.getString("notes"))
            }
            "shared_journey" -> {
                f.add("name", "Name", j.getString("name")); f.add("start", "Goal start", date(j.getString("start"))); f.add("end", "Goal end", date(j.getString("end")))
            }
        }
        j.keys().asSequence().filter { it !in f.used }.sorted().toList().forEach { f.add(it, "Other detail ($it)", j.opt(it).toString()) }
        return f.list
    }

    /** Origin labels, distinct for every version (docs/gui/CONFLICT_REVIEW.md §3). */
    fun origins(versions: List<ReviewVersion>): List<String> {
        val others = versions.filter { it.origin == ReviewOrigin.OTHER_DEVICE }.map { it.device }.distinct()
        val names = versions.map { v -> when (v.origin) {
            ReviewOrigin.THIS_DEVICE -> "This device"
            ReviewOrigin.OTHER_DEVICE -> if (others.size == 1) otherDevice else "Other device ${others.indexOf(v.device) + 1}"
            ReviewOrigin.NOW -> "On this device now"
            ReviewOrigin.BACKUP -> "Backup"
            ReviewOrigin.UNKNOWN -> null
        } }
        // Two versions from one device, or an unproven one: neutral letters for all of them rather than a half-true pair.
        return if (names.any { it == null } || names.distinct().size < names.size) versions.indices.map { "Version ${'A' + it}" } else names.map { it!! }
    }

    fun recordOrigins(tokens: List<String>, logged: Map<String, ReviewOrigin>): List<String> {
        val names = tokens.map { when (logged[it]) { ReviewOrigin.THIS_DEVICE -> "This device"; ReviewOrigin.OTHER_DEVICE -> otherDevice; else -> null } }
        return if (names.any { it == null } || names.distinct().size < names.size) tokens.indices.map { "Record ${'A' + it}" } else names.map { it!! }
    }

    val otherDevice: String get() = peerName?.trim()?.ifEmpty { null } ?: "Other device"

    companion object {
        const val NONE = "None"
        const val IN_LIST = "In your list"
        const val HIDDEN = "No, hidden (archived)"
    }
}

/** One item of the list: a review, with the others that belong to the same disagreement (§2). */
class ReviewItem(
    val review: ReviewData, val linked: List<ReviewData>,
    val title: String, val context: String, val reason: String, val effect: String?,
) {
    val id get() = review.conflict.id
    val held get() = review.bags.isNotEmpty()
    fun covers(conflict: String) = id == conflict || linked.any { it.conflict.id == conflict }
}

/** The records of a review as they are identified: the current ones, else the first version that has them. */
internal fun ReviewData.identity(records: Map<String, SyncRow>, token: String): Records =
    if (token in records) Records(records)
    else Records(records, versions.firstOrNull { it.rows[token]?.value != null }?.rows.orEmpty())

internal fun reviewItems(set: ReviewSet, text: ReviewText): List<ReviewItem> {
    // A competing resolution and the version reviews of the same record are one disagreement: settling one settles all.
    val absorbed = mutableSetOf<String>()
    val linked = set.reviews.filter { it.kind == ReviewKind.CHOICES }.associate { main ->
        main.conflict.id to set.reviews.filter { it !== main && it.conflict.id !in absorbed && it.conflict.kind in listOf("STRUCTURAL", "DELETE_EDIT", "RESOLUTION") &&
            !it.data.has("reviewReason") && it.subjects.isNotEmpty() && it.subjects == main.subjects && main.conflict.id !in absorbed }
            .also { found -> absorbed += found.map { it.conflict.id } }
    }
    return set.reviews.filter { it.conflict.id !in absorbed }.map { item(it, linked[it.conflict.id].orEmpty(), set.records, text) }
        .sortedWith(compareBy({ !it.held }, { it.title }))
}

private fun item(review: ReviewData, linked: List<ReviewData>, records: Map<String, SyncRow>, t: ReviewText): ReviewItem {
    val now = Records(records)
    val subject = if (review.versions.isEmpty()) orderedSubjects(review).firstOrNull() else review.subjects.firstOrNull()
    val table = subject?.table.orEmpty()
    val name = noun(table)
    val r = subject?.let { review.identity(records, it) } ?: now
    val movements = review.data.optJSONArray("rows")?.let { a -> (0 until a.length()).map(a::getJSONObject) }.orEmpty()
        .filter { it.optString("table") == "movements" }.map { it.getJSONObject("value") }
    val many = review.subjects.size > 1
    var title = subject?.let { t.title(it, r) } ?: "Record"
    var context = subject?.let { t.context(it, r) }.orEmpty()
    val reason = when (review.kind) {
        ReviewKind.EDITS -> "Two devices have different details for this $name."
        ReviewKind.EDIT_OR_DELETE -> "One device changed this $name. Another deleted it."
        ReviewKind.ROUTINE -> if (sameContent(review, records, t)) "Reported as different, but both versions are the same." else "Two devices have different intervals for this pump."
        ReviewKind.CHOICES -> "This was settled differently on two devices."
        ReviewKind.DUPLICATE_RECORDS -> {
            val duplicate = review.data.opt("reasons").toString().contains("duplicate")
            title = if (duplicate) "Two similar ${name}s · started ${dateTime(r.row(subject!!)!!.getLong("start"), t.s)}" else "Two overlapping ${name}s · started ${dateTime(r.row(subject!!)!!.getLong("start"), t.s)}"
            context = orderedSubjects(review).joinToString(" and ") { k -> r.row(k)!!.let { t.amount(it.getLong(if (table == "sessions") "volume" else "total")) } }
            if (duplicate) "This may be one $name logged twice." else "These two ${name}s were recorded at the same time."
        }
        ReviewKind.DUPLICATE_WITHDRAWAL -> {
            context = movements.joinToString(" and ") { "${t.amount(-it.getLong("delta"))} taken at ${clock(it.getLong("time"), t.s)}" } + " · " + t.kindOfWithdrawal(movements.first().getString("kind"))
            title = "Two similar withdrawals · $title"
            "This may be one withdrawal logged twice."
        }
        ReviewKind.BAG_NUMBER -> {
            val rows = orderedSubjects(review).map { r.row(it)!! }
            val same = rows.map { it.getInt("number") }.distinct().size == 1
            title = if (same) "Two bags numbered #${rows[0].getInt("number")}" else "Two similar bags · #${rows[0].getInt("number")} and #${rows[1].getInt("number")}"
            context = rows.joinToString(" and ") { "${t.amount(it.getLong("initial"))} ${it.getString("location")}" }
            if (review.data.opt("reasons").toString().contains("duplicate")) "This may be one bag logged twice." else "Two different bags have the same number."
        }
        ReviewKind.OVERDRAWN -> {
            context = "Stored ${t.amount(review.data.getLong("initial"))}"
            val short = -review.data.getLong("balance")
            if (short > 0) "${t.amount(short)} more was taken than this bag held." else "At one point, more was taken than this bag held."
        }
        ReviewKind.ALLOCATION -> {
            val stored = now.linkedBags(recordId(subject!!)).sumOf { it.getLong("initial") }
            "Its bags hold ${t.amount(stored)}, more than the ${t.amount(r.row(subject)!!.getLong("volume"))} pumped."
        }
        ReviewKind.BACKUP -> if (many) "From an imported backup. Its copies of these records differ from yours." else "From an imported backup. Its copy of this $name differs from yours."
        ReviewKind.RESTORE -> if (many) "From an imported backup. It has records that you deleted." else "From an imported backup. It has this $name, which you deleted."
    }
    if (many && review.kind in listOf(ReviewKind.BACKUP, ReviewKind.RESTORE, ReviewKind.EDITS, ReviewKind.EDIT_OR_DELETE, ReviewKind.CHOICES)) {
        title = "${review.subjects.size} records" + if (review.kind == ReviewKind.BACKUP || review.kind == ReviewKind.RESTORE) " from a backup" else " changed together"
        context = review.subjects.groupBy { it.table }.entries.joinToString(", ") { (k, v) -> nouns(k, v.size) }
    }
    val held = review.bags.mapNotNull { now.find("bags", it) }
    val effect = when {
        held.size == 1 -> "${t.bag(held[0])} is on hold until you decide."
        held.isNotEmpty() -> "${held.size} bags are on hold until you decide."
        else -> null
    }
    return ReviewItem(review, linked, title, context, reason, effect)
}

/** Whether every version leaves exactly the same values (a false review, PT-0032). */
internal fun sameContent(review: ReviewData, records: Map<String, SyncRow>, t: ReviewText): Boolean {
    if (review.versions.size < 2) return false
    fun values(v: ReviewVersion) = (review.subjects + review.versions.flatMap { it.rows.keys }).distinct().map { k -> Records(records, v.rows).row(k)?.apply {
        listOf("created", "updated", "revision").forEach(::remove) }?.let(::stableJson) }
    return review.versions.map(::values).distinct().size == 1
}
