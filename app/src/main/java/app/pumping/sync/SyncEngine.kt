package app.pumping.sync

import androidx.room.withTransaction
import app.pumping.observability.*
import app.pumping.data.*
import app.pumping.domain.*
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import org.json.JSONArray
import org.json.JSONObject

/** [stated] rows are written to the journal even when the visible record already has that value. */
private class Capturing(val db:PumpDatabase,val resolution:Boolean=false,val stated:MutableSet<String> = mutableSetOf()):AbstractCoroutineContextElement(Key) {companion object Key:CoroutineContext.Key<Capturing>}

internal data class SyncProgress(
    val dataset: String,
    val through: Map<String, Long>,
    val tips: Map<String, String>,
    val checkpoint: String?,
    val complete: Boolean,
)

private val undecidedKinds = listOf("STRUCTURAL", "DELETE_EDIT", "RESOLUTION")
private val savedProfiles = setOf("pump_profiles", "formula_profiles")
private val shownUndecided = setOf("sessions", "feedings")

/** Trusted logical engine boundary. No transport, pairing or cryptographic authority is supplied here. */
class SyncEngine(private val repo:Repository) {
    private val db get()=repo.db
    private val dao get()=db.syncDao()
    private fun context(g:SyncGroup)=JSONObject(g.context).let{j->j.keys().asSequence().associateWith{j.getLong(it)}}
    private fun payload(g: SyncGroup): Any =
        if (g.kind == "checkpoint") JSONObject(g.payload) else JSONArray(g.payload)

    private fun rows(g: SyncGroup): List<SyncRow> {
        val payload = payload(g)
        val rows = if (payload is JSONObject) payload.getJSONArray("rows") else payload as JSONArray
        require(rows.length() <= 100_000)
        return (0 until rows.length()).map { SyncRow.from(rows.getJSONObject(it)) }
    }
    private fun before(earlier: SyncGroup, later: SyncGroup): Boolean =
        earlier.kind == "checkpoint" ||
            (earlier.origin == later.origin && earlier.sequence < later.sequence) ||
            (context(later)[earlier.origin] ?: 0L) >= earlier.sequence
    private fun digest(g:SyncGroup)=syncHash(stableJson(JSONObject().put("id",g.id).put("dataset",g.dataset).put("origin",g.origin).put("sequence",g.sequence).put("context",JSONObject(g.context)).put("payload",payload(g)).put("kind",g.kind).put("importEvent",g.importEvent ?: JSONObject.NULL)))
    private suspend fun initialize():SyncLocal {
        installSyncTriggers(db.openHelper.writableDatabase)
        dao.local()?.let{return it}
        val local=SyncLocal(replica=newId(),epoch=newId(),dataset=newId());dao.local(local)
        val initial=SyncRows.snapshot(db).values.toList()
        if(initial.isNotEmpty()) append(local,initial,"baseline",null)
        dao.clearDirty()
        return requireNotNull(dao.local())
    }
    suspend fun audit()=db.withTransaction {initialize();reconcile();dao.clearDirty()}
    suspend fun requireEditable(table:String,id:String) {
        if(coroutineContext[Capturing]?.resolution==true)return
        val token="$table/${SyncRows.key(table,id)}"
        val pending=dao.allConflicts().filter{it.kind in undecidedKinds}.any {c->
            val a=JSONObject(c.data).optJSONArray("rows") ?: JSONArray()
            (0 until a.length()).any {i->val j=a.getJSONObject(i);val r=SyncRow.from(j.optJSONObject("change") ?: j);r.token==token}
        }
        require(!pending){"Resolve this record's synchronization conflict before editing or deleting it"}
    }
    suspend fun <T> resolveEditing(id:String,block:suspend()->T):T=change("resolution") {
        val c=requireNotNull(dao.conflict(id)){"This conflict changed; refresh"}
        val value=block()
        val current=SyncRows.snapshot(db).values.filter {row->JSONObject(c.data).optJSONArray("rows")?.let{a->(0 until a.length()).any{i->val j=a.getJSONObject(i);SyncRow.from(j.optJSONObject("change") ?: j).token==row.token}}==true}
        val contested=contested(c)
        val aside=setAside(c,contested,emptySet())
        contested.filter{token->current.any{it.token==token}}.forEach { state(it) }
        dao.decision(SyncDecision(id,"manual:${syncHash(stableJson(JSONArray(current.map{it.json()})))}",JSONArray(aside).toString()))
        value
    }
    suspend fun replicaId():String= db.withTransaction{initialize().replica}
    suspend fun localState():SyncLocal=db.withTransaction{initialize()}
    suspend fun requireAvailable(bag:String) {require(!dao.held(bag)){"This bag is on hold. Resolve its inventory conflict first."}}

    suspend fun <T> change(kind:String="mutation",importEvent:String?=null,block:suspend()->T):T {
        if(coroutineContext[Capturing]?.db===db)return block()
        val capturing=Capturing(db,kind=="resolution")
        return db.withTransaction {withContext(capturing) {
            initialize();val initial=SyncRows.snapshot(db);dao.clearDirty()
            val result=block()
            val dirty=dao.dirty().map{SyncRow(it.tableName,it.rowKey,null)}+capturing.stated.map{SyncRow(it.substringBefore('/'),it.substringAfter('/'),null)}
            val changed=dirty.distinctBy{it.token}.map {d->SyncRows.read(db,d.table,d.key).singleOrNull() ?: d}
                .filter{it.token in capturing.stated || initial[it.token]?.value!=it.value}
            if(changed.isNotEmpty()) {append(requireNotNull(dao.local()),changed,kind,importEvent);reconcile()}
            dao.clearDirty();result
        }}
    }
    private suspend fun append(local:SyncLocal,changed:List<SyncRow>,kind:String,event:String?):SyncGroup {
        val all=dao.groups(local.dataset);val clock=frontier(dependencyReady(all))
        val n=Math.addExact(local.sequence,1)
        var g=SyncGroup(newId(),local.dataset,"${local.replica}/${local.epoch}",n,stableJson(JSONObject(clock)),stableJson(JSONArray(changed.sortedBy{it.token}.map{it.json()})),"",kind,event)
        g=g.copy(digest=digest(g));dao.group(g);dao.local(local.copy(sequence=n));dao.receipt(SyncReceipt(g.id,g.digest,"applied"));return g
    }
    /** Only authenticated enrollment may call this in production; currently used by persisted test replicas. */
    internal suspend fun adoptDataset(dataset:String)=db.withTransaction {
        val old=initialize();require(!old.linked || old.dataset==dataset){"Separate the current dataset before joining another"}
        if(old.dataset!=dataset) {
            val next=old.copy(dataset=dataset,epoch=newId(),sequence=0,linked=true);dao.local(next)
            val snapshot=SyncRows.snapshot(db).values.toList();if(snapshot.isNotEmpty())append(next,snapshot,"baseline",null)
        } else dao.local(old.copy(linked=true))
        reconcile()
    }
    internal suspend fun joinManifest(): JoinManifest = db.withTransaction {
        currentJoinManifest()
    }

    private suspend fun currentJoinManifest(): JoinManifest {
        val local = initialize()
        require(!local.linked) { "This history is already linked" }
        return JoinManifest.from(local, SyncRows.snapshot(db).values)
    }

