package app.pumping.sync

import androidx.room.withTransaction
import app.pumping.data.*
import app.pumping.domain.*
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import org.json.JSONArray
import org.json.JSONObject

private class Capturing(val db:PumpDatabase,val resolution:Boolean=false):AbstractCoroutineContextElement(Key) {companion object Key:CoroutineContext.Key<Capturing>}

/** Trusted logical engine boundary. No transport, pairing or cryptographic authority is supplied here. */
class SyncEngine(private val repo:Repository) {
    private val db get()=repo.db
    private val dao get()=db.syncDao()
    private fun context(g:SyncGroup)=JSONObject(g.context).let{j->j.keys().asSequence().associateWith{j.getLong(it)}}
    private fun rows(g:SyncGroup):List<SyncRow> {val a=JSONArray(g.payload);require(a.length()<=100000);return (0 until a.length()).map{SyncRow.from(a.getJSONObject(it))}}
    private fun before(a:SyncGroup,b:SyncGroup)=(context(b)[a.origin] ?: 0)>=a.sequence
    private fun digest(g:SyncGroup)=syncHash(stableJson(JSONObject().put("id",g.id).put("dataset",g.dataset).put("origin",g.origin).put("sequence",g.sequence).put("context",JSONObject(g.context)).put("payload",JSONArray(g.payload)).put("kind",g.kind).put("importEvent",g.importEvent ?: JSONObject.NULL)))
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
        val pending=dao.allConflicts().filter{it.kind in listOf("STRUCTURAL","DELETE_EDIT","RESOLUTION")}.any {c->
            val a=JSONObject(c.data).optJSONArray("rows") ?: JSONArray()
            (0 until a.length()).any {i->val j=a.getJSONObject(i);val r=SyncRow.from(j.optJSONObject("change") ?: j);r.token==token}
        }
        require(!pending){"Resolve this record's synchronization conflict before editing or deleting it"}
    }
    suspend fun <T> resolveEditing(id:String,block:suspend()->T):T=change("resolution") {
        val c=requireNotNull(dao.conflict(id)){"This conflict changed; refresh"}
        val value=block()
        val current=SyncRows.snapshot(db).values.filter {row->JSONObject(c.data).optJSONArray("rows")?.let{a->(0 until a.length()).any{i->val j=a.getJSONObject(i);SyncRow.from(j.optJSONObject("change") ?: j).token==row.token}}==true}
        dao.decision(SyncDecision(id,"manual:${syncHash(stableJson(JSONArray(current.map{it.json()})))}",(JSONObject(c.data).optJSONArray("groups") ?: JSONArray()).toString()))
        value
    }
    suspend fun replicaId():String= db.withTransaction{initialize().replica}
    suspend fun localState():SyncLocal=db.withTransaction{initialize()}
    suspend fun requireAvailable(bag:String) {require(!dao.held(bag)){"This bag is on hold. Resolve its inventory conflict first."}}

    suspend fun <T> change(kind:String="mutation",importEvent:String?=null,block:suspend()->T):T {
        if(coroutineContext[Capturing]?.db===db)return block()
        return db.withTransaction {withContext(Capturing(db,kind=="resolution")) {
            initialize();val initial=SyncRows.snapshot(db);dao.clearDirty()
            val result=block()
            val changed=dao.dirty().map {d->SyncRows.read(db,d.tableName,d.rowKey).singleOrNull() ?: SyncRow(d.tableName,d.rowKey,null)}
                .filter{initial[it.token]?.value!=it.value}
            if(changed.isNotEmpty()) {append(requireNotNull(dao.local()),changed,kind,importEvent);reconcile()}
            dao.clearDirty();result
        }}
    }
    private suspend fun append(local:SyncLocal,changed:List<SyncRow>,kind:String,event:String?):SyncGroup {
        val all=dao.groups(local.dataset);val clock=contiguous(dependencyReady(all))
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
    suspend fun groups():List<SyncGroup> = db.withTransaction{val local=initialize();dao.groups(local.dataset)}
    fun contiguous(groups:List<SyncGroup>):Map<String,Long> = groups.groupBy{it.origin}.mapValues { (_,xs)->
        val seen=xs.map{it.sequence}.toSet();var n=0L;while(n+1 in seen)n++;n
    }
    /** Bounded logical batches. The receiver advances its frontier only after durable receipt. */
    suspend fun changesSince(receivedThrough: Map<String, Long>, limit: Int): List<SyncGroup> {
        require(limit in 1..64)
        require(receivedThrough.values.all { it >= 0 })
        return dependencyReady(groups()).asSequence()
            .filter { it.sequence > (receivedThrough[it.origin] ?: 0L) }
            .take(limit)
            .toList()
    }

    suspend fun missing(): Map<String, List<Long>> = db.withTransaction {
        val all = groups()
        val byOrigin = all.groupBy { it.origin }
        val expected = mutableMapOf<String, Long>()
        for (group in all) {
            expected.merge(group.origin, group.sequence, ::maxOf)
            for ((origin, sequence) in context(group)) expected.merge(origin, sequence, ::maxOf)
        }
        expected.mapValues { (origin, maximum) ->
            require(maximum <= 1_000_000) { "Range requires checkpoint repair" }
            val received = byOrigin[origin].orEmpty().map { it.sequence }.toSet()
            (1L..maximum).filterNot(received::contains)
        }
    }
    suspend fun receive(group:SyncGroup):SyncReceipt {
        require(group.payload.toByteArray().size<=32*1024*1024 && group.context.length<=65536 && group.sequence>0 && group.id.length in 1..512 && group.origin.length in 1..512)
        require(group.digest==digest(group)){"Operation integrity check failed"}
        rows(group).forEach{require(it.table in SyncRows.tables);SyncRows.clauses(it.table,it.key)}
        return try {db.withTransaction {withContext(Capturing(db)) {
            val local=initialize();require(group.dataset==local.dataset){"Wrong dataset"}
            dao.receipt(group.id)?.let {require(it.digest==group.digest){"Operation identity was reused with different content"};return@withContext it}
            require(dao.groups(local.dataset).none{it.origin==group.origin && it.sequence==group.sequence}){"Origin sequence was reused"}
            dao.group(group);reconcile();dao.clearDirty();requireNotNull(dao.receipt(group.id))
        }}} catch(e:IllegalArgumentException){throw e}
    }
    private fun semanticValue(row:SyncRow)=row.value?.let {text->stableJson(JSONObject(text).apply {listOf("created","updated","revision").forEach(::remove)})}
    internal suspend fun separateDataset()=db.withTransaction {
        val old=initialize();val next=old.copy(dataset=newId(),epoch=newId(),sequence=0,linked=false);dao.local(next)
        val snapshot=SyncRows.snapshot(db).values.toList();if(snapshot.isNotEmpty())append(next,snapshot,"baseline",null)
    }
    internal suspend fun acceptImport(event:SyncImportEvent,incoming:List<SyncRow>,restoreDeleted:Boolean,reviewStamp:String?=null)=db.withTransaction {withContext(Capturing(db)) {
        val local=initialize()
        dao.importEvent(event.id)?.let{require(it.digest==event.digest && it.format==event.format){"Import identity conflicts"};return@withContext}
        if (reviewStamp != null) require(repo.importPreview(incoming).reviewStamp == reviewStamp) {
            "Shared history changed after review. Reopen the backup and review the updated preview."
        }
        val current=SyncRows.snapshot(db);val markers=repo.dao.deletions()
        val safe=incoming.filterNot {row->!restoreDeleted && row.value?.let{j->val id=JSONObject(j).optString("id");markers.any{it.id==id && markerTable(it.kind)==row.table}}==true}
        dao.importEvent(event)
        val eventRow=SyncRows.read(db,"sync_imports",SyncRows.key("sync_imports",event.id)).single()
        val changed=(safe.filter{it.value!=current[it.token]?.value}+eventRow).distinctBy{it.token}
        var group=SyncGroup(event.id,local.dataset,"${local.replica}/${local.epoch}/import/${event.id}",1,"{}",stableJson(JSONArray(changed.map{it.json()})),"","import",event.id)
        group=group.copy(digest=digest(group));dao.group(group);reconcile();dao.clearDirty()
    }}
    private fun heads(entries:List<Pair<SyncGroup,SyncRow>>)=entries.filter{(g,_)->entries.none{(other,_)->other.id!=g.id && before(g,other)}}
    private fun conflictKey(kind:String,material:String)=syncHash("$kind:$material")
    private fun proposal(kind:String,summary:String,entries:List<Pair<SyncGroup,SyncRow>>):SyncConflict {
        val ids=entries.map{it.first.id}.distinct().sorted();val data=JSONObject().put("groups",JSONArray(ids)).put("rows",JSONArray(entries.map{JSONObject().put("group",it.first.id).put("change",it.second.json())}))
        return SyncConflict(conflictKey(kind,stableJson(data)),kind,summary,stableJson(data))
    }
    private fun dependencyReady(all: List<SyncGroup>): List<SyncGroup> {
        val ready = mutableListOf<SyncGroup>()
        val eligibleClock = mutableMapOf<String, Long>()
        val pendingDependencies = all.map { it to context(it) }.toMutableList()
        do {
            val previous = ready.size
            val iterator = pendingDependencies.iterator()
            while (iterator.hasNext()) {
                val (group, dependencies) = iterator.next()
                if (group.sequence - 1 != (eligibleClock[group.origin] ?: 0L)) continue
                if (!dependencies.all { (origin, sequence) ->
                    sequence >= 0 && sequence <= (eligibleClock[origin] ?: 0L)
                }) continue
                ready += group
                eligibleClock[group.origin] = group.sequence
                iterator.remove()
            }
        } while (ready.size > previous)
        return ready
    }
    private suspend fun reconcile() {
        val local = requireNotNull(dao.local())
        val all = dao.groups(local.dataset)
        val ready = dependencyReady(all)
        val members=ready.flatMap{g->rows(g).map{g to it}}
        val decisions=members.filter{it.second.table=="sync_decisions"}.groupBy{it.second.token}.mapValues{heads(it.value)}
        val chosen=decisions.values.filter{h->h.map{it.second.value}.distinct().size==1}.mapNotNull{it.firstOrNull()?.second?.value?.let(::JSONObject)}
        val suppressed=chosen.flatMap{j->JSONArray(j.getString("suppressed")).let{a->(0 until a.length()).map{a.getString(it)}}}.toSet()
        val active=members.filter{it.first.id !in suppressed}
        val conflicts=mutableListOf<SyncConflict>();val blocked=mutableSetOf<String>()
        while(true) {
            val previous=blocked.size
            active.filter{it.first.id !in blocked}.groupBy{it.second.token}.values.forEach { values->
                val h=heads(values)
                if(h.map{semanticValue(it.second)}.distinct().size>1) {
                    val kind=if(h.first().second.table=="sync_decisions")"RESOLUTION" else if(h.any{it.second.value==null})"DELETE_EDIT" else "STRUCTURAL"
                    conflicts+=proposal(kind,"Competing changes need review",h)
                    blocked+=values.filter { (g,_)-> !h.all{(head,_)->g.id!=head.id && before(g,head)} }.map{it.first.id}
                }
            }
            if(previous==blocked.size)break
        }
        // Different phase IDs/positions still belong to one parent routine, not independent sessions.
        active.filter{it.second.table=="session_phases" && it.second.value!=null}.groupBy{JSONObject(it.second.value!!).getString("sessionId")}.forEach { (_,entries)->
            val gs=entries.map{it.first}.distinctBy{it.id};val concurrent=gs.filter{g->gs.any{it.id!=g.id && !before(g,it) && !before(it,g)}}
            if(concurrent.size>1) {val relevant=entries.filter{it.first in concurrent};conflicts+=proposal("STRUCTURAL","Competing power-pump routines",relevant);blocked+=concurrent.map{it.id}}
        }
        val ordered=ready.sortedWith(compareBy<SyncGroup>{context(it).values.sum()+it.sequence}.thenBy{it.id})
        var projection:Map<String,SyncRow>
        val pending=mutableSetOf<String>()
        while(true) {
            val result=linkedMapOf<String,SyncRow>();val owner=mutableMapOf<String,String>()
            ordered.filter{it.id !in blocked && it.id !in suppressed && it.id !in pending}.forEach {g->rows(g).forEach{r->if(r.value==null)result.remove(r.token) else {result[r.token]=r;owner[r.token]=g.id}}}
            val missing=result.values.filter{r->missingReferences(r,result)}.mapNotNull{owner[it.token]}.toSet()-pending
            if(missing.isEmpty()){projection=result;break};pending+=missing
        }
        applyProjection(projection)
        // Derived conflicts are re-created; restored business alternatives remain explicit review items.
        val decisionsNow=dao.decisions().associateBy{it.id}
        conflicts.addAll(dao.reviews().filter{it.id !in decisionsNow}.map{review->conflictFromJson(JSONObject(review.snapshot))})
        conflicts.addAll(SemanticConflicts.detect(repo).filter{it.id !in decisionsNow})
        dao.clearConflicts()
        dao.clearHolds()
        val inventoryGroups = ready.filter { it.id !in blocked && it.id !in suppressed && it.id !in pending }
            .map { group ->
                rows(group).filter { it.table == "movements" && it.value != null }
                    .map { JSONObject(requireNotNull(it.value)).getString("bagId") }.toSet()
            }.filter { it.size > 1 }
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
        all.forEach {g->dao.receipt(SyncReceipt(g.id,g.digest,when {g !in ready || g.id in pending->"pending-dependency";g.id in blocked->"pending-conflict";else->"applied"}))}
    }
    private fun missingReferences(row:SyncRow,projection:Map<String,SyncRow>):Boolean {
        val j=JSONObject(row.value!!)
        val refs=when(row.table){
            "sessions"->listOf("pumpProfileId" to "pump_profiles")
            "bags"->listOf("sourceSession" to "sessions")
            "movements"->listOf("bagId" to "bags")
            "feedings"->listOf("formulaProfileId" to "formula_profiles")
            "feeding_withdrawals"->listOf("feedingId" to "feedings","bagId" to "bags","movementId" to "movements","reversalMovementId" to "movements")
            "session_phases"->listOf("sessionId" to "sessions")
            else->emptyList()
        }
        return refs.any{(field,table)->!j.isNull(field) && "$table/${SyncRows.key(table,j.getString(field))}" !in projection}
    }
    private fun applyProjection(desired:Map<String,SyncRow>) {
        val current=SyncRows.snapshot(db);val changed=(current.keys+desired.keys).filter{current[it]?.value!=desired[it]?.value}.toSet()
        // Phase position swaps need a complete parent-list replacement to respect the unique index.
        val phaseParents=(current.values+desired.values).filter{it.table=="session_phases" && it.token in changed}.map{JSONObject(it.value!!).getString("sessionId")}.toSet()
        if(phaseParents.isNotEmpty())db.openHelper.writableDatabase.execSQL("DELETE FROM session_phases WHERE sessionId IN (${phaseParents.joinToString{"?"}})",phaseParents.toTypedArray())
        SyncRows.tables.keys.reversed().forEach{table->current.values.filter{it.table==table && it.token !in desired}.forEach{SyncRows.write(db,it.copy(value=null))}}
        SyncRows.tables.keys.forEach{table->desired.values.filter{it.table==table && (it.token in changed || table=="session_phases" && JSONObject(it.value!!).getString("sessionId") in phaseParents)}.forEach{SyncRows.write(db,it)}}
    }
    private suspend fun validateProjection() {
        repo.dao.allPumpProfiles().forEach(::validatePumpProfile);repo.feeding.allFormulas().forEach(::validateFormulaProfile)
        val phases=repo.dao.allPhases();repo.dao.allSessions().forEach{validateSession(it);validateSessionPhases(it,phases.filter{p->p.sessionId==it.id}.sortedBy{p->p.position})}
        repo.feeding.allFeedings().forEach(::validateFeeding)
        val moves=repo.dao.allMovements();repo.dao.allBags().forEach{b->if(!dao.held(b.id))validateInventoryLedger(b,moves.filter{it.bagId==b.id})}
        val aliases=dao.aliases()
        validateWithdrawalLinks(repo.feeding.allWithdrawals(),repo.feeding.allFeedings(),repo.dao.allBags(),moves,{table,id->canonicalAlias(aliases,table,id)},historicalLabels=true)
        val corrections=dao.corrections()
        require(moves.filter{it.kind=="CORRECTION"}.all {m->corrections.count{it.correctionMovement==m.id}==1}) {"Inventory correction is missing its audit"}
        corrections.groupBy{it.originalMovement}.forEach { (id,items)->
            moves.find{it.id==id}?.let {original->require(items.sumOf{it.oldAmount-it.newAmount}<=-original.delta){"Correction exceeds the recorded withdrawal"}}
        }
        corrections.forEach {c->
            val m=moves.find{it.id==c.correctionMovement};val original=moves.find{it.id==c.originalMovement}
            if(m==null || original==null) {
                require((m!=null || repo.dao.isDeleted("movement",c.correctionMovement)) && (original!=null || repo.dao.isDeleted("movement",c.originalMovement))) {"Missing stock correction history"}
            } else require(original.delta<0 && c.oldAmount>c.newAmount && c.newAmount>=0 && m.kind=="CORRECTION" && m.delta==c.oldAmount-c.newAmount && m.bagId==original.bagId && m.time==original.time) {"Invalid stock correction audit"}
            c.replacementMovement?.let {id->require(moves.any{it.id==id} || repo.dao.isDeleted("movement",id)){"Missing corrected-source movement"}}
        }
    }
    suspend fun keepBoth(id:String)=change("resolution") {
        val conflict=requireNotNull(dao.conflict(id)){"This conflict changed; refresh"}
        require(conflict.kind !in listOf("STRUCTURAL","DELETE_EDIT","RESOLUTION","ALLOCATION")){"Correct the linked bags or pump output before resolving this conflict"}
        val a=JSONArray(conflict.bags);for(i in 0 until a.length()){val bag=requireNotNull(repo.dao.bag(a.getString(i)));validateInventoryLedger(bag,repo.dao.allMovements().filter{it.bagId==bag.id})}
        dao.decision(SyncDecision(id,"keep-both"))
    }
    suspend fun selectVersion(id:String,groupId:String)=change("resolution") {
        val c=requireNotNull(dao.conflict(id)){"This conflict changed; refresh"};val data=JSONObject(c.data);val ids=data.getJSONArray("groups").let{a->(0 until a.length()).map{a.getString(it)}}
        require(groupId in ids)
        val values = dao.group(groupId)?.let(::rows) ?: run {
            val alternative = requireNotNull(data.optJSONObject("restoredAlternatives")?.optJSONArray(groupId)) {
                "This backup lacks the complete change group. Correct the record manually."
            }
            require(alternative.length() <= 100000)
            (0 until alternative.length()).map { SyncRow.from(alternative.getJSONObject(it)) }
        }
        values.filter{it.value==null}.sortedByDescending{SyncRows.tables.keys.indexOf(it.table)}.forEach{SyncRows.write(db,it)}
        values.filter{it.value!=null}.sortedBy{SyncRows.tables.keys.indexOf(it.table)}.forEach{SyncRows.write(db,it)}
        dao.decision(SyncDecision(id,"selected:$groupId",JSONArray(ids).toString()))
    }
    suspend fun manual(id:String,changes:List<SyncRow>)=change("resolution") {
        val c=requireNotNull(dao.conflict(id)){"This conflict changed; refresh"};require(changes.isNotEmpty())
        changes.filter{it.value==null}.sortedByDescending{SyncRows.tables.keys.indexOf(it.table)}.forEach{SyncRows.write(db,it)}
        changes.filter{it.value!=null}.sortedBy{SyncRows.tables.keys.indexOf(it.table)}.forEach{SyncRows.write(db,it)}
        val ids=JSONObject(c.data).optJSONArray("groups") ?: JSONArray()
        dao.decision(SyncDecision(id,"manual:${syncHash(stableJson(JSONArray(changes.map{it.json()})))}",ids.toString()))
    }
}
fun conflictJson(c:SyncConflict)=JSONObject().put("id",c.id).put("kind",c.kind).put("summary",c.summary).put("data",c.data).put("bags",c.bags)
fun conflictFromJson(j:JSONObject)=SyncConflict(j.getString("id"),j.getString("kind"),j.getString("summary"),j.getString("data"),j.getString("bags"))
suspend fun <T> Repository.mutate(kind:String="mutation",event:String?=null,block:suspend()->T)=if(journalEnabled)sync.change(kind,event,block) else db.withTransaction {block()}
