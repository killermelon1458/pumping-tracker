package app.pumping.data

import androidx.room.withTransaction
import app.pumping.sync.*
import app.pumping.domain.*
import kotlinx.coroutines.flow.first
import org.json.*

/** Versioned local backup. Conflicting IDs or bag numbers reject the entire import. */
class Backup(private val repo: Repository, private val settings: SettingsStore) {
    internal suspend fun sharedPreview(text: String): SharedImportPreview? {
        if (!repo.sync.localState().linked) return null
        val incoming = withParsedBackup(settings) { temp ->
            Backup(temp, settings).importRecords(text)
            SyncRows.snapshot(temp.db).values.toList()
        }
        return repo.db.withTransaction { repo.importPreview(incoming) }
    }

    private suspend fun parsed(text: String) = withParsedBackup(settings) { temp ->
        Backup(temp, settings).importRecords(text)
        SyncRows.snapshot(temp.db).values.toList()
    }

    /** Everything the import screen shows about [text]. Stores nothing. Fails when the file is not a valid backup. */
    suspend fun preview(text: String): ImportPreview = repo.previewImport(parsed(text),
        merge = { import(text, sharedConfirmed = true, restoreDeleted = it) },
        replace = { import(text, replace = true, replaceConfirmed = true) }, native = true)

    /** Imports [text] and reports what really changed. [approved] is the owner's approval to share the records. */
    suspend fun importMeasured(text: String, replace: Boolean, preferences: Boolean, approved: Boolean, restoreDeleted: Boolean, stamp: String?): ImportEffect =
        repo.measureImport(parsed(text), keep = true) {
            import(text, preferences, replace, replaceConfirmed = replace, sharedConfirmed = approved, restoreDeleted = restoreDeleted, reviewStamp = stamp)
        }

