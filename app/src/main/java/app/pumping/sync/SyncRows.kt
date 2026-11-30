package app.pumping.sync

import app.pumping.data.PumpDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Internal persisted domain encoding, NOT the draft authenticated network protocol. */
fun stableJson(value:Any?):String=when(value) {
    null,JSONObject.NULL->"null"
    is JSONObject->value.keys().asSequence().toList().sorted().joinToString(",","{","}"){JSONObject.quote(it)+":"+stableJson(value.get(it))}
    is JSONArray->(0 until value.length()).joinToString(",","[","]"){stableJson(value.get(it))}
    is String->JSONObject.quote(value)
    is Boolean,is Number->value.toString()
    else->error("Unsupported internal value")
}
fun syncHash(text:String)=MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
fun historicalOrigin(id:String)="history-"+syncHash(id).take(16)

data class SyncRow(val table:String,val key:String,val value:String?) {
    val token get()="$table/$key"
    fun json()=JSONObject().put("table",table).put("key",key).put("value",value?.let(::JSONObject) ?: JSONObject.NULL)
    companion object {fun from(j:JSONObject)=SyncRow(j.getString("table"),j.getString("key"),if(j.isNull("value"))null else stableJson(j.getJSONObject("value")))}
}
object SyncRows {
    // Parent-before-child order. Private preferences, alarm state, credentials and routes are deliberately absent.
    val tables=linkedMapOf(
        "pump_profiles" to listOf("id"),"formula_profiles" to listOf("id"),"sessions" to listOf("id"),
        "bags" to listOf("id"),"movements" to listOf("id"),"feedings" to listOf("id"),
        "feeding_withdrawals" to listOf("id"),"session_phases" to listOf("id"),
        "legacy_records" to listOf("kind","id"),"deletions" to listOf("kind","id"),
        "shared_journey" to listOf("id"),"sync_corrections" to listOf("id"),"sync_aliases" to listOf("tableName","oldId"),
        "sync_imports" to listOf("id"),"sync_reviews" to listOf("id"),"sync_decisions" to listOf("id"))
    private fun hex(s:String)=s.toByteArray(Charsets.UTF_8).joinToString(""){"%02X".format(it)}
    private fun unhex(s:String):String {require(s.length%2==0 && s.all{it in "0123456789abcdefABCDEF"});return s.chunked(2).map{it.toInt(16).toByte()}.toByteArray().toString(Charsets.UTF_8)}
    fun key(table:String,j:JSONObject)=requireNotNull(tables[table]).joinToString(":"){hex(j.get(it).toString())}
    fun key(table:String,id:String)=key(table,JSONObject().put("id",id))
    fun clauses(table:String,key:String):Pair<String,Array<String>> {
        val names=requireNotNull(tables[table]);val values=key.split(':').map(::unhex);require(values.size==names.size)
        return names.joinToString(" AND "){"`$it`=?"} to values.toTypedArray()
    }
    fun read(db:PumpDatabase,table:String,key:String?=null):List<SyncRow> {
        require(table in tables)
        val condition=key?.let{clauses(table,it)}
        return db.openHelper.writableDatabase.query("SELECT * FROM `$table`"+(condition?.let{" WHERE ${it.first}"} ?: ""),condition?.second ?: emptyArray()).use { c ->
            buildList {while(c.moveToNext()) {
                val j=JSONObject();c.columnNames.forEachIndexed { i,n -> j.put(n,when(c.getType(i)){0->JSONObject.NULL;1->c.getLong(i);3->c.getString(i);else->error("Unsupported domain storage type")}) }
                add(SyncRow(table,key(table,j),stableJson(j)))
            }}
        }
    }
    fun snapshot(db:PumpDatabase)=tables.keys.flatMap{read(db,it)}.associateBy{it.token}
    fun write(db:PumpDatabase,row:SyncRow) {
        val sql=db.openHelper.writableDatabase;val (where,args)=clauses(row.table,row.key)
        if(row.value==null){sql.execSQL("DELETE FROM `${row.table}` WHERE $where",args);return}
        val j=JSONObject(row.value);require(key(row.table,j)==row.key)
        val columns=sql.query("PRAGMA table_info(`${row.table}`)").use{c->buildSet{while(c.moveToNext())add(c.getString(1))}}
        require(j.keys().asSequence().toSet()==columns){"Unsupported domain columns"}
        val keys=j.keys().asSequence().toList().sorted();val values=keys.map{j.get(it).let{v->if(v==JSONObject.NULL)null else v}}.toTypedArray()
        if(read(db,row.table,row.key).isEmpty()) sql.execSQL("INSERT INTO `${row.table}` (${keys.joinToString{ "`$it`" }}) VALUES (${keys.joinToString{"?"}})",values)
        else sql.execSQL("UPDATE `${row.table}` SET ${keys.joinToString{"`$it`=?"}} WHERE $where",(values.toList()+args.toList()).toTypedArray())
    }
}
