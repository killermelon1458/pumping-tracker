package app.pumping.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.pumping.ui.foundation.LocalAppRoles
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pumping.PumpViewModel
import app.pumping.data.*
import app.pumping.domain.Volume
import app.pumping.sync.*
import org.json.JSONArray
import org.json.JSONObject

fun bagLabel(bag:Bag,all:List<Bag>):String {
    if(all.count{it.number==bag.number}<2)return "#${bag.number}"
    val origin=bag.originId.ifEmpty{historicalOrigin(bag.id)}
    val suffix=if(all.count{it.number==bag.number && it.originId.ifEmpty{historicalOrigin(it.id)}==origin}>1)" · ${syncHash(bag.id).take(6)}" else ""
    return "#${bag.number} · ${if(origin.startsWith("history-"))"History" else "Device"} ${syncHash(origin).take(6)}$suffix"
}
@Composable
fun SyncReviewScreen(vm:PumpViewModel,s:Settings,close:()->Unit,focus: String? = null,
                     onBack: (() -> Unit)? = close, ownBack: Boolean = true, manualRecord:(String,String,String)->Unit) {
    val conflicts by vm.syncConflicts.collectAsStateWithLifecycle()
    val bags by vm.bags.collectAsStateWithLifecycle()
    var confirmation by remember{mutableStateOf<Pair<String,()->Unit>?>(null)}
    BackHandler(enabled = ownBack, onBack = close)
    // Top-left Back and title as on every Settings page (followup 17 CP8); the review content itself is unchanged
    // (its redesign is deferred). Hosted in Settings, the shell handles system Back and two panes show no Back.
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onBack, Modifier.testTag("conflicts-back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            else Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Conflict review", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Text("Synchronization", style = MaterialTheme.typography.bodySmall, color = LocalAppRoles.current.supporting)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("sync-conflicts"),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(conflicts.isEmpty())item{CardBlock{Text("No unresolved conflicts")}}
            items(conflicts.sortedBy { it.id != focus },key={it.id}) {c->
                var expanded by rememberSaveable(c.id, focus){mutableStateOf(c.id == focus)}
                val data=JSONObject(c.data)
                val array=data.optJSONArray("rows") ?: JSONArray()
                val rows=(0 until array.length()).map {i->val j=array.getJSONObject(i);SyncRow.from(j.optJSONObject("change") ?: j)}
                val table=data.optString("table").ifEmpty{rows.firstOrNull()?.table.orEmpty()}
                val competing = c.kind in listOf("STRUCTURAL", "DELETE_EDIT", "RESOLUTION")
                val currentRows = rows.filter { it.value != null }.distinctBy { it.token }
                var selected by rememberSaveable(c.id){mutableIntStateOf(currentRows.indices.minByOrNull {index->val j=JSONObject(currentRows[index].value!!);j.optLong("start",j.optLong("stored",j.optLong("time",0)))} ?: 0)}
                CardBlock(Modifier.testTag("conflict-${c.id}")) {
                    Text(c.summary,style=MaterialTheme.typography.titleMedium)
                    TextButton({expanded=!expanded}){Text(if(expanded)"Hide details" else "Review")}
                    if(expanded) {
                        if (!competing) currentRows.forEachIndexed {index,row->val j=JSONObject(row.value!!)
                            Row {RadioButton(selected==index,{selected=index});Column(Modifier.weight(1f)) {
                                val at=j.optLong("start",j.optLong("stored",j.optLong("time",0)))
                                if(at>0)Text(dateTime(at,s))
                                if(j.has("volume") || j.has("total") || j.has("initial") || j.has("delta"))Text(quantity(j.optLong("volume",j.optLong("total",j.optLong("initial",kotlin.math.abs(j.optLong("delta"))))),s))
                                if(j.has("number"))Text("Bag #${j.getInt("number")}")
                                if(j.optString("notes").isNotBlank())Text(j.getString("notes"))
                            }}
                        }
                        if(competing) {
                            val entries=(0 until array.length()).map{array.getJSONObject(it)}.filter{it.has("group")}.groupBy{it.getString("group")}
                            entries.entries.forEachIndexed {index,(group,values)->
                                val deletion=values.any{val r=SyncRow.from(it.getJSONObject("change"));r.value==null && r.table in listOf("sessions","feedings","bags","pump_profiles","formula_profiles")}
                                val label = when {
                                    group.endsWith(":retain-current") -> if (data.optString("reviewReason") == "RESTORE") "Keep deletion" else "Keep current records"
                                    group.endsWith(":accept-backup") -> if (data.optString("reviewReason") == "RESTORE") "Restore backup records" else "Use backup records"
                                    deletion -> "Confirm deletion"
                                    else -> "Use recorded version ${index + 1}"
                                }
                                Column {
                                    Text("Version ${index + 1}", style = MaterialTheme.typography.titleSmall)
                                    values.forEach { entry ->
                                        val row = SyncRow.from(entry.getJSONObject("change"))
                                        val value = row.value
                                        if (value != null && row.table == table) {
                                            val record = JSONObject(value)
                                            val at = record.optLong("start", record.optLong("stored", record.optLong("time")))
                                            if (at > 0) Text(dateTime(at, s))
                                            val amount = listOf("volume", "total", "initial", "delta").firstOrNull(record::has)
                                            if (amount != null && !record.isNull(amount)) Text(quantity(record.getLong(amount), s))
                                            if (record.has("activeSeconds")) Text("${record.getLong("activeSeconds") / 60} min active")
                                            if (record.has("number")) Text("Bag #${record.getInt("number")}")
                                            if (record.optString("notes").isNotBlank()) Text(record.getString("notes"))
                                        }
                                    }
                                    if (deletion) Text("This version removes a record.")
                                    TextButton({confirmation=label to {vm.launch{vm.repo.sync.selectVersion(c.id,group)}}}){Text(label)}
                                }
                            }
                        } else {
                            TextButton({confirmation="Keep both records? Inventory must remain valid." to {vm.launch{vm.repo.sync.keepBoth(c.id)}}},Modifier.testTag("keep-both-${c.id}")){Text("Keep both")}
                            if(table in listOf("sessions","feedings","bags") && currentRows.size==2) {
                                val chosen=JSONObject(currentRows[selected].value!!).getString("id")
                                TextButton({confirmation="Merge duplicate records using the selected time and quantity? Quantities and durations will not be added." to {vm.launch{when(table){"sessions"->vm.repo.mergeDuplicateSessions(c.id,chosen);"feedings"->vm.repo.mergeDuplicateFeedings(c.id,chosen);else->vm.repo.mergeDuplicateBags(c.id,chosen)}}}}){Text("Merge duplicates")}
                            }
                        }
                        if(table in listOf("sessions","feedings") && currentRows.isNotEmpty()) {
                            val id=JSONObject(currentRows[selected].value!!).getString("id")
                            TextButton({manualRecord(table,id,c.id)}){Text("Correct record manually")}
                        }
                        if(table=="bags" && currentRows.isNotEmpty()) {
                            val row=currentRows[selected];val original=JSONObject(row.value!!)
                            var number by rememberSaveable(c.id,selected){mutableStateOf(original.getInt("number").toString())}
                            var notes by rememberSaveable(c.id,selected){mutableStateOf(original.optString("notes"))}
                            Field("Bag number",number,{number=it},true);Field("Bag notes",notes,{notes=it})
                            TextButton({confirmation="Save corrected bag details? Physical labels are not automatically changed." to {vm.launch{val n=number.toIntOrNull();require(n!=null && n>0){"Enter a positive bag number"};val updated=JSONObject(row.value!!).put("number",n).put("notes",notes);vm.repo.sync.manual(c.id,listOf(row.copy(value=stableJson(updated))))}}}){Text("Save correction")}
                        }
                        if(data.optString("category") in listOf("inventory","withdrawal")) {
                            val claims=currentRows.filter{JSONObject(it.value!!).optLong("delta")<0}
                            var claimIndex by rememberSaveable(c.id){mutableIntStateOf(claims.lastIndex.coerceAtLeast(0))}
                            claims.forEachIndexed {index,row->val j=JSONObject(row.value!!);FilterChip(claimIndex==index,{claimIndex=index},label={Text("${dateTime(j.getLong("time"),s)} · ${quantity(-j.getLong("delta"),s)}")})}
                            claims.getOrNull(claimIndex)?.let {row->val j=JSONObject(row.value!!);val movement=j.getString("id");val source=j.getString("bagId")
                                var amount by rememberSaveable(c.id,claimIndex){mutableStateOf(Volume.format(-j.getLong("delta"),s.stashInputUnit,5))}
                                var target by rememberSaveable(c.id,claimIndex){mutableStateOf(source)}
                                if(c.kind=="INVENTORY") {
                                    val available=-j.getLong("delta")+data.optLong("balance")
                                    if(available>=0 && available < -j.getLong("delta"))TextButton({amount=Volume.format(available,s.stashInputUnit,5)}){Text("Use remaining ${quantity(available,s)}")}
                                    if(data.optLong("balance")<0)Text("Recorded shortage: ${quantity(-data.getLong("balance"),s)}. Intake remains unchanged.")
                                }
                                QuantityField("Corrected withdrawal (${s.stashInputUnit})",amount,{amount=it})
                                Text("Source bag")
                                bags.filter{!it.held || it.bag.id==source}.forEach {b->FilterChip(target==b.bag.id,{target=b.bag.id},label={Text(bagLabel(b.bag,bags.map{it.bag}))})}
                                TextButton({confirmation="Correct the inventory allocation? This does not change feeding intake." to {vm.launch{vm.repo.correctWithdrawal(c.id,movement,Volume.parse(amount,s.stashInputUnit),target)}}}){Text("Save allocation correction")}
                                if(data.optString("category")=="withdrawal" && claims.size==2)TextButton({confirmation="Treat these as one physical withdrawal? Keep the selected claim and neutralize only the duplicate stock effect." to {vm.launch{val other=JSONObject(claims[1-claimIndex].value!!);vm.repo.correctWithdrawal(c.id,other.getString("id"),0,duplicateOf=movement)}}}){Text("Merge duplicate withdrawals")}
                            }
                        }
                    }
                }
            }
        }
    }
    confirmation?.let{(text,action)->Confirm("Resolve conflict?",text,{confirmation=null},{confirmation=null;action()})}
}


internal fun List<SyncConflict>.recordConflictIds(): Map<String, String> = buildMap {
    this@recordConflictIds.forEach { conflict ->
        val affected = JSONArray(conflict.bags)
        for (index in 0 until affected.length()) {
            putIfAbsent("bags/${affected.getString(index)}", conflict.id)
        }
        val rows = JSONObject(conflict.data).optJSONArray("rows") ?: return@forEach
        for (index in 0 until rows.length()) {
            val entry = rows.getJSONObject(index)
            val row = SyncRow.from(entry.optJSONObject("change") ?: entry)
            val (_, values) = SyncRows.clauses(row.table, row.key)
            if (values.size == 1) putIfAbsent("${row.table}/${values[0]}", conflict.id)
        }
    }
}

@Composable
internal fun RecordConflictWarning(onReview: () -> Unit) {
    IconButton(onReview) {
        Icon(Icons.Outlined.Warning, contentDescription = "Review synchronization conflict",
            tint = MaterialTheme.colorScheme.error)
    }
}