    suspend fun export(): String {
        val current = settings.settings.first()
        val preferences =
            JSONObject()
                .put("inputUnit", current.pumpingInputUnit) // Compatibility projection; explicit workflow values take precedence.
                .put("pumpingInputUnit", current.pumpingInputUnit)
                .put("feedingInputUnit", current.feedingInputUnit)
                .put("stashInputUnit", current.stashInputUnit)
                .put("displayUnit", current.displayUnit)
                .put("dark", current.dark)
                .put("deep", current.deep)
                .put("fridge", current.fridgeDays)
                .put("freezer", current.freezerDays)
                .put("deepDays", current.deepDays)
                .put("savings", current.savingsPerLiter)
                .put("feedingMinutes", current.feedingMinutes)
                .put("feedingReference", current.feedingReference.name)
        return repo.mutate("maintenance") {
            repo.dao.reconcileDeletedLinks()
            repo.dao.synchronizeLegacyReservations()
            JSONObject()
                .put("format", "Pumping")
                .put("version", 7)
                .put("sync_business", repo.syncBusinessSnapshot())
                .put("feedings", JSONArray().apply { repo.feeding.allFeedings().forEach { put(feedingJson(it)) } })
                .put("formula_profiles", JSONArray().apply { repo.feeding.allFormulas().forEach { put(formulaJson(it)) } })
                .put("feeding_withdrawals", JSONArray().apply { repo.feeding.allWithdrawals().forEach { put(withdrawalJson(it)) } })
                .put("preferences_snapshot", preferences)
                .put("session_phases", JSONArray().apply {
                    repo.dao.allPhases().forEach { p -> put(JSONObject().put("id", p.id)
                        .put("sessionId", p.sessionId).put("position", p.position).put("kind", p.kind.name).put("seconds", p.seconds)) }
                })
                .put("pump_profiles", JSONArray().apply {
                    repo.dao.allPumpProfiles().forEach { p -> put(JSONObject()
                        .put("id", p.id).put("type", p.type.name).put("nickname", p.nickname)
                        .put("customType", p.customType).put("brand", p.brand).put("model", p.model)
                        .put("notes", p.notes).put("archived", p.archived)) }
                })
                .put(
                    "deletions",
                    JSONArray().apply {
                        repo.dao.deletions().forEach { d ->
                            put(JSONObject().put("kind", d.kind).put("id", d.id))
                        }
                    },
                )
                .put(
                    "sessions",
                    JSONArray().apply {
                        repo.dao.allSessions().forEach { s ->
                            put(
                                JSONObject()
                                    .put("id", s.id)
                                    .put("start", s.start)
                                    .put("end", s.end)
                                    .put("activeSeconds", s.activeSeconds)
                                    .put("volume", s.volume)
                                    .put("left", s.left ?: JSONObject.NULL)
                                    .put("right", s.right ?: JSONObject.NULL)
                                    .put("notes", s.notes)
                                    .put("mode", s.mode)
                                    .put("created", s.created)
                                    .put("updated", s.updated)
                                    .put("breastfedBefore", s.breastfedBefore.name)
                                    .put("pumpProfileId", s.pumpProfileId ?: JSONObject.NULL)
                                    .put("powerStatus", s.powerStatus.name)
                                    .put("elapsedKnown", s.elapsedKnown)
                            )
                        }
                    },
                )
                .put(
                    "bags",
                    JSONArray().apply {
                        repo.dao.allBags().forEach { b ->
                            put(
                                JSONObject()
                                    .put("id", b.id)
                                    .put("number", b.number)
                                    .put("originId", b.originId)
                                    .put("stored", b.stored)
                                    .put("initial", b.initial)
                                    .put("location", b.location)
                                    .put("expires", b.expires)
                                    .put("notes", b.notes)
                                    .put("sourceSession", b.sourceSession ?: JSONObject.NULL)
                            )
                        }
                    },
                )
                .put(
                    "movements",
                    JSONArray().apply {
                        repo.dao.allMovements().forEach { m ->
                            put(
                                JSONObject()
                                    .put("id", m.id)
                                    .put("bagId", m.bagId)
                                    .put("time", m.time)
                                    .put("kind", m.kind)
                                    .put("delta", m.delta)
                                    .put("notes", m.notes)
                                    .put("oldLocation", m.oldLocation ?: JSONObject.NULL)
                                    .put("newLocation", m.newLocation ?: JSONObject.NULL)
                            )
                        }
                    },
                )
                .put(
                    "legacy_records",
                    JSONArray().apply {
                        repo.dao.legacyRecords().forEach { r ->
                            put(
                                JSONObject()
                                    .put("kind", r.kind)
                                    .put("id", r.id)
                                    .put("json", r.json)
                                    .put("projection", r.projection)
                                    .put("zone", r.zone)
                            )
                        }
                    },
                )
                .put(
                    "legacy_metadata",
                    JSONArray().apply {
                        repo.dao.legacyMetadata().forEach { r ->
                            put(JSONObject().put("id", r.id).put("json", r.json))
                        }
                    },
                )
                .put(
                    "legacy_preferences",
                    repo.dao.currentLegacyPreferences()?.let {
                        JSONObject().put("token", it.token).put("json", it.json)
                    } ?: JSONObject.NULL,
                )
                .toString(2)
        }
    }