    /** Trusted caller must already have authenticated matching approvals from both devices. */
    internal suspend fun adoptReviewedMerge(dataset: String, reviewedStamp: String) = db.withTransaction {
        require(currentJoinManifest().stamp == reviewedStamp) { "Records changed. Review the updated merge." }
        adoptMerge(dataset)
    }

    /** The approved writer is unchanged; later local edits belong in its Merge baseline. */
    internal suspend fun adoptReviewedMerge(dataset: String, reviewed: JoinManifest) = db.withTransaction {
        val previous = initialize()
        require(!previous.linked && reviewed.origin == "${previous.replica}/${previous.epoch}")
        adoptMerge(dataset)
    }

    private suspend fun adoptMerge(dataset: String) {
        val previous = initialize()
        val next = previous.copy(dataset = dataset, epoch = newId(), sequence = 0, linked = true)
        dao.local(next)
        val snapshot = SyncRows.snapshot(db).values
        val records = snapshot.associateByTo(linkedMapOf(), SyncRow::token)
        val neighbors = mutableMapOf<String, MutableSet<String>>()
        fun connect(left: String, right: String) {
            if (right in records) {
                neighbors.getOrPut(left, ::mutableSetOf).add(right)
                neighbors.getOrPut(right, ::mutableSetOf).add(left)
            }
        }

        // Materialize known deletions as intentions, so a peer's older copy cannot be
        // restored merely because its baseline contains a record the local snapshot omits.
        for (marker in snapshot.filter { it.table == "deletions" }) {
            val value = JSONObject(requireNotNull(marker.value))
            val table = markerTable(value.getString("kind")) ?: continue
            val tombstone = SyncRow(table, SyncRows.key(table, value.getString("id")), null)
            if (records.putIfAbsent(tombstone.token, tombstone) == null) connect(marker.token, tombstone.token)
        }
        for (record in snapshot) {
            references(record).filterNot { it.startsWith("pump_profiles/") || it.startsWith("formula_profiles/") }
                .forEach { connect(record.token, it) }
            if (record.table == "sync_corrections") {
                val value = JSONObject(requireNotNull(record.value))
                for (field in listOf("originalMovement", "correctionMovement", "replacementMovement")) {
                    if (!value.isNull(field)) connect(record.token, "movements/${SyncRows.key("movements", value.getString(field))}")
                }
            }
        }

        // Keep related ledger changes atomic without blocking independent records when
        // two populated histories have a competing version of one record.
        val unseen = records.keys.toMutableSet()
        while (unseen.isNotEmpty()) {
            val queue = ArrayDeque<String>()
            val component = mutableListOf<SyncRow>()
            unseen.first().let { unseen.remove(it); queue.add(it) }
            while (queue.isNotEmpty()) {
                val key = queue.removeFirst()
                component.add(records.getValue(key))
                neighbors[key]?.forEach { if (unseen.remove(it)) queue.addLast(it) }
            }
            append(requireNotNull(dao.local()), component, "baseline", null)
        }
        reconcile()
        dao.clearDirty()
    }

    suspend fun groups():List<SyncGroup> = db.withTransaction{val local=initialize();dao.groups(local.dataset)}

    /** Projects applied journal positions. The unchanged path reads no record payloads. */
    /**
     * What this device has received without a gap. [SyncProgress.complete] is false only when a change is known to exist and
     * has not arrived. A change that waits for the owner's decision has arrived: an open review does not stop two devices
     * from holding the same changes (followup 22 C).
     */
    internal suspend fun progress(): SyncProgress = db.withTransaction {
        val dataset = initialize().dataset
        val root = dao.progressRoot(dataset)
        val clock = JSONObject(root?.context ?: "{}")
        val through = clock.keys().asSequence().associateWith { clock.getLong(it) }.toMutableMap()
        var complete = true
        for (span in dao.receivedSpans(dataset)) {
            val floor = through[span.origin] ?: 0L
            if (span.startSequence > floor && span.startSequence - floor == 1L && span.endSequence - floor == span.spanCount) {
                through[span.origin] = span.endSequence
            } else {
                complete = false
                var position = floor
                for (sequence in dao.receivedSequences(dataset, span.origin, floor)) {
                    if (sequence - position != 1L) break
                    position = sequence
                }
                if (position > 0) through[span.origin] = position
            }
        }
        // A waiting change can build on one from another device that has not arrived.
        complete = complete && dao.waitingContexts(dataset).all { raw ->
            raw.isNotEmpty() && JSONObject(raw).let { c -> c.keys().asSequence().all { c.getLong(it) <= (through[it] ?: 0L) } }
        }
        val tips = buildMap {
            for ((origin, sequence) in through) dao.digestAt(dataset, origin, sequence)?.let { put(origin, it) }
        }
        SyncProgress(dataset, through, tips, root?.digest, complete)
    }
    internal suspend fun covers(advertised: SyncProgress): Boolean = db.withTransaction {
        if (!advertised.complete) return@withTransaction false
        val local = progress()
        if (local.dataset != advertised.dataset || local.checkpoint != advertised.checkpoint ||
            advertised.tips.keys != advertised.through.keys) return@withTransaction false
        advertised.through.all { (origin, position) ->
            position <= (local.through[origin] ?: 0L) &&
                dao.digestAt(local.dataset, origin, position) == advertised.tips[origin]
        }
    }

    fun contiguous(groups: List<SyncGroup>): Map<String, Long> {
        val positions = groups.singleOrNull { it.kind == "checkpoint" }?.let(::context).orEmpty().toMutableMap()
        groups.filter { it.kind != "checkpoint" }.groupBy { it.origin }.forEach { (origin, stream) ->
            val received = stream.mapTo(mutableSetOf()) { it.sequence }
            var position = positions[origin] ?: 0L
            while (position < Long.MAX_VALUE && position + 1 in received) position++
            positions[origin] = position
        }
        return positions
    }

    internal suspend fun retainedCheckpoint(): SyncGroup? = db.withTransaction {
        dao.checkpoint(initialize().dataset)
    }

    private fun frontier(groups: List<SyncGroup>): Map<String, Long> =
        groups.filter { it.kind == "checkpoint" }.flatMap { context(it).entries }
            .associate { it.key to it.value } +
            groups.filter { it.kind != "checkpoint" }.groupBy { it.origin }
                .mapValues { (_, operations) -> operations.maxOf { it.sequence } }

    internal suspend fun checkpointCandidate(): SyncGroup = db.withTransaction {
        val local = initialize()
        val all = dao.groups(local.dataset)
        require(dao.allConflicts().isEmpty() && !dao.hasUnappliedGroups(local.dataset)) {
            "Resolve conflicts and finish incomplete operations before compacting"
        }
        val clock = frontier(dependencyReady(all))
        val decisions = dao.decisions()
        val decided = decisions.mapTo(mutableSetOf()) { SyncRows.key("sync_reviews", it.id) }
        val suppressed = decisions.flatMap { decision ->
            val groups = JSONArray(decision.suppressed)
            (0 until groups.length()).map(groups::getString)
        }.toSet()
        val snapshot = SyncRows.snapshot(db).values.filterNot { it.table == "sync_reviews" && it.key in decided }
        makeCheckpoint(local.dataset, clock, snapshot, all.filterNot { it.id in suppressed })
    }

