package app.pumping.sync

import app.pumping.data.*
import app.pumping.domain.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Candidate thresholds v1: documented in STAGE_B_REQUIREMENTS.md; never an automatic merge. */
object SemanticConflicts {
    private fun near(a:Long,b:Long)=abs(a-b)<=maxOf(1000L,maxOf(a,b)/20)
    private fun optionalNear(a:Long?,b:Long?)=if(a==null || b==null)a==b else near(a,b)
    private fun overlap(a:Long,b:Long,c:Long,d:Long)=minOf(b,d)-maxOf(a,c)>=60000
    private fun semantic(row:SyncRow)=JSONObject(row.value!!).apply {listOf("created","updated","revision").forEach(::remove)}
    private fun candidate(category:String,table:String,ids:List<String>,reasons:List<String>,snapshot:Map<String,SyncRow>,held:List<String> = emptyList(),extra:String=""):SyncConflict {
        val rows=ids.sorted().map{snapshot.getValue("$table/${SyncRows.key(table,it)}")}
        val material=JSONArray(rows.map{JSONObject().put("key",it.token).put("value",semantic(it))})
        val id=syncHash("semantic-v1:$category:${stableJson(material)}:$extra")
        val data=JSONObject().put("extra",extra).put("category",category).put("table",table).put("ids",JSONArray(ids.sorted())).put("reasons",JSONArray(reasons)).put("groups",JSONArray()).put("rows",JSONArray(rows.map{it.json()}))
        return SyncConflict(id,"SEMANTIC",reasons.joinToString(" · "),stableJson(data),JSONArray(held.sorted()).toString())
    }
    /** [undecided] records are shown in one of several versions; comparing that one would let a choice here decide the other review. */
    suspend fun detect(repo:Repository,undecided:Set<String> = emptySet()):List<SyncConflict> {
        val snapshot=SyncRows.snapshot(repo.db);val result=mutableListOf<SyncConflict>()
        val sessions=repo.dao.allSessions().sortedBy{it.id}
        timePairs(sessions.filter{syncToken("sessions",it.id) !in undecided}, { it.start }, { maxOf(it.start + 120000, it.end) }) { a,b ->
            val reasons=buildList {
                if(abs(a.start-b.start)<=120000 && abs(a.activeSeconds-b.activeSeconds)<=60 && near(a.volume,b.volume))add("Possible duplicate pumps")
                if(overlap(a.start,a.end,b.start,b.end))add(if(a.elapsedKnown && b.elapsedKnown)"Pump times overlap" else "Recorded pump times overlap (nominal timing)")
            }
            if(reasons.isNotEmpty())result+=candidate("pump","sessions",listOf(a.id,b.id),reasons,snapshot)
        }
        val feeds=repo.feeding.allFeedings().filter{syncToken("feedings",it.id) !in undecided}.sortedBy{it.id}
        timePairs(feeds, { it.start }, { maxOf(it.start + 120000, it.end ?: it.start) }) { a,b ->
            val reasons=buildList {
                if(abs(a.start-b.start)<=120000 && a.source==b.source && a.breastfeeding==b.breastfeeding && near(a.total,b.total) && optionalNear(a.breastfeedingVolume,b.breastfeedingVolume) && optionalNear(a.breastMilk,b.breastMilk) && optionalNear(a.formula,b.formula))add("Possible duplicate feeds")
                if(a.end!=null && b.end!=null && overlap(a.start,a.end,b.start,b.end))add("Feeding times overlap")
            }
            if(reasons.isNotEmpty())result+=candidate("feeding","feedings",listOf(a.id,b.id),reasons,snapshot)
        }
        val corrections=repo.db.syncDao().corrections()
        val corrected=corrections.filter{it.reason=="merge-duplicate"}.map{it.originalMovement}.toSet()
        val credits = corrections.groupBy { it.originalMovement }
            .mapValues { (_, items) -> items.sumOf { it.oldAmount - it.newAmount } }
        fun effective(m: Movement) = -m.delta - (credits[m.id] ?: 0L)
        val moves=repo.dao.allMovements().sortedBy{it.id};val bags=repo.dao.allBags().sortedBy{it.id}
        val movesByBag = moves.groupBy { it.bagId }
        moves.filter{it.delta<0 && it.id !in corrected}.groupBy{it.bagId}.values.forEach {group->
            timePairs(group, { it.time }, { it.time + 60000 }) { a,b ->
            if(a.kind==b.kind && effective(a)>0 && effective(a)==effective(b) && abs(a.time-b.time)<=60000)result+=candidate("withdrawal","movements",listOf(a.id,b.id),listOf("Possible duplicate Stash withdrawals"),snapshot,extra=stableJson(JSONObject().put(a.id,effective(a)).put(b.id,effective(b))))
        }}
        fun duplicateBag(a: Bag, b: Bag) =
            abs(a.stored - b.stored) <= 120000 && a.location == b.location && near(a.initial, b.initial)
        fun reviewBags(a: Bag, b: Bag, duplicate: Boolean) {
            val reasons = buildList {
                if (a.number == b.number) add("Bags share a numerical label")
                if (duplicate) add("Possible duplicate bags")
            }
            result += candidate("bag", "bags", listOf(a.id, b.id), reasons, snapshot)
        }
        timePairs(bags, { it.stored }, { it.stored + 120000 }) { a, b ->
            if (duplicateBag(a, b)) reviewBags(a, b, true)
        }
        bags.groupBy { it.number }.values.forEach { sameNumber ->
            pairs(sameNumber) { a, b -> if (!duplicateBag(a, b)) reviewBags(a, b, false) }
        }
        result += allocations(sessions, bags, snapshot)
        bags.forEach {bag->
            require(bag.initial in 1..Volume.MAX && bag.number>0 && bag.location in listOf("Fridge","Freezer","Deep Freezer")) {"Invalid bag"}
            val ledger=movesByBag[bag.id].orEmpty()
            ledger.forEach{m->require(m.time>=bag.stored && m.delta in -Volume.MAX..Volume.MAX && m.kind in listOf("ADD","TRANSFER","RETURN","CORRECTION","Feeding","Donation","Other","Discard")){"Invalid inventory operation"}}
            if(runCatching{validateInventoryLedger(bag,ledger)}.isFailure) {
                val material=JSONArray(ledger.map{snapshot.getValue("movements/${SyncRows.key("movements",it.id)}")}.sortedBy{it.key}.map{semantic(it)})
                val id=syncHash("inventory-v1:${bag.id}:${stableJson(material)}")
                result+=SyncConflict(id,"INVENTORY","Bag #${bag.number} inventory needs reconciliation",stableJson(JSONObject().put("category","inventory").put("bagId",bag.id).put("balance",ledger.sumOf{it.delta}).put("initial",bag.initial).put("groups",JSONArray()).put("rows",JSONArray(ledger.map{snapshot.getValue("movements/${SyncRows.key("movements",it.id)}").json()}))),JSONArray(listOf(bag.id)).toString())
            }
        }
        return result
    }
    /** Pumps whose linked bags exceed their output. The ID covers the exact pump and bag values. */
    internal fun allocations(sessions: List<Session>, bags: List<Bag>, snapshot: Map<String, SyncRow>): List<SyncConflict> {
        val bagsBySession = bags.filter { it.sourceSession != null }.groupBy { it.sourceSession }
        return sessions.mapNotNull { session ->
            val linked = bagsBySession[session.id].orEmpty()
            if (linked.sumOf { it.initial } <= session.volume) return@mapNotNull null
            val sessionRow = snapshot.getValue("sessions/${SyncRows.key("sessions", session.id)}")
            val rows = linked.map { snapshot.getValue("bags/${SyncRows.key("bags", it.id)}") }
            val values = JSONArray((listOf(sessionRow) + rows).map { it.json() })
            val id = syncHash("allocation-v1:${stableJson(values)}")
            val data = JSONObject().put("category", "pump-allocation").put("table", "sessions")
                .put("rows", JSONArray(listOf(sessionRow.json())))
            SyncConflict(id, "ALLOCATION", "Linked bags exceed measured pump output",
                stableJson(data), JSONArray(linked.map { it.id }).toString())
        }
    }
    private inline fun <T> timePairs(
        rows: List<T>, crossinline time: (T) -> Long, horizon: (T) -> Long, compare: (T, T) -> Unit
    ) {
        val ordered = rows.sortedBy(time)
        for ((index, row) in ordered.withIndex()) {
            val deadline = horizon(row)
            for (later in index + 1 until ordered.size) {
                val next = ordered[later]
                if (time(next) > deadline) break
                compare(row, next)
            }
        }
    }
    private inline fun <T> pairs(rows:List<T>,block:(T,T)->Unit){for(i in rows.indices)for(j in i+1 until rows.size)block(rows[i],rows[j])}
}
