package app.pumping.data

import app.pumping.domain.Volume
import app.pumping.sync.*
import org.json.*

internal fun formulaJson(p: FormulaProfile) = JSONObject().put("id",p.id).put("name",p.name).put("brand",p.brand).put("variant",p.variant).put("notes",p.notes).put("archived",p.archived).put("created",p.created).put("updated",p.updated).put("revision",p.revision)
internal fun feedingJson(f: Feeding) = JSONObject().put("id",f.id).put("start",f.start).put("end",f.end ?: JSONObject.NULL).put("total",f.total).put("source",f.source.name).put("breastfeeding",f.breastfeeding).put("breastfeedingVolume",f.breastfeedingVolume ?: JSONObject.NULL).put("breastMilk",f.breastMilk ?: JSONObject.NULL).put("formula",f.formula ?: JSONObject.NULL).put("formulaProfileId",f.formulaProfileId ?: JSONObject.NULL).put("formulaName",f.formulaName).put("notes",f.notes).put("created",f.created).put("updated",f.updated).put("revision",f.revision)
internal fun withdrawalJson(w: FeedingWithdrawal) = JSONObject().put("id",w.id).put("feedingId",w.feedingId ?: JSONObject.NULL).put("feedingRecordId",w.feedingRecordId).put("feedingStart",w.feedingStart).put("bagId",w.bagId ?: JSONObject.NULL).put("bagRecordId",w.bagRecordId).put("bagNumber",w.bagNumber).put("amount",w.amount).put("time",w.time).put("movementId",w.movementId ?: JSONObject.NULL).put("movementRecordId",w.movementRecordId).put("reversedAt",w.reversedAt ?: JSONObject.NULL).put("reversalMovementId",w.reversalMovementId ?: JSONObject.NULL).put("reversalRecordId",w.reversalRecordId ?: JSONObject.NULL).put("created",w.created).put("updated",w.updated).put("revision",w.revision)

internal data class FeedingBackupData(val formulas: List<FormulaProfile> = emptyList(), val feedings: List<Feeding> = emptyList(), val withdrawals: List<FeedingWithdrawal> = emptyList())

private fun JSONObject.exactLong(k: String): Long {
    require(get(k) is Number) { "Invalid numeric field: $k" }
    return get(k).toString().toBigDecimal().longValueExact()
}
private fun JSONObject.optionalLong(k: String) = if(isNull(k)) null else exactLong(k)
private fun JSONObject.optionalString(k: String) = if(isNull(k)) null else getString(k)

internal fun parseFeedingBackup(root: JSONObject, version: Int): FeedingBackupData {
    if (version < 5) return FeedingBackupData()
    fun objects(key: String, schema: Set<String>): List<JSONObject> {
        val a=root.getJSONArray(key);require(a.length()<=100000)
        return (0 until a.length()).map { a.getJSONObject(it).also { j -> require(j.keys().asSequence().toSet()==schema) { "Unsupported or missing feeding backup fields" } } }
    }
    val formulas=objects("formula_profiles",setOf("id","name","brand","variant","notes","archived","created","updated","revision")).map { j ->
        require(j.get("archived") is Boolean)
        FormulaProfile(j.getString("id"),j.getString("name"),j.getString("brand"),j.getString("variant"),j.getString("notes"),j.getBoolean("archived"),j.exactLong("created"),j.exactLong("updated"),j.exactLong("revision")).also(::validateFormulaProfile)
    }
    val feedings=objects("feedings",setOf("id","start","end","total","source","breastMilk","formula","formulaProfileId","formulaName","notes","created","updated","revision") + if(version>=6)setOf("breastfeeding","breastfeedingVolume") else emptySet()).map { j ->
        if(version>=6)require(j.get("breastfeeding") is Boolean)
        Feeding(j.getString("id"),j.exactLong("start"),j.optionalLong("end"),j.exactLong("total"),FeedingSource.valueOf(j.getString("source")),j.optionalLong("breastMilk"),j.optionalLong("formula"),j.optionalString("formulaProfileId"),j.getString("formulaName"),j.getString("notes"),j.exactLong("created"),j.exactLong("updated"),j.exactLong("revision"),if(version>=6)j.getBoolean("breastfeeding") else false,if(version>=6)j.optionalLong("breastfeedingVolume") else null).also(::validateFeeding)
    }
    val withdrawals=objects("feeding_withdrawals",setOf("id","feedingId","feedingRecordId","feedingStart","bagId","bagRecordId","bagNumber","amount","time","movementId","movementRecordId","reversedAt","reversalMovementId","reversalRecordId","created","updated","revision")).map { j ->
        FeedingWithdrawal(j.getString("id"),j.optionalString("feedingId"),j.getString("feedingRecordId"),j.exactLong("feedingStart"),j.optionalString("bagId"),j.getString("bagRecordId"),Math.toIntExact(j.exactLong("bagNumber")),j.exactLong("amount"),j.exactLong("time"),j.optionalString("movementId"),j.getString("movementRecordId"),j.optionalLong("reversedAt"),j.optionalString("reversalMovementId"),j.optionalString("reversalRecordId"),j.exactLong("created"),j.exactLong("updated"),j.exactLong("revision"))
    }
    require(formulas.map{it.id}.distinct().size==formulas.size && feedings.map{it.id}.distinct().size==feedings.size && withdrawals.map{it.id}.distinct().size==withdrawals.size) { "Duplicate feeding/formula/withdrawal IDs" }
    require(formulas.map{it.name.lowercase(java.util.Locale.ROOT)}.distinct().size==formulas.size) { "Duplicate formula names" }
    require(feedings.all { f -> f.formulaProfileId==null || formulas.any{it.id==f.formulaProfileId} }) { "Missing formula profile in backup" }
    return FeedingBackupData(formulas,feedings,withdrawals)
}