    private fun makeCheckpoint(
        dataset: String, cut: Map<String, Long>, snapshot: List<SyncRow>, groups: List<SyncGroup>,
    ): SyncGroup {
        val liveBags = snapshot.filter { it.table == "bags" }
            .mapTo(mutableSetOf()) { JSONObject(requireNotNull(it.value)).getString("id") }
        val links = inventoryLinks(groups)
            .map { it.filter(liveBags::contains).sorted() }.filter { it.size > 1 }
            .distinct().sortedBy { stableJson(JSONArray(it)) }
        val payload = JSONObject()
            .put("rows", JSONArray(snapshot.sortedBy(SyncRow::token).map(SyncRow::json)))
            .put("inventoryLinks", JSONArray(links))
        val id = syncHash(stableJson(JSONArray(listOf(dataset, JSONObject(cut), payload))))
        val checkpoint = SyncGroup(id, dataset, "checkpoint", 0, stableJson(JSONObject(cut)),
            stableJson(payload), "", "checkpoint")
        return checkpoint.copy(digest = digest(checkpoint))
    }

    /** The approved source keeps its history and establishes the root of the new dataset. */
    internal suspend fun startReviewedReplacement(dataset: String, reviewed: JoinManifest): SyncGroup = db.withTransaction {
        val old = initialize()
        require(!old.linked && old.dataset != dataset && currentJoinManifest() == reviewed) {
            "The source history changed. Review the replacement again."
        }
        val groups = dao.groups(old.dataset)
        require(dao.allConflicts().isEmpty() && !dao.hasUnappliedGroups(old.dataset)) {
            "Resolve source conflicts before sharing a replacement history."
        }
        val snapshot = SyncRows.snapshot(db).values.toList()
        val checkpoint = makeCheckpoint(dataset, frontier(dependencyReady(groups)), snapshot, groups)
        dao.local(old.copy(dataset = dataset, epoch = newId(), sequence = 0, linked = true))
        installCheckpoint(checkpoint)
        checkpoint
    }

    /** The caller has authenticated both directional approvals and saved the recipient's recovery backup. */
    internal suspend fun installReviewedReplacement(
        checkpoint: SyncGroup, dataset: String, recipient: JoinManifest, source: JoinManifest,
    ) = db.withTransaction {
        val old = initialize()
        require(!old.linked && old.dataset != dataset && currentJoinManifest() == recipient) {
            "This device's history changed. Review the replacement again."
        }
        require(checkpoint.dataset == dataset && checkpoint.kind == "checkpoint" &&
            checkpoint.origin == "checkpoint" && checkpoint.sequence == 0L && checkpoint.digest == digest(checkpoint))
        require(context(checkpoint).values.all { it > 0 } && source.matches(rows(checkpoint))) {
            "The source history does not match the approved replacement."
        }
        dao.local(old.copy(dataset = dataset, epoch = newId(), sequence = 0, linked = true))
        installCheckpoint(checkpoint)
    }

    /** The trusted caller supplies the exact checkpoint digest durably acknowledged by every active peer. */
    internal suspend fun compact(acknowledgedDigest: String): SyncGroup = db.withTransaction {
        val checkpoint = checkpointCandidate()
        require(checkpoint.digest == acknowledgedDigest) { "Checkpoint changed before acknowledgement" }
        installCheckpoint(checkpoint)
        checkpoint
    }

    /** Safe rejoin for a replica with no authored or received work outside the acknowledged cut. */
    internal suspend fun recoverCheckpoint(checkpoint: SyncGroup) {
        val start = System.nanoTime()
        fun report(result: ResultCode) = repo.observe(ObservationEvent(Observation.CHECKPOINT, result,
            durationMs = (System.nanoTime() - start) / 1_000_000))
        try {
            installRecoveredCheckpoint(checkpoint)
            report(ResultCode.SUCCESS)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            report(ResultCode.CANCELLED)
            throw cancel
        } catch (failure: Exception) {
            report(if (failure is IllegalArgumentException) ResultCode.INVALID else ResultCode.FAILURE)
            throw failure
        }
    }

    private suspend fun installRecoveredCheckpoint(checkpoint: SyncGroup) = db.withTransaction {
        val local = initialize()
        require(checkpoint.dataset == local.dataset && checkpoint.kind == "checkpoint" &&
            checkpoint.origin == "checkpoint" && checkpoint.sequence == 0L && checkpoint.digest == digest(checkpoint))
        val cut = context(checkpoint)
        require(cut.values.all { it > 0 })
        val all = dao.groups(local.dataset)
        val previousCut = all.singleOrNull { it.kind == "checkpoint" }?.let(::context).orEmpty()
        require(previousCut.all { (origin, sequence) -> sequence <= (cut[origin] ?: 0L) }) {
            "Cannot replace a newer checkpoint"
        }
        val tail = all.filter { it.kind != "checkpoint" && it.sequence > (cut[it.origin] ?: 0L) }
        require(tail.all { group ->
            val dependencies = context(group)
            cut.all { (origin, sequence) -> (dependencies[origin] ?: 0L) >= sequence }
        }) { "Local operations must be reconciled before checkpoint recovery" }
        require(dao.allConflicts().isEmpty()) { "Resolve local conflicts before checkpoint recovery" }
        if (tail.isEmpty() && frontier(dependencyReady(all)) == cut) {
            require(checkpointCandidate().digest == checkpoint.digest) { "Checkpoint differs from local history at the same cut" }
        }
        installCheckpoint(checkpoint, tail)
    }

    private suspend fun installCheckpoint(checkpoint: SyncGroup, tail: List<SyncGroup> = emptyList()) {
        val contents = rows(checkpoint)
        require(contents.all { it.value != null } && contents.distinctBy { it.token }.size == contents.size)
        val local = requireNotNull(dao.local())
        val writer = "${local.replica}/${local.epoch}"
        val coveredSequence = context(checkpoint)[writer] ?: 0L
        if (coveredSequence > local.sequence) dao.local(local.copy(sequence = coveredSequence))
        dao.clearGroups(checkpoint.dataset)
        dao.group(checkpoint)
        tail.forEach { dao.group(it) }
        reconcile()
        dao.clearDirty()
    }

    private fun inventoryLinks(groups: List<SyncGroup>): List<Set<String>> = groups.flatMap { group ->
        if (group.kind == "checkpoint") {
            val links = JSONObject(group.payload).getJSONArray("inventoryLinks")
            (0 until links.length()).map { index ->
                val bags = links.getJSONArray(index)
                (0 until bags.length()).mapTo(mutableSetOf()) { bags.getString(it) }
            }
        } else listOf(rows(group).filter { it.table == "movements" && it.value != null }
            .map { JSONObject(requireNotNull(it.value)).getString("bagId") }.toSet()).filter { it.size > 1 }
    }

