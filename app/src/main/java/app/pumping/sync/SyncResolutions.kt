package app.pumping.sync

import app.pumping.data.*
import app.pumping.domain.*
import org.json.JSONArray
import org.json.JSONObject

fun canonicalAlias(aliases:List<SyncAlias>,table:String,id:String):String {
    var current=id;val seen=mutableSetOf<String>()
    while(true) {require(seen.add(current)){"Cyclic record alias"};val next=aliases.find{it.tableName==table && it.oldId==current}?.survivorId ?: return current;current=next}
}
private fun mergedNotes(a:String,b:String)=when {a.isBlank()->b;b.isBlank() || a==b->a;else->"$a\n\n$b"}
private suspend fun Repository.conflictIds(id:String,table:String):Pair<SyncConflict,List<String>> {
    val c=requireNotNull(db.syncDao().conflict(id)){"This conflict changed; refresh"};val j=JSONObject(c.data)
    require(j.optString("table")==table){"Choose the matching record correction"}
    val ids=j.getJSONArray("ids");require(ids.length()==2)
    return c to (0 until ids.length()).map{ids.getString(it)}
}
private suspend fun Repository.recordDecision(c:SyncConflict,action:String) {
    val groups=JSONObject(c.data).optJSONArray("groups") ?: JSONArray()
    db.syncDao().decision(SyncDecision(c.id,action,groups.toString()))
}
suspend fun Repository.mergeDuplicateSessions(conflict:String,survivorId:String?=null)=mutate("resolution") {
    val (c,ids)=conflictIds(conflict,"sessions");val rows=ids.map{requireNotNull(dao.session(it))}
    val survivor=survivorId?.let{id->rows.single{it.id==id}} ?: rows.minWith(compareBy<Session>{it.start}.thenBy{it.id});val other=rows.single{it.id!=survivor.id}
    require(dao.allocated(survivor.id)+dao.allocated(other.id)<=survivor.volume){"Review linked bag allocations before merging these pumps"}
    dao.linkedBags(other.id).forEach{dao.updateBag(it.copy(sourceSession=survivor.id))}
    dao.updateSession(survivor.copy(notes=mergedNotes(survivor.notes,other.notes),pumpProfileId=survivor.pumpProfileId ?: other.pumpProfileId,
        breastfedBefore=if(survivor.breastfedBefore==BreastfeedingStatus.UNKNOWN)other.breastfedBefore else survivor.breastfedBefore))
    db.syncDao().alias(SyncAlias("sessions",other.id,survivor.id));deleteSession(other.id,false)
    recordDecision(c,"merge-pump:${survivor.id}")
}
suspend fun Repository.mergeDuplicateFeedings(conflict:String,survivorId:String?=null)=mutate("resolution") {
    val (c,ids)=conflictIds(conflict,"feedings");val rows=ids.map{requireNotNull(feeding.feeding(it))}
    val survivor=survivorId?.let{id->rows.single{it.id==id}} ?: rows.minWith(compareBy<Feeding>{it.start}.thenBy{it.id});val other=rows.single{it.id!=survivor.id}
    feeding.updateFeeding(survivor.copy(notes=mergedNotes(survivor.notes,other.notes)))
    feeding.allWithdrawals().filter{it.feedingId==other.id}.forEach{feeding.updateWithdrawal(it.copy(feedingId=survivor.id))}
    db.syncDao().alias(SyncAlias("feedings",other.id,survivor.id));deleteFeeding(other.id)
    recordDecision(c,"merge-feed:${survivor.id}")
}
suspend fun Repository.mergeDuplicateBags(conflict:String,survivorId:String?=null)=mutate("resolution") {
    val (c,ids)=conflictIds(conflict,"bags");val rows=ids.map{requireNotNull(dao.bag(it))}
    val survivor=survivorId?.let{id->rows.single{it.id==id}} ?: rows.minWith(compareBy<Bag>{it.stored}.thenBy{it.id});val other=rows.single{it.id!=survivor.id}
    require(survivor.sourceSession==null || other.sourceSession==null || survivor.sourceSession==other.sourceSession){"Review originating pumps before merging these bags"}
    val moves=dao.allMovements();val originalAdd=requireNotNull(moves.singleOrNull{it.bagId==survivor.id && it.kind=="ADD"})
    moves.filter{it.bagId==other.id}.forEach {m->
        if(m.kind=="ADD") {db.syncDao().alias(SyncAlias("movements",m.id,originalAdd.id));SyncRows.write(db,SyncRow("movements",SyncRows.key("movements",m.id),null));dao.markDeleted(DeletionMarker("movement",m.id))}
        else {val j=JSONObject(SyncRows.read(db,"movements",SyncRows.key("movements",m.id)).single().value!!).put("bagId",survivor.id);SyncRows.write(db,SyncRow("movements",SyncRows.key("movements",m.id),stableJson(j)))}
    }
    feeding.allWithdrawals().filter{it.bagId==other.id}.forEach{feeding.updateWithdrawal(it.copy(bagId=survivor.id))}
    dao.updateBag(survivor.copy(notes=mergedNotes(survivor.notes,other.notes),sourceSession=survivor.sourceSession ?: other.sourceSession))
    db.syncDao().alias(SyncAlias("bags",other.id,survivor.id));deleteBag(other.id,false)
    recordDecision(c,"merge-bag:${survivor.id}")
}
/** Corrects a recorded allocation, not baby consumption. Original claim and the correction both survive. */
suspend fun Repository.correctWithdrawal(conflict:String,movementId:String,newAmount:Long,targetBag:String?=null,duplicateOf:String?=null)=mutate("resolution") {
    val c=requireNotNull(db.syncDao().conflict(conflict)){"This conflict changed; refresh"}
    val move=requireNotNull(dao.allMovements().find{it.id==movementId});require(move.delta<0)
    val originalAmount=-move.delta
    val already=db.syncDao().corrections().filter{it.originalMovement==move.id}.sumOf{it.oldAmount-it.newAmount}
    val current=originalAmount-already
    require(current>0)
    val destination=targetBag ?: move.bagId
    require(newAmount in 0..current && (destination==move.bagId || newAmount==current)){"Enter a valid remaining allocation or correct the source bag"}
    duplicateOf?.let {id->val other=requireNotNull(dao.allMovements().find{it.id==id});require(other.bagId==move.bagId && other.delta==move.delta && other.kind==move.kind && other.id!=move.id)}
    val credit=if(destination==move.bagId)current-newAmount else current
    require(credit>0){"The allocation is unchanged"}
    val correction=Movement(bagId=move.bagId,time=move.time,kind="CORRECTION",delta=credit,notes="Explicit synchronization allocation correction")
    dao.insertMovement(correction)
    var replacement:String?=null
    if(destination!=move.bagId) {
        sync.requireAvailable(destination);val bag=requireNotNull(dao.bag(destination));require(move.time>=bag.stored && current<=dao.remaining(destination)){"The corrected bag does not have this milk available at the recorded time"}
        val next=move.copy(id=newId(),bagId=destination,delta=-current);dao.insertMovement(next);replacement=next.id
        validateInventoryLedger(bag,dao.allMovements().filter{it.bagId==bag.id})
    }
    val correctionId = newId()
    db.syncDao().correction(SyncCorrection(correctionId,move.id,correction.id,replacement,current,if(destination==move.bagId)newAmount else 0,if(duplicateOf!=null)"merge-duplicate" else if(destination!=move.bagId)"correct-source" else "adjust-amount",System.currentTimeMillis()))
    duplicateOf?.let{db.syncDao().alias(SyncAlias("movements",move.id,it))}
    val bag=requireNotNull(dao.bag(move.bagId));validateInventoryLedger(bag,dao.allMovements().filter{it.bagId==bag.id})
    recordDecision(c,"correct-withdrawal:$correctionId")
}
suspend fun Repository.saveSharedJourney(value:SharedJourney,initializeOnly:Boolean=false)=mutate {
    if(!initializeOnly || db.syncDao().currentJourney()==null) {
        require(value.name.length<=1000 && value.start.length<=32 && value.end.length<=32)
        if(value.start.isNotBlank() && value.end.isNotBlank())require(!java.time.LocalDate.parse(value.end).isBefore(java.time.LocalDate.parse(value.start))){"Goal end must not precede start"}
        db.syncDao().journey(value)
    }
}