internal fun validateWithdrawalLinks(rows: List<FeedingWithdrawal>, feedings: List<Feeding>, bags: List<Bag>, moves: List<Movement>, resolve: (String,String)->String = {_,id->id}, historicalLabels:Boolean=false) {
    require(rows.map{it.movementRecordId}.distinct().size==rows.size) { "Duplicate inventory operation identity" }
    val reversalIds=rows.mapNotNull{it.reversalRecordId};require(reversalIds.distinct().size==reversalIds.size && reversalIds.none { id -> rows.any{it.movementRecordId==id} }) { "Duplicate reversal operation identity" }
    for(w in rows) {
        require(listOf(w.id,w.feedingRecordId,w.bagRecordId,w.movementRecordId).all{it.isNotBlank() && it.length<=512}) { "Invalid withdrawal identity" }
        require(w.amount in 1..Volume.MAX && w.bagNumber>0 && w.time>=0 && w.feedingStart>=0 && w.created>=0 && w.updated>=w.created && w.revision>0) { "Invalid withdrawal metadata" }
        require(w.feedingId==null || (w.feedingId==resolve("feedings",w.feedingRecordId) && feedings.any{it.id==w.feedingId})) { "Missing feeding relationship" }
        require(w.bagId==null || (w.bagId==resolve("bags",w.bagRecordId) && bags.any{it.id==w.bagId && (historicalLabels || it.number==w.bagNumber) && w.time>=it.stored})) { "Missing bag relationship" }
        require(w.movementId==null || (w.movementId==w.movementRecordId && w.bagId!=null && moves.any{it.id==w.movementId && it.bagId==w.bagId && it.kind=="Feeding" && it.delta== -w.amount && it.time==w.time})) { "Invalid linked withdrawal movement" }
        if(w.reversedAt==null) require(w.reversalMovementId==null && w.reversalRecordId==null) { "Unexpected reversal relationship" }
        else {
            require(w.reversedAt>=w.time && !w.reversalRecordId.isNullOrBlank()) { "Invalid reversal time or identity" }
            require(w.reversalMovementId==null || (w.reversalMovementId==w.reversalRecordId && w.bagId!=null && moves.any{it.id==w.reversalMovementId && it.bagId==w.bagId && it.kind=="RETURN" && it.delta==w.amount && it.time==w.reversedAt})) { "Invalid linked reversal" }
        }
    }
    require(moves.filter{it.kind=="RETURN"}.all { m -> rows.count{it.reversalMovementId==m.id}==1 }) { "Return movement requires its explicit reversal record" }
}

internal suspend fun Repository.mergeFeedingBackup(input: FeedingBackupData, deleted: DeletedRecords, bags: List<Bag>, moves: List<Movement>) {
    val formulas=input.formulas.filterNot { deleted.contains("formula",it.id) }
    val feedings=input.feedings.filterNot { deleted.contains("feeding",it.id) }.map {
        if(it.formulaProfileId?.let { id -> deleted.contains("formula",id) }==true) it.copy(formulaProfileId=null) else it
    }
    val withdrawals=input.withdrawals.filterNot { deleted.contains("feeding-withdrawal",it.id) }.map { w ->
        w.copy(feedingId=w.feedingId?.takeUnless { deleted.contains("feeding",it) },
            bagId=w.bagId?.takeUnless(deleted::bag),movementId=w.movementId?.takeUnless { deleted.movement(it) || deleted.bag(w.bagRecordId) },
            reversalMovementId=w.reversalMovementId?.takeUnless { deleted.movement(it) || deleted.bag(w.bagRecordId) })
    }
    val oldP=feeding.allFormulas().associateBy{it.id};val oldF=feeding.allFeedings().associateBy{it.id};val oldW=feeding.allWithdrawals().associateBy{it.id}
    require(formulas.all{ oldP[it.id]?.let { old -> old==it } ?: true } && feedings.all{oldF[it.id]?.let{old->old==it}?:true} && withdrawals.all{oldW[it.id]?.let{old->old==it}?:true}) { "Feeding/formula/withdrawal IDs conflict. Import changed nothing." }
    require(formulas.all { p -> oldP.values.none{it.id!=p.id && it.name.equals(p.name,true)} }) { "Formula names conflict" }
    val combinedW=oldW.values.toList()+withdrawals.filter{it.id !in oldW}
    val aliases=db.syncDao().aliases()
    validateWithdrawalLinks(combinedW,oldF.values.toList()+feedings.filter{it.id !in oldF},bags,moves,{table,id->canonicalAlias(aliases,table,id)},historicalLabels=true)
    formulas.filter{it.id !in oldP}.forEach { feeding.insertFormula(it) }
    feedings.filter{it.id !in oldF}.forEach { feeding.insertFeeding(it) }
    withdrawals.filter{it.id !in oldW}.forEach { feeding.insertWithdrawal(it) }
}

internal suspend fun Repository.clearAllRecordsForReplacement() {
    feeding.clearWithdrawals();feeding.clearFeedings();feeding.clearFormulas()
    dao.clearMovements();dao.clearBags();dao.clearSessions();dao.clearPumpProfiles()
    dao.clearLegacyRecords();dao.clearLegacyMetadata();dao.clearDeletions()
    listOf("sync_corrections","sync_decisions","sync_reviews","sync_imports","sync_aliases","shared_journey").forEach{db.openHelper.writableDatabase.execSQL("DELETE FROM `$it`")}
}