    /** Bounded logical batches. The receiver advances its frontier only after durable receipt. */
    suspend fun changesSince(receivedThrough: Map<String, Long>, limit: Int): List<SyncGroup> {
        require(limit in 1..64)
        require(receivedThrough.values.all { it >= 0 })
        val all = groups()
        require(all.filter { it.kind == "checkpoint" }.all { root ->
            context(root).all { (origin, sequence) -> (receivedThrough[origin] ?: 0) >= sequence }
        }) { "Receiver requires checkpoint recovery" }
        return dependencyReady(all).asSequence()
            .filter { it.kind != "checkpoint" }
            .filter { it.sequence > (receivedThrough[it.origin] ?: 0L) }
            .take(limit)
            .toList()
    }

    /** Compact gap intervals, including dependencies from writers with no locally stored group. */
    suspend fun missingRanges(): Map<String, List<LongRange>> = db.withTransaction {
        val all = groups()
        val floor = frontier(all.filter { it.kind == "checkpoint" })
        val byOrigin = all.filter { it.kind != "checkpoint" }.groupBy { it.origin }
        val expected = mutableMapOf<String, Long>()
        for (group in all) {
            if (group.kind == "checkpoint") continue
            expected.merge(group.origin, group.sequence, ::maxOf)
            for ((origin, sequence) in context(group)) expected.merge(origin, sequence, ::maxOf)
        }
        expected.mapValues { (origin, maximum) ->
            buildList {
                var covered = floor[origin] ?: 0L
                for (group in byOrigin[origin].orEmpty().sortedBy { it.sequence }) {
                    if (group.sequence <= covered) continue
                    if (group.sequence - covered > 1) add((covered + 1)..(group.sequence - 1))
                    covered = group.sequence
                }
                if (maximum > covered) add((covered + 1)..maximum)
            }
        }
    }

    suspend fun missing(): Map<String, List<Long>> = missingRanges().mapValues { (_, ranges) ->
        var remaining = 1_000_000L
        ranges.flatMap { range ->
            val count = range.last - range.first + 1
            require(count <= remaining) { "Use compact missing ranges for large gaps" }
            remaining -= count
            range.toList()
        }
    }
    suspend fun receive(group: SyncGroup): SyncReceipt {
        val start = System.nanoTime()
        fun report(result: ResultCode) = repo.observe(ObservationEvent(Observation.SYNC_GROUP, result,
            durationMs = (System.nanoTime() - start) / 1_000_000))
        try {
            var duplicate = false
            val receipt = applyReceivedGroup(group) { duplicate = true }
            report(when {
                duplicate -> ResultCode.DUPLICATE
                receipt.outcome == "applied" -> ResultCode.SUCCESS
                else -> ResultCode.PENDING
            })
            return receipt
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            report(ResultCode.CANCELLED)
            throw cancel
        } catch (failure: Exception) {
            report(if (failure is IllegalArgumentException) ResultCode.INVALID else ResultCode.FAILURE)
            throw failure
        }
    }

    private suspend fun applyReceivedGroup(group: SyncGroup, existing: () -> Unit): SyncReceipt {
        require(group.kind != "checkpoint" && group.payload.toByteArray().size<=32*1024*1024 && group.context.length<=65536 && group.sequence>0 && group.id.length in 1..512 && group.origin.length in 1..512)
        require(context(group).all { (origin, sequence) -> sequence >= 0 && (origin != group.origin || sequence < group.sequence) })
        require(group.digest==digest(group)){"Operation integrity check failed"}
        rows(group).forEach{require(it.table in SyncRows.tables);SyncRows.clauses(it.table,it.key)}
        return try {db.withTransaction {withContext(Capturing(db)) {
            val local=initialize();require(group.dataset==local.dataset){"Wrong dataset"}
            dao.receipt(group.id)?.let {require(it.digest==group.digest){"Operation identity was reused with different content"};existing();return@withContext it}
            require(group.origin.substringBefore('/') != local.replica) {
                "A received operation cannot author local history"
            }
            val floor = dao.checkpointHeader(local.dataset)?.value?.let(::context).orEmpty()
            require(group.sequence > (floor[group.origin] ?: 0)) { "Operation predates the retained checkpoint" }
            val dependencies = context(group)
            require(floor.all { (origin, sequence) -> (dependencies[origin] ?: 0) >= sequence }) {
                "Reconcile the sender with the checkpoint before accepting new operations"
            }
            require(!dao.hasSequence(local.dataset, group.origin, group.sequence)){"Origin sequence was reused"}
            dao.group(group);reconcile();dao.clearDirty();requireNotNull(dao.receipt(group.id))
        }}} catch(e:IllegalArgumentException){throw e}
    }
    internal suspend fun separateDataset(preserveReviews: Boolean = false) = db.withTransaction {
        val old = initialize()
        if (preserveReviews) {
            val business = repo.syncBusinessSnapshot()
            for (index in 0 until business.length()) {
                val row = SyncRow.from(business.getJSONObject(index))
                if (row.table == "sync_reviews") SyncRows.write(db, row)
            }
        }
        val next = old.copy(dataset = newId(), epoch = newId(), sequence = 0, linked = false)
        dao.local(next)
        val snapshot = SyncRows.snapshot(db).values.toList()
        if (snapshot.isNotEmpty()) append(next, snapshot, "baseline", null)
        if (preserveReviews) {
            reconcile()
            dao.clearDirty()
        }
    }
    /** What merging [incoming] would do now. Reads only. */
    internal suspend fun planImport(incoming: List<SyncRow>, restoreDeleted: Boolean = false): SharedImport {
        val local = initialize()
        val ready = dependencyReady(dao.groups(local.dataset))
        val setAside = dao.decisions().flatMap { JSONArray(it.suppressed).strings() }.toSet()
        val held = ready.filter { it.kind != "checkpoint" && it.id !in setAside && dao.receipt(it.id)?.outcome != "applied" }
            .flatMap(::rows).filter { it.value != null }.groupBy { it.token }
        val decided = dao.decisions().map { it.id }.toSet()
        // Shown, but not decided: a backup neither competes with the version shown nor settles the review.
        val current = SyncRows.snapshot(db)
        val undecided = dao.allConflicts().filter { it.kind in undecidedKinds && !JSONObject(it.data).has("reviewReason") }
            .flatMap(::contested).filterTo(mutableSetOf()) { it in current && it in held }
        return planSharedImport(incoming, current, held, undecided, dao.allConflicts().map { it.id }.toSet(), decided, restoreDeleted)
    }

