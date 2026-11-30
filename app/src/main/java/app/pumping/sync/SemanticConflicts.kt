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
    suspend fun detect(repo:Repository):List<SyncConflict> {
        val snapshot=SyncRows.snapshot(repo.db);val result=mutableListOf<SyncConflict>()
        val sessions=repo.dao.allSessions().sortedBy{it.id}
        pairs(sessions){a,b->
            val reasons=buildList {
                if(abs(a.start-b.start)<=120000 && abs(a.activeSeconds-b.activeSeconds)<=60 && near(a.volume,b.volume))add("Possible duplicate pumps")
                if(overlap(a.start,a.end,b.start,b.end))add(if(a.elapsedKnown && b.elapsedKnown)"Pump times overlap" else "Recorded pump times overlap (nominal timing)")
            }
            if(reasons.isNotEmpty())result+=candidate("pump","sessions",listOf(a.id,b.id),reasons,snapshot)
        }
        val feeds=repo.feeding.allFeedings().sortedBy{it.id}
        pairs(feeds){a,b->
            val reasons=buildList {
                if(abs(a.start-b.start)<=120000 && a.source==b.source && a.breastfeeding==b.breastfeeding && near(a.total,b.total) && optionalNear(a.breastfeedingVolume,b.breastfeedingVolume) && optionalNear(a.breastMilk,b.breastMilk) && optionalNear(a.formula,b.formula))add("Possible duplicate feeds")
                if(a.end!=null && b.end!=null && overlap(a.start,a.end,b.start,b.end))add("Feeding times overlap")
            }
            if(reasons.isNotEmpty())result+=candidate("feeding","feedings",listOf(a.id,b.id),reasons,snapshot)
        }
        val corrections=repo.db.syncDao().corrections()
        val corrected=corrections.filter{it.reason=="merge-duplicate"}.map{it.originalMovement}.toSet()
        fun effective(m:Movement)= -m.delta-corrections.filter{it.originalMovement==m.id}.sumOf{it.oldAmount-it.newAmount}
        val moves=repo.dao.allMovements().sortedBy{it.id};val bags=repo.dao.allBags().sortedBy{it.id}
        moves.filter{it.delta<0 && it.id !in corrected}.groupBy{it.bagId}.values.forEach {group->pairs(group){a,b->
            if(a.kind==b.kind && effective(a)>0 && effective(a)==effective(b) && abs(a.time-b.time)<=60000)result+=candidate("withdrawal","movements",listOf(a.id,b.id),listOf("Possible duplicate Stash withdrawals"),snapshot,extra=stableJson(JSONObject().put(a.id,effective(a)).put(b.id,effective(b))))
        }}
        pairs(bags){a,b->
            val duplicate=abs(a.stored-b.stored)<=120000 && a.location==b.location && near(a.initial,b.initial)
            val reasons=buildList {if(a.number==b.number)add("Bags share a numerical label");if(duplicate)add("Possible duplicate bags")}
            if(reasons.isNotEmpty())result+=candidate("bag","bags",listOf(a.id,b.id),reasons,snapshot)
        }
        val bagsBySession = bags.filter { it.sourceSession != null }.groupBy { it.sourceSession }
        for (session in sessions) {
            val linked = bagsBySession[session.id].orEmpty()
            if (linked.sumOf { it.initial } <= session.volume) continue
            val sessionRow = snapshot.getValue("sessions/${SyncRows.key("sessions", session.id)}")
            val rows = linked.map { snapshot.getValue("bags/${SyncRows.key("bags", it.id)}") }
            val values = JSONArray((listOf(sessionRow) + rows).map { it.json() })
            val id = syncHash("allocation-v1:${stableJson(values)}")
            val data = JSONObject().put("category", "pump-allocation").put("table", "sessions")
                .put("rows", JSONArray(listOf(sessionRow.json())))
            result += SyncConflict(id, "ALLOCATION", "Linked bags exceed measured pump output",
                stableJson(data), JSONArray(linked.map { it.id }).toString())
        }
        bags.forEach {bag->
            require(bag.initial in 1..Volume.MAX && bag.number>0 && bag.location in listOf("Fridge","Freezer","Deep Freezer")) {"Invalid bag"}
            val ledger=moves.filter{it.bagId==bag.id}
            ledger.forEach{m->require(m.time>=bag.stored && m.delta in -Volume.MAX..Volume.MAX && m.kind in listOf("ADD","TRANSFER","RETURN","CORRECTION","Feeding","Donation","Other","Discard")){"Invalid inventory operation"}}
            if(runCatching{validateInventoryLedger(bag,ledger)}.isFailure) {
                val material=JSONArray(ledger.map{snapshot.getValue("movements/${SyncRows.key("movements",it.id)}")}.sortedBy{it.key}.map{semantic(it)})
                val id=syncHash("inventory-v1:${bag.id}:${stableJson(material)}")
                result+=SyncConflict(id,"INVENTORY","Bag #${bag.number} inventory needs reconciliation",stableJson(JSONObject().put("category","inventory").put("bagId",bag.id).put("balance",ledger.sumOf{it.delta}).put("initial",bag.initial).put("groups",JSONArray()).put("rows",JSONArray(ledger.map{snapshot.getValue("movements/${SyncRows.key("movements",it.id)}").json()}))),JSONArray(listOf(bag.id)).toString())
            }
        }
        return result
    }
    private inline fun <T> pairs(rows:List<T>,block:(T,T)->Unit){for(i in rows.indices)for(j in i+1 until rows.size)block(rows[i],rows[j])}
}