    suspend fun csv(): String = buildString {
        append(
            "id,start_utc,end_utc,active_seconds,volume_microliters,left_microliters,right_microliters,notes\r\n"
        )
        repo.dao.allSessions().forEach { s ->
            val values =
                listOf(
                    s.id,
                    java.time.Instant.ofEpochMilli(s.start),
                    java.time.Instant.ofEpochMilli(s.end),
                    s.activeSeconds,
                    s.volume,
                    s.left ?: "",
                    s.right ?: "",
                    s.notes,
                )
            append(values.joinToString(",") { "\"${it.toString().replace("\"", "\"\"")}\"" })
            append("\r\n")
        }
    }

    suspend fun import(text:String,applyLegacySettings:Boolean=false,replace:Boolean=false,replaceConfirmed:Boolean=false,importEventId:String=newId(),sharedConfirmed:Boolean=false,separateDataset:Boolean=false,restoreDeleted:Boolean=false,reviewStamp:String?=null) =
        performImport(repo,settings,text,applyLegacySettings,replace,replaceConfirmed,importEventId,sharedConfirmed,separateDataset,restoreDeleted,reviewStamp)

    internal suspend fun importRecords(text: String, applyLegacySettings: Boolean = false, replace: Boolean = false, replaceConfirmed: Boolean = false) {
        require(!replace || replaceConfirmed) { "Replace requires explicit confirmation and a safety backup" }
        require(text.length <= LegacyFormat.MAX_BYTES) { "Backup exceeds 20 MB." }
        val root = LegacyFormat.parseJson(text)
        val version = LegacyFormat.integer(root.get("version"),1,7)
        require(root.getString("format") == "Pumping" && version in 1..7) {
            "Unsupported backup format"
        }
        validateNativeBackupFields(root, version)
        val feedingData = parseFeedingBackup(root, version)
        fun JSONObject.nullLong(k: String) = if (isNull(k)) null else getLong(k)
        fun JSONObject.nullString(k: String) = if (isNull(k)) null else getString(k)
        fun objects(k: String): List<JSONObject> {
            val a = root.getJSONArray(k)
            require(a.length() <= 100000)
            return (0 until a.length()).map { a.getJSONObject(it) }
        }
        val inputProfiles = if (version >= 3) objects("pump_profiles").map { j ->
            require(j.get("archived") is Boolean) { "Invalid archived flag" }
            PumpProfile(id = j.getString("id"), type = PumpType.valueOf(j.getString("type")),
                nickname = j.getString("nickname"), customType = j.getString("customType"),
                brand = j.getString("brand"), model = j.getString("model"), notes = j.getString("notes"),
                archived = j.getBoolean("archived")).also(::validatePumpProfile)
        } else emptyList()
        require(inputProfiles.map { it.id }.distinct().size == inputProfiles.size) { "Duplicate pump IDs" }
        require(inputProfiles.map { it.nickname.lowercase(java.util.Locale.ROOT) }.distinct().size == inputProfiles.size) { "Duplicate pump nicknames" }
        val inputPhases = if (version >= 4) objects("session_phases").map { j ->
            require(j.get("seconds") is Number && j.get("position") is Number) { "Invalid interval duration or position" }
            SessionPhase(j.getString("id"), j.getString("sessionId"), LegacyFormat.integer(j.get("position"), 0, 199),
                PhaseKind.valueOf(j.getString("kind")), j.get("seconds").toString().toBigDecimal().longValueExact())
        } else emptyList()
        require(inputPhases.map { it.id }.distinct().size == inputPhases.size) { "Duplicate interval IDs" }
        val inputSessions =
            objects("sessions").map { j ->
                if (version >= 4) require(j.get("elapsedKnown") is Boolean) { "Invalid elapsed-time marker" }
                Session(
                    j.getString("id"),
                    j.getLong("start"),
                    j.getLong("end"),
                    j.getLong("activeSeconds"),
                    j.getLong("volume"),
                    j.nullLong("left"),
                    j.nullLong("right"),
                    j.getString("notes"),
                    j.getString("mode"),
                    j.getLong("created"),
                    j.getLong("updated"),
                    if (version == 1) BreastfeedingStatus.UNKNOWN
                    else BreastfeedingStatus.valueOf(j.getString("breastfedBefore")),
                    if (version >= 3) j.nullString("pumpProfileId") else null,
                    if (version >= 4) PowerPumpStatus.valueOf(j.getString("powerStatus")) else PowerPumpStatus.UNKNOWN,
                    if (version >= 4) j.getBoolean("elapsedKnown") else true,
                )
            }
        val inputBags =
            objects("bags").map { j ->
                Bag(
                    j.getString("id"),
                    j.getInt("number"),
                    j.getLong("stored"),
                    j.getLong("initial"),
                    j.getString("location"),
                    j.getLong("expires"),
                    j.getString("notes"),
                    j.nullString("sourceSession"),
                    if(version>=7)j.getString("originId") else "",
                )
            }
        val inputMoves =
            objects("movements").map { j ->
                Movement(
                    j.getString("id"),
                    j.getString("bagId"),
                    j.getLong("time"),
                    j.getString("kind"),
                    j.getLong("delta"),
                    j.getString("notes"),
                    j.nullString("oldLocation"),
                    j.nullString("newLocation"),
                )
            }
        val inputLegacyRecords =
            if (root.has("legacy_records"))
                objects("legacy_records").map { j ->
                    val kind = j.getString("kind")
                    require(kind in listOf("pump", "stash")) { "Invalid retained legacy record." }
                    val id = LegacyFormat.id(j.get("id"))
                    val raw = JSONObject(j.getString("json"))
                    require(raw.getString("id") == id)
                    JSONObject(j.getString("projection"))
                    java.time.ZoneId.of(j.getString("zone"))
                    LegacyRecord(
                        kind,
                        id,
                        raw.toString(),
                        j.getString("projection"),
                        j.getString("zone"),
                    )
                }
            else emptyList()
        require(
            inputLegacyRecords.map { it.kind to it.id }.distinct().size == inputLegacyRecords.size
        ) {
            "Duplicate retained legacy IDs."
        }
        val legacyMetadata =
            if (root.has("legacy_metadata"))
                objects("legacy_metadata").map { j ->
                    val id = j.getString("id")
                    val json = j.getString("json")
                    require(
                        id == "latest" || id.startsWith("root:") || id.startsWith("bag-number:")
                    ) {
                        "Invalid legacy metadata."
                    }
                    if (id.startsWith("bag-number:")) {
                        val number = id.removePrefix("bag-number:").toIntOrNull()
                        require(
                            number != null &&
                                number in 1 until Int.MAX_VALUE &&
                                json == number.toString()
                        ) {
                            "Invalid reserved legacy bag number."
                        }
                    } else if (id != "latest") {
                        val meta = JSONObject(json)
                        JSONObject(meta.getJSONObject("settingsSnapshot").toString())
                        LegacyFormat.validateRoot(meta.getJSONObject("root"))
                    }
                    LegacyMetadata(id, json)
                }
            else emptyList()
        require(legacyMetadata.map { it.id }.distinct().size == legacyMetadata.size) {
            "Duplicate legacy metadata."
        }
        legacyMetadata
            .find { it.id == "latest" }
            ?.let { latest ->
                require(legacyMetadata.any { it.id == "root:${latest.json}" }) {
                    "Missing legacy export metadata."
                }
            }
        val legacyPreferences =
            root.optJSONObject("legacy_preferences")?.let { j ->
                val prefs = JSONObject(j.getString("json"))
                validateLegacyPreferences(prefs)
                LegacyPreferences(token = j.getString("token"), json = prefs.toString())
            }
        val preferencesSnapshot =
            root.optJSONObject("preferences_snapshot")?.also { validateLegacyPreferences(it) }
        val preferenceChanges =
            if (applyLegacySettings) {
                val incoming = preferencesSnapshot ?: legacyPreferences?.let { JSONObject(it.json) }
                incoming?.let { mergeLegacyPreferences(settings.settings.first(), it) }
            } else null
        val incomingDeletions =
            if (root.has("deletions"))
                objects("deletions").map { j ->
                    val kind = j.getString("kind")
                    require(
                        kind in
                            listOf(
                                "session",
                                "bag",
                                "movement",
                                "legacy-stash",
                                "session-allocation",
                                "feeding", "formula", "feeding-withdrawal",
                            )
                    ) {
                        "Invalid deletion marker."
                    }
                    val id = j.get("id")
                    require(id is String && id.isNotBlank() && id.length <= 512) {
                        "Invalid deletion marker ID."
                    }
                    DeletionMarker(kind, id)
                }
            else emptyList()
        inputSessions.forEach(::validateSession)
        require(inputPhases.all { p -> inputSessions.any { it.id == p.sessionId } }) { "Missing interval parent" }
        inputSessions.forEach { validateSessionPhases(it, inputPhases.filter { p -> p.sessionId == it.id }.sortedBy { p -> p.position }) }
        require(inputSessions.all { s -> s.pumpProfileId == null || inputProfiles.any { it.id == s.pumpProfileId } }) {
            "Missing pump profile in backup"
        }
        repo.mutate {
            // Reviews already open on this device; Replace discards them with its records.
            val openReviews = if (replace) emptyList() else repo.db.syncDao().allConflicts()
            if (replace) repo.clearAllRecordsForReplacement()
            if(version>=7)repo.restoreSyncBusiness(root)
            val incomingState = DeletedRecords(incomingDeletions)
            require(
                repo.feeding.allFeedings().none { incomingState.contains("feeding",it.id) } &&
                    repo.feeding.allFormulas().none { incomingState.contains("formula",it.id) } &&
                    repo.feeding.allWithdrawals().none { incomingState.contains("feeding-withdrawal",it.id) } &&
                    repo.dao.allSessions().none { incomingState.session(it.id) } &&
                    repo.dao.allBags().none { incomingState.bag(it.id) } &&
                    repo.dao.allMovements().none { incomingState.movement(it.id) } &&
                    repo.dao.legacyRecords().none { incomingState.record(it) }
            ) {
                "This backup contains deletion markers that conflict with retained records. Merge changed nothing."
            }
            val state = DeletedRecords(repo.dao.deletions() + incomingDeletions)
            val sessions = inputSessions.filterNot { state.session(it.id) }
            val phases = inputPhases.filterNot { state.session(it.sessionId) }
            val bags =
                inputBags
                    .filterNot { state.bag(it.id) }
                    .map { b ->
                        if (b.sourceSession?.let { state.session(it) } == true)
                            b.copy(sourceSession = null)
                        else b
                    }
            val moves = inputMoves.filterNot { state.bag(it.bagId) || state.movement(it.id) }
            val legacyRecords =
                inputLegacyRecords
                    .filterNot { state.record(it) }
                    .map { r ->
                        if (r.kind == "stash" && r.projection != "{}") {
                            val p = JSONObject(r.projection)
                            val source = p.opt("sourceSession")
                            if (source is String && state.session(source)) {
                                p.put("sourceSession", JSONObject.NULL)
                                r.copy(projection = p.toString())
                            } else r
                        } else r
                    }
            sessions.forEach(::validateSession)
            require(
                sessions.map { it.id }.distinct().size == sessions.size &&
                    bags.map { it.id }.distinct().size == bags.size &&
                    moves.map { it.id }.distinct().size == moves.size
            ) {
                "Duplicate backup IDs"
            }

            val restoredReviews = if (version < 7) emptyList() else
                repo.db.syncDao().reviews().map { conflictFromJson(JSONObject(it.snapshot)) }
            val reviewedInFile = inventoryReviewBags(restoredReviews)
            bags.forEach { b ->
                require(
                    b.number > 0 &&
                        b.initial in 1..Volume.MAX &&
                        b.expires >= b.stored &&
                        b.location in listOf("Fridge", "Freezer", "Deep Freezer")
                ) {
                    "Invalid bag"
                }
                require(b.sourceSession == null || sessions.any { it.id == b.sourceSession }) {
                    "Missing source session"
                }
                if (b.id !in reviewedInFile) validateInventoryLedger(b,moves.filter { it.bagId==b.id },allowReturns=version>=5,allowCorrections=version>=7)
            }
            require(moves.all { m -> bags.any { it.id == m.bagId } }) { "Missing bag" }
            val oldProfiles = repo.dao.allPumpProfiles().associateBy { it.id }
            require(inputProfiles.all { oldProfiles[it.id] == null || oldProfiles[it.id] == it }) { "Pump profile conflicts with existing records" }
            require(inputProfiles.all { p -> oldProfiles.values.none { it.id != p.id && it.nickname.equals(p.nickname, ignoreCase = true) } }) { "Pump nickname conflicts with existing records" }
            val oldPhases = repo.dao.allPhases()
            val oldPhaseIds = oldPhases.associateBy { it.id }
            require(phases.all { oldPhaseIds[it.id] == null || oldPhaseIds[it.id] == it }) { "Interval IDs conflict with existing records" }
            val oldS = repo.dao.allSessions().associateBy { it.id }
            val oldB = repo.dao.allBags().associateBy { it.id }
            val oldM = repo.dao.allMovements().associateBy { it.id }
            require(
                sessions.all { oldS[it.id] == null || oldS[it.id] == it } &&
                    bags.all { oldB[it.id] == null || oldB[it.id] == it || oldB[it.id]?.copy(originId = it.originId) == it && (it.originId.isBlank() || oldB[it.id]?.originId.isNullOrBlank()) } &&
                    moves.all { oldM[it.id] == null || oldM[it.id] == it }
            ) {
                "Backup conflicts with existing records; import into an empty installation or use a matching backup"
            }
            require(sessions.filter { it.id in oldS }.all { s ->
                oldPhases.filter { it.sessionId == s.id }.sortedBy { it.position } == phases.filter { it.sessionId == s.id }.sortedBy { it.position }
            }) { "Timing intervals conflict with the saved session. Nothing was imported." }
            val unionMoves = oldM.values.toList() + moves.filter { it.id !in oldM }
            val unionBags = oldB.values.toList() + bags.filter { it.id !in oldB }
            val reviewedHere = reviewedInFile + inventoryReviewBags(openReviews)
            unionBags.forEach { b ->
                if (b.id !in reviewedHere) validateInventoryLedger(b,unionMoves.filter { it.bagId==b.id },allowReturns=true,allowCorrections=version>=7)
            }

            inputProfiles.filter { it.id !in oldProfiles }.forEach { repo.dao.insertPumpProfile(it) }
            sessions.filter { it.id !in oldS }.forEach { repo.dao.insertSession(it) }
            phases.filter { it.sessionId !in oldS }.forEach { repo.dao.insertPhase(it) }
            bags.filter { it.id !in oldB }.forEach { repo.dao.insertBag(it) }
            moves.filter { it.id !in oldM }.forEach { repo.dao.insertMovement(it) }
            repo.mergeFeedingBackup(feedingData, state, unionBags, (oldM.values.toList() + moves.filter { it.id !in oldM }))
            val oldLegacy = repo.dao.legacyRecords().associateBy { it.kind to it.id }
            require(
                legacyRecords.all { r ->
                    oldLegacy[r.kind to r.id]?.let { state.equivalent(it, r) } ?: true
                }
            ) {
                "Retained legacy records conflict. Nothing was imported."
            }
            legacyRecords.forEach { repo.dao.putLegacyRecord(it) }
            legacyMetadata.forEach { repo.dao.putLegacyMetadata(it) }
            incomingDeletions.forEach { repo.dao.markDeleted(it) }
            repo.dao.reconcileDeletedLinks()
            repo.requireReviewedAllocations(openReviews + restoredReviews)
            repo.dao.synchronizeLegacyReservations()
            if (preferenceChanges != null)
                repo.dao.putLegacyPreferences(
                    LegacyPreferences(token = newId(), json = preferenceChanges.toString())
                )
        }
    }
}