    /**
     * Merges a backup into shared history. It adds records and never changes one that is here: a competing version waits in a
     * review of its own. Records are written as independent groups, so no later disagreement about one can hold another.
     */
    internal suspend fun acceptImport(event:SyncImportEvent,incoming:List<SyncRow>,restoreDeleted:Boolean,reviewStamp:String?=null)=db.withTransaction {withContext(Capturing(db)) {
        val local=initialize()
        dao.importEvent(event.id)?.let{require(it.digest==event.digest && it.format==event.format){"Import identity conflicts"};return@withContext}
        if (reviewStamp != null && repo.importPreview(incoming).reviewStamp != reviewStamp) throw ImportChanged()
        val plan = planImport(incoming, restoreDeleted)
        val current = SyncRows.snapshot(db)
        val after = current + plan.added.associateBy { it.token }
        val markers = current.values.filter { it.table == "deletions" }.associateBy { row ->
            val marker = JSONObject(requireNotNull(row.value))
            markerTable(marker.getString("kind"))?.let { syncToken(it, marker.getString("id")) }
        }
        val reviews = plan.competing.map { importReview("IMPORT", "STRUCTURAL", "Backup versions need review", it, after) } +
            if (plan.restorable.isEmpty()) emptyList() else listOf(importReview("RESTORE", "DELETE_EDIT", "Backup restoration needs review",
                plan.restorable + plan.restorable.mapNotNull { markers[it.token]?.copy(value = null) }, after))
        dao.importEvent(event)
        val eventRow = SyncRows.read(db,"sync_imports",SyncRows.key("sync_imports",event.id)).single()
        // This device's ordinary origin. Until followup 22 each import had an origin of its own, with a name longer than progress
        // messages accept: from the first import on, paired devices refused each other's progress (PT-0052).
        val origin = "${local.replica}/${local.epoch}"
        val context = stableJson(JSONObject(frontier(dependencyReady(dao.groups(local.dataset)))))
        val groups = listOf(listOf(eventRow)) + plan.groups + reviews.filter { it.token !in after }.distinctBy { it.token }.map { listOf(it) }
        groups.forEachIndexed { index, rows ->
            val group = SyncGroup(if (index == 0) event.id else newId(), local.dataset, origin, Math.addExact(local.sequence, index + 1L), context,
                stableJson(JSONArray(rows.map(SyncRow::json))), "", "import", event.id)
            dao.group(group.copy(digest = digest(group)))
        }
        dao.local(local.copy(sequence = local.sequence + groups.size))
        reconcile();dao.clearDirty()
    }}
    private fun importReview(
        reason: String, kind: String, summary: String, proposed: Collection<SyncRow>, current: Map<String, SyncRow>
    ): SyncRow {
        val rows = proposed.sortedBy { it.token }
        val versions = JSONArray(rows.map { row ->
            JSONArray(listOf(current[row.token]?.json() ?: JSONObject.NULL, row.json()))
        })
        val id = conflictKey(reason, stableJson(versions))
        val retainedId = "$id:retain-current"
        val restoredId = "$id:accept-backup"
        val data = JSONObject()
            .put("groups", JSONArray(listOf(retainedId, restoredId)))
            .put("reviewReason", reason)
            .put("rows", JSONArray(rows.flatMap { row ->
                listOf(
                    JSONObject().put("group", restoredId).put("change", row.json()),
                    JSONObject().put("group", retainedId)
                        .put("change", (current[row.token] ?: row.copy(value = null)).json())
                )
            }))
            .put("restoredAlternatives", JSONObject().put(retainedId, JSONArray())
                .put(restoredId, JSONArray(rows.map { it.json() })))
        val review = SyncConflict(id, kind, summary, stableJson(data))
        val value = JSONObject().put("id", id).put("snapshot", stableJson(conflictJson(review)))
        return SyncRow("sync_reviews", SyncRows.key("sync_reviews", id), stableJson(value))
    }
    private fun heads(entries: List<Pair<SyncGroup, SyncRow>>): List<Pair<SyncGroup, SyncRow>> {
        val covered = mutableMapOf<String, Long>()
        for ((group, _) in entries) {
            if (group.kind != "checkpoint") {
                covered.merge(group.origin, group.sequence - 1, ::maxOf)
                context(group).forEach { (origin, sequence) -> covered.merge(origin, sequence, ::maxOf) }
            }
        }
        return entries.filter { (group, _) ->
            if (group.kind == "checkpoint") entries.size == 1
            else (covered[group.origin] ?: 0) < group.sequence
        }
    }
    private fun conflictKey(kind:String,material:String)=syncHash("$kind:$material")
    private fun proposal(kind:String,summary:String,entries:List<Pair<SyncGroup,SyncRow>>):SyncConflict {
        val ids=entries.map{it.first.id}.distinct().sorted();val data=JSONObject().put("groups",JSONArray(ids)).put("rows",JSONArray(entries.map{JSONObject().put("group",it.first.id).put("change",it.second.json())}))
        return SyncConflict(conflictKey(kind,stableJson(data)),kind,summary,stableJson(data))
    }
    private fun dependencyReady(all: List<SyncGroup>): List<SyncGroup> {
        val ready = ArrayDeque<SyncGroup>()
        val waiting = mutableMapOf<Pair<String, Long>, MutableList<SyncGroup>>()
        val remaining = mutableMapOf<String, Int>()
        val root = all.singleOrNull { it.kind == "checkpoint" }
        val floor = root?.let(::context).orEmpty()
        for (group in all) {
            if (group.kind == "checkpoint") continue
            val dependencies = context(group).toMutableMap()
            require(dependencies.values.all { it >= 0 })
            dependencies.merge(group.origin, group.sequence - 1, ::maxOf)
            val unmet = dependencies.filter { (origin, sequence) -> sequence > (floor[origin] ?: 0) }
            if (unmet.isEmpty()) ready.addLast(group)
            else {
                remaining[group.id] = unmet.size
                unmet.forEach { (origin, sequence) ->
                    waiting.getOrPut(origin to sequence) { mutableListOf() }.add(group)
                }
            }
        }
        val result = listOfNotNull(root).toMutableList()
        while (ready.isNotEmpty()) {
            val group = ready.removeFirst()
            result.add(group)
            for (dependent in waiting.remove(group.origin to group.sequence).orEmpty()) {
                val count = remaining.getValue(dependent.id) - 1
                if (count == 0) {
                    remaining.remove(dependent.id)
                    ready.addLast(dependent)
                } else remaining[dependent.id] = count
            }
        }
        return result
    }
    private suspend fun reconcile() {
        val local = requireNotNull(dao.local())
        val all = dao.groups(local.dataset)
        val ready = dependencyReady(all)
        val decoded = ready.associate { it.id to rows(it) }
        val readyIds = decoded.keys
        val members=ready.flatMap{g->decoded.getValue(g.id).map{g to it}}
        val decisions=members.filter{it.second.table=="sync_decisions"}.groupBy{it.second.token}.mapValues{heads(it.value)}
        val chosen=decisions.values.filter{h->h.map{it.second.value}.distinct().size==1}.mapNotNull{it.firstOrNull()?.second?.value?.let(::JSONObject)}
        val suppressed=chosen.flatMap{j->JSONArray(j.getString("suppressed")).let{a->(0 until a.length()).map{a.getString(it)}}}.toSet()
        val active=members.filter{it.first.id !in suppressed}
        val conflicts=mutableListOf<SyncConflict>();val blocked=mutableSetOf<String>()
        // Single records left out of a group whose other records stay (PT-0053), and the versions an undecided record has.
        val withheld=mutableSetOf<Pair<String,String>>();val undecided=linkedMapOf<String,List<SyncRow>>()
        while(true) {
            val previous=blocked.size+withheld.size
            active.filter{it.first.id !in blocked && (it.first.id to it.second.token) !in withheld}.groupBy{it.second.token}.values.forEach { values->
                val h=heads(values)
                if(h.map{semanticValue(it.second)}.distinct().size>1) {
                    val kind=if(h.first().second.table=="sync_decisions")"RESOLUTION" else if(h.any{it.second.value==null})"DELETE_EDIT" else "STRUCTURAL"
                    conflicts+=proposal(kind,"Competing changes need review",h)
                    val competing=values.filter { (g,_)-> !h.all{(head,_)->g.id!=head.id && before(g,head)} }
                    val table=h.first().second.table
                    val profile=table in savedProfiles
                    // A pump or feed is only shown undecided when nothing else was stored with any version of it.
                    if(profile || table in shownUndecided && kind=="STRUCTURAL" && competing.all{(g,_)->decoded.getValue(g.id).size==1})
                        undecided.putIfAbsent(h.first().second.token,h.map{it.second})
                    competing.forEach {(g,r)-> if(profile && g.states && r.value!=null)withheld+=g.id to r.token else blocked+=g.id}
                }
            }
            if(previous==blocked.size+withheld.size)break
        }
        // Different phase IDs/positions still belong to one parent routine, not independent sessions.
        active.filter{it.second.table=="session_phases" && it.second.value!=null}.groupBy{JSONObject(it.second.value!!).getString("sessionId")}.forEach { (_,entries)->
            val gs=entries.map{it.first}.distinctBy{it.id};val concurrent=gs.filter{g->gs.any{it.id!=g.id && !before(g,it) && !before(it,g)}}
            if(concurrent.size>1) {val relevant=entries.filter{it.first in concurrent};conflicts+=proposal("STRUCTURAL","Competing power-pump routines",relevant);blocked+=concurrent.map{it.id}}
        }
        val ordered=ready
        val standIns=standIns(undecided,active.map{it.second})
        val shown=mutableSetOf<String>()
        var projection:Map<String,SyncRow>
        val pending=mutableSetOf<String>()
        while(true) {
            val result=linkedMapOf<String,SyncRow>();val owner=mutableMapOf<String,String>()
            ordered.filter{it.id !in blocked && it.id !in suppressed && it.id !in pending}.forEach {g->decoded.getValue(g.id).forEach{r->if((g.id to r.token) in withheld)Unit else if(r.value==null)result.remove(r.token) else {result[r.token]=r;owner[r.token]=g.id}}}
            shown.clear()
            standIns.forEach{r->if(r.token !in result && references(r).all{it in result}){result[r.token]=r;shown+=r.token}}
            val missing=result.values.filter{r->references(r).any { it !in result }}.mapNotNull{owner[it.token]}.toSet()-pending
            if(missing.isEmpty()){projection=result;break};pending+=missing
        }
        applyProjection(projection)
        // Derived conflicts are re-created; restored business alternatives remain explicit review items.
        val decisionsNow=dao.decisions().associateBy{it.id}
        conflicts.addAll(dao.reviews().filter{it.id !in decisionsNow}.map{review->conflictFromJson(JSONObject(review.snapshot))})
        conflicts.addAll(SemanticConflicts.detect(repo,shown).filter{it.id !in decisionsNow})
        dao.clearConflicts()
        dao.clearHolds()
        val inventoryGroups = inventoryLinks(ready.filter { it.id !in blocked && it.id !in suppressed && it.id !in pending })
        conflicts.distinctBy { it.id }.forEach { conflict ->
            val bagArray = JSONArray(conflict.bags)
            val held = (0 until bagArray.length()).map { bagArray.getString(it) }.toMutableSet()
            if (conflict.kind in listOf("INVENTORY", "ALLOCATION")) {
                // Allocations in a coupled stock operation cannot be independently spendable.
                do {
                    val previous = held.size
                    inventoryGroups.filter { group -> group.any(held::contains) }.forEach(held::addAll)
                } while (held.size != previous)
            }
            dao.conflict(conflict.copy(bags = JSONArray(held.sorted()).toString()))
            held.forEach { dao.hold(SyncHold(it, conflict.id)) }
        }
        validateProjection()
        val withheldGroups=withheld.mapTo(mutableSetOf()){it.first}
        all.forEach {g->dao.receipt(SyncReceipt(g.id,g.digest,when {g.id !in readyIds || g.id in pending->"pending-dependency";g.id in blocked || g.id in withheldGroups->"pending-conflict";else->"applied"}))}
    }
    /**
     * What is shown for a record that two devices hold in different first versions, until someone decides (PT-0053). It is only
     * shown: no journal change is written, and the review keeps every version. The choice depends on the versions alone, so
     * devices that hold the same changes show the same one: in use before archived, then the latest change, then by content.
     * Parents come first. A record that stock or intervals depend on is left out, as before.
     */
    private fun standIns(undecided:Map<String,List<SyncRow>>,active:List<SyncRow>):List<SyncRow> {
        if(undecided.isEmpty())return emptyList()
        val depended=if(undecided.keys.none{it.substringBefore('/') in shownUndecided})emptySet() else active.filter{it.value!=null}.flatMap {row->
            val field=when(row.table){"bags"->"sourceSession" to "sessions";"session_phases"->"sessionId" to "sessions";"feeding_withdrawals"->"feedingRecordId" to "feedings";else->null}
            listOfNotNull(field?.let{(name,table)->JSONObject(row.value!!).let{j->if(j.isNull(name))null else syncToken(table,j.getString(name))}})
        }.toSet()
        val order=SyncRows.tables.keys.toList()
        return undecided.filterKeys{it !in depended}.values.mapNotNull {versions->
            versions.filter{it.value!=null}.maxWithOrNull(compareBy<SyncRow>{JSONObject(it.value!!).optInt("archived")==0}
                .thenBy{JSONObject(it.value!!).optLong("updated")}.thenBy{syncHash(it.value!!)})
        }.sortedBy{order.indexOf(it.table)}
    }
    private fun references(row:SyncRow):List<String> = syncReferences(row)
    private fun applyProjection(desired:Map<String,SyncRow>) {
        val current=SyncRows.snapshot(db);val changed=(current.keys+desired.keys).filter{current[it]?.value!=desired[it]?.value}.toSet()
        // Phase position swaps need a complete parent-list replacement to respect the unique index.
        val phaseParents=(current.values+desired.values).filter{it.table=="session_phases" && it.token in changed}.map{JSONObject(it.value!!).getString("sessionId")}.toSet()
        if(phaseParents.isNotEmpty())db.openHelper.writableDatabase.execSQL("DELETE FROM session_phases WHERE sessionId IN (${phaseParents.joinToString{"?"}})",phaseParents.toTypedArray())
        SyncRows.tables.keys.reversed().forEach{table->current.values.filter{it.table==table && it.token !in desired}.forEach{SyncRows.write(db,it.copy(value=null))}}
        SyncRows.tables.keys.forEach{table->desired.values.filter{it.table==table && (it.token in changed || table=="session_phases" && JSONObject(it.value!!).getString("sessionId") in phaseParents)}.forEach{SyncRows.write(db,it)}}
    }
    private suspend fun validateProjection() {
        repo.dao.allPumpProfiles().forEach(::validatePumpProfile)
        repo.feeding.allFormulas().forEach(::validateFormulaProfile)
        val phasesBySession = repo.dao.allPhases().groupBy { it.sessionId }
        repo.dao.allSessions().forEach {
            validateSession(it)
            validateSessionPhases(it, phasesBySession[it.id].orEmpty().sortedBy { phase -> phase.position })
        }
        val feedings = repo.feeding.allFeedings()
        feedings.forEach(::validateFeeding)
        val moves = repo.dao.allMovements()
        val movesByBag = moves.groupBy { it.bagId }
        val movesById = moves.associateBy { it.id }
        val bags = repo.dao.allBags()
        bags.forEach { if (!dao.held(it.id)) validateInventoryLedger(it, movesByBag[it.id].orEmpty()) }

        val aliases = dao.aliases()
        validateWithdrawalLinks(repo.feeding.allWithdrawals(), feedings, bags, moves,
            { table, id -> canonicalAlias(aliases, table, id) }, historicalLabels = true)
        val corrections = dao.corrections()
        val auditsByCorrection = corrections.groupingBy { it.correctionMovement }.eachCount()
        require(moves.filter { it.kind == "CORRECTION" }.all { auditsByCorrection[it.id] == 1 }) {
            "Inventory correction is missing its audit"
        }
        corrections.groupBy { it.originalMovement }.forEach { (id, items) ->
            movesById[id]?.let { original ->
                require(items.sumOf { it.oldAmount - it.newAmount } <= -original.delta) {
                    "Correction exceeds the recorded withdrawal"
                }
            }
        }
        corrections.forEach { correction ->
            val movement = movesById[correction.correctionMovement]
            val original = movesById[correction.originalMovement]
            if (movement == null || original == null) {
                require((movement != null || repo.dao.isDeleted("movement", correction.correctionMovement)) &&
                    (original != null || repo.dao.isDeleted("movement", correction.originalMovement))) {
                    "Missing stock correction history"
                }
            } else {
                require(original.delta < 0 && correction.oldAmount > correction.newAmount && correction.newAmount >= 0 &&
                    movement.kind == "CORRECTION" && movement.delta == correction.oldAmount - correction.newAmount &&
                    movement.bagId == original.bagId && movement.time == original.time) {
                    "Invalid stock correction audit"
                }
            }
            correction.replacementMovement?.let { id ->
                require(id in movesById || repo.dao.isDeleted("movement", id)) { "Missing corrected-source movement" }
            }
        }
    }
    suspend fun keepBoth(id:String)=change("resolution") {
        val conflict=requireNotNull(dao.conflict(id)){"This conflict changed; refresh"}
        require(conflict.kind !in listOf("STRUCTURAL","DELETE_EDIT","RESOLUTION","ALLOCATION")){"Correct the linked bags or pump output before resolving this conflict"}
        val a=JSONArray(conflict.bags);for(i in 0 until a.length()){val bag=requireNotNull(repo.dao.bag(a.getString(i)));validateInventoryLedger(bag,repo.dao.allMovements().filter{it.bagId==bag.id})}
        dao.decision(SyncDecision(id,"keep-both"))
    }
    suspend fun selectVersion(id:String,groupId:String)=db.withTransaction { select(id,groupId) }
    private suspend fun select(id:String,groupId:String)=change("resolution") {
        val c=requireNotNull(dao.conflict(id)){"This conflict changed; refresh"};val data=JSONObject(c.data);val ids=data.getJSONArray("groups").strings()
        require(groupId in ids)
        if (data.has("reviewReason") && groupId == "$id:accept-backup") {
            val alternatives = data.getJSONArray("rows")
            for (index in 0 until alternatives.length()) {
                val alternative = alternatives.getJSONObject(index)
                if (alternative.getString("group") != "$id:retain-current") continue
                val expected = SyncRow.from(alternative.getJSONObject("change"))
                require(SyncRows.read(db, expected.table, expected.key).singleOrNull()?.value == expected.value) {
                    "Shared records changed after this backup review. Reopen the backup to review current versions."
                }
            }
        }
        // Held records may reference others that are held too. The projection rebuilt below checks every reference.
        db.openHelper.writableDatabase.execSQL("PRAGMA defer_foreign_keys=ON")
        val contested = contested(c)
        val selected = dao.group(groupId)
        val chosen = if (selected != null) journalVersion(c, selected, contested) else {
            val alternative = requireNotNull(data.optJSONObject("restoredAlternatives")?.optJSONArray(groupId)) {
                "This backup lacks the complete change group. Correct the record manually."
            }
            require(alternative.length() <= 100000)
            val rows = (0 until alternative.length()).map { SyncRow.from(alternative.getJSONObject(it)) }
            // A whole earlier import restored with its review: only the reviewed record is a choice, the rest is added.
            if (rows.none { it.table == "sync_imports" }) rows
            else rows.filter { it.token in contested || it.table in recordSyncTables && it.value != null && SyncRows.read(db, it.table, it.key).isEmpty() }
        }.associateBy { it.token }.let { withoutDeletedLinks(it) }
        val aside = setAside(c, contested, chosen.keys, groupId)
        store((chosen + followDeletions(chosen, ids)).values)
        contested.forEach { state(it) }
        dao.decision(SyncDecision(id,"selected:$groupId",JSONArray(aside).toString()))
    }.also { require(resolutionApplied(id)) { "Another open review holds records this choice needs. Decide that review first." } }

    private fun JSONArray.strings() = (0 until length()).map(::getString)
    private suspend fun state(token: String) { requireNotNull(coroutineContext[Capturing]).stated += token }

    /** Writes rows children-last. Intervals are replaced as a list, because two may swap places. */
    private suspend fun store(rows: Collection<SyncRow>) {
        val order = SyncRows.tables.keys.toList()
        rows.filter { it.table == "session_phases" }.forEach { SyncRows.write(db, it.copy(value = null)) }
        rows.filter { it.value == null }.sortedByDescending { order.indexOf(it.table) }.forEach { SyncRows.write(db, it) }
        rows.filter { it.value != null }.sortedBy { order.indexOf(it.table) }.forEach { SyncRows.write(db, it) }
        rows.forEach { state(it.token) }
    }

    private fun contested(c: SyncConflict): Set<String> {
        val rows = JSONObject(c.data).optJSONArray("rows") ?: return emptySet()
        return (0 until rows.length()).map { i -> rows.getJSONObject(i).let { SyncRow.from(it.optJSONObject("change") ?: it).token } }.toSet()
    }

    /** A baseline or an import states many records that were not changed together; other groups are one edit. */
    private val SyncGroup.states get() = kind == "baseline" || kind == "import"

    /** Every version still in effect, by record, from groups no decision has set aside. */
    private suspend fun effective(): Map<String, List<Pair<SyncGroup, SyncRow>>> {
        val aside = dao.decisions().flatMap { JSONArray(it.suppressed).strings() }.toSet()
        return dependencyReady(dao.groups(requireNotNull(dao.local()).dataset)).filter { it.id !in aside }
            .flatMap { g -> rows(g).map { g to it } }.groupBy { it.second.token }.mapValues { heads(it.value) }
    }

    private fun sessionOf(row: SyncRow): String? = when (row.table) {
        "sessions" -> row.token
        "session_phases" -> row.value?.let { syncToken("sessions", JSONObject(it).getString("sessionId")) }
        else -> null
    }

    /** What choosing [selected] writes: its version of the reviewed record, and for an ordinary edit everything it changed. */
    private suspend fun journalVersion(c: SyncConflict, selected: SyncGroup, contested: Set<String>): List<SyncRow> {
        val own = rows(selected)
        val effective = effective()
        val sessions = (JSONObject(c.data).getJSONArray("rows").let { a -> (0 until a.length()).map { SyncRow.from(a.getJSONObject(it).getJSONObject("change")) } })
            .mapNotNull(::sessionOf).toSet()
        val phases = own.filter { it.table == "session_phases" && sessionOf(it) in sessions }
        val chosen = own.mapNotNull { row ->
            when {
                row.token in contested || sessionOf(row) in sessions -> row
                selected.states -> null
                // Edited again since, without a disagreement: the later edit stands.
                else -> effective[row.token].orEmpty().map { it.second }.takeIf { h -> h.isNotEmpty() && h.distinctBy(::semanticValue).size == 1 }?.first() ?: row
            }
        }
        // An ordinary edit lists only the intervals it changed; a baseline or import lists them all.
        val others = if (!selected.states) emptyList() else effective.values.flatten().map { it.second }
            .filter { it.table == "session_phases" && it.value != null && sessionOf(it) in sessions }
        return chosen + others.map { it.copy(value = null) }.distinctBy { it.token }.filter { o -> phases.none { it.token == o.token } }
    }

    /**
     * The groups a decision replaces. An edit that was not chosen is set aside as a whole. A baseline or import is not: its
     * other records stay in effect. Only competing interval lists cannot stay side by side; then the group is set aside and
     * its other records are stated again, so that nothing else goes with it.
     */
    private suspend fun setAside(c: SyncConflict, contested: Set<String>, chosen: Set<String>, selected: String? = null): List<String> {
        val ids = (JSONObject(c.data).optJSONArray("groups") ?: JSONArray()).strings()
        val stored = ids.mapNotNull { dao.group(it) }.filter { it.states }
        if (stored.isEmpty()) return ids
        val effective = effective()
        val sessions = JSONObject(c.data).getJSONArray("rows").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .mapNotNull { sessionOf(SyncRow.from(it.optJSONObject("change") ?: it)) }.toSet()
        val lists = effective.values.flatten().filter { (_, r) -> r.table == "session_phases" && r.value != null && sessionOf(r) in sessions }.map { it.first }.distinctBy { it.id }
        val aside = if (lists.size < 2) emptyList() else lists
        val replaced = (ids.filter { id -> stored.none { it.id == id } } + aside.map { it.id }).distinct()
        val restated = aside.filter { it.states }.flatMap(::rows).map { it.token }.distinct()
            .filter { it !in chosen && it !in contested }.mapNotNull { token ->
                val versions = effective[token].orEmpty()
                if (versions.none { it.first.id in replaced }) return@mapNotNull null
                val one = versions.map { it.second }.distinctBy(::semanticValue).singleOrNull() ?: versions.find { it.first.id == selected }?.second
                one?.takeIf { sessionOf(it) !in sessions }
            }
        store(restated)
        return replaced
    }

    /** Deleting a record, or keeping one against a deletion, also settles what refers to it, as the application does. */
    private suspend fun followDeletions(chosen: Map<String, SyncRow>, ids: List<String>): Map<String, SyncRow> {
        if (chosen.keys.none { it.substringBefore('/') in setOf("sessions", "bags", "feedings", "formula_profiles") }) return emptyMap()
        val gone = chosen.values.filter { it.value == null }.map { it.token }.toSet()
        val result = mutableMapOf<String, SyncRow>()
        val kept = chosen.values.filter { it.value != null }.map { it.token }.toSet()
        val effective = effective().mapValues { (_, h) -> h.map { it.second } }
        val visible = SyncRows.snapshot(db)
        for (kind in listOf("session", "bag", "movement", "feeding", "formula", "feeding-withdrawal")) {
            val table = requireNotNull(markerTable(kind))
            for (token in kept) if (token.substringBefore('/') == table) {
                val id = SyncRows.clauses(table, token.substringAfter('/')).second.first()
                val marker = "deletions/" + SyncRows.key("deletions", JSONObject().put("kind", kind).put("id", id))
                if (marker !in chosen && (marker in visible || effective[marker].orEmpty().any { it.value != null })) result[marker] = SyncRow("deletions", marker.substringAfter('/'), null)
            }
        }
        if (gone.isEmpty()) return result
        val rows = (visible.values + effective.values.filter { h -> h.distinctBy(::semanticValue).size == 1 }.map { it.first() }).associateBy { it.token }.values.filter { it.value != null && it.token !in chosen }
        val lost = gone.toMutableSet()
        do {
            val size = lost.size
            for (row in rows) if (row.token !in lost && row.table in recordSyncTables && row.table != "sync_corrections") {
                val left = withoutDeletedParents(row) { it in lost }
                if (left == null) { lost += row.token; result[row.token] = row.copy(value = null) } else if (left.value != row.value) result[row.token] = left
            }
        } while (size != lost.size)
        return result
    }

    /** A version that still links to a record deleted since keeps its content and loses the link, as deleting here does. */
    private suspend fun withoutDeletedLinks(chosen: Map<String, SyncRow>): Map<String, SyncRow> {
        val visible = SyncRows.snapshot(db)
        val deleted = repo.dao.deletions().mapNotNull { m -> markerTable(m.kind)?.let { syncToken(it, m.id) } }
            .filter { it !in visible && chosen[it]?.value == null }.toSet()
        return if (deleted.isEmpty()) chosen else chosen.mapValues { (_, row) ->
            if (row.value == null || row.table !in recordSyncTables || row.table == "sync_corrections") row
            else withoutDeletedParents(row) { it in deleted } ?: row.copy(value = null)
        }
    }

    /** False when the rows of the decision still wait for a record that another review holds. */
    private suspend fun resolutionApplied(id: String): Boolean {
        val local = requireNotNull(dao.local())
        val last = dao.groups(local.dataset).filter { it.origin == "${local.replica}/${local.epoch}" }.maxByOrNull { it.sequence } ?: return true
        return !last.payload.contains(id) || dao.receipt(last.id)?.outcome == "applied"
    }
    suspend fun manual(id:String,changes:List<SyncRow>)=change("resolution") {
        val c=requireNotNull(dao.conflict(id)){"This conflict changed; refresh"};require(changes.isNotEmpty())
        val aside=setAside(c,contested(c),changes.map{it.token}.toSet())
        store(changes)
        dao.decision(SyncDecision(id,"manual:${syncHash(stableJson(JSONArray(changes.map{it.json()})))}",JSONArray(aside).toString()))
    }
}
fun conflictJson(c:SyncConflict)=JSONObject().put("id",c.id).put("kind",c.kind).put("summary",c.summary).put("data",c.data).put("bags",c.bags)
fun conflictFromJson(j:JSONObject)=SyncConflict(j.getString("id"),j.getString("kind"),j.getString("summary"),j.getString("data"),j.getString("bags"))
suspend fun <T> Repository.mutate(kind:String="mutation",event:String?=null,block:suspend()->T)=if(journalEnabled)sync.change(kind,event,block) else db.withTransaction {block()}
