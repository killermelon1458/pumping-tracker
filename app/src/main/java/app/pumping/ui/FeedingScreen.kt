package app.pumping.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pumping.data.*
import app.pumping.domain.*

@Composable
fun FeedingScreen(records:List<Feeding>,s:Settings,now:Long,log:()->Unit,edit:(Feeding)->Unit,reminder:()->Unit,
    conflicts: Map<String, String> = emptyMap(), review: (String) -> Unit = {}, headerControls: (@Composable () -> Unit)? = null,
    headerTrailing: (@Composable () -> Unit)? = null,
) {
    val ordered=records.sortedWith(compareByDescending<Feeding>{it.start}.thenBy{it.id})
    val previous=ordered.sortedBy{it.start}.zipWithNext().associate{(a,b)->b.id to a}
    val last=latestFeeding(records,now)
    LazyColumn(Modifier.fillMaxSize().testTag("feeding-history"),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        item {LastLog("Last feed",last?.let{"${gap((now-it.start).coerceAtLeast(0))} ago · started"} ?: "Your journey starts here","last-feeding",headerControls,headerTrailing)}
        item {LogActions(listOf(LogAction("Set reminder",Icons.Outlined.Alarm,reminder,"set-feeding-reminder"),LogAction("Log feed",Icons.Outlined.Add,log,"log-feeding")))}
        if(ordered.isEmpty()) item {CardBlock {
            Text("Record your first feed",fontWeight=FontWeight.Bold)
            Text("Quickly log a feeding. Your records stay on this device.")
        }}
        ordered.groupBy{dayOf(it.start)}.forEach { (date,rows) ->
            item(key=date.toString()) {
                DailyHistoryHeader(date,feedingDailyHistory(rows),true,s)
                Spacer(Modifier.height(8.dp))
                CardBlock {
                    rows.forEachIndexed { index,f ->
                        Column(Modifier.fillMaxWidth().testTag("feeding-${f.id}").clickable{edit(f)}.padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                                Text(clock(f.start,s),Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                                Text(if(f.breastfeeding && f.total==0L && f.breastfeedingVolume==null)"Not measured" else quantity(feedingMeasured(f),s)+if(f.breastfeeding && f.breastfeedingVolume==null)" known" else "",Modifier.weight(1f),fontWeight=FontWeight.Bold,textAlign=androidx.compose.ui.text.style.TextAlign.End)
                            }
                            conflicts["feedings/${f.id}"]?.let { id -> RecordConflictWarning { review(id) } }
                            if(f.source!=FeedingSource.UNKNOWN || f.breastfeeding)Text(feedingMethod(f),style=MaterialTheme.typography.bodySmall)
                            if(f.end!=null)Text("Until ${clock(f.end,s)}",style=MaterialTheme.typography.bodySmall)
                            if(f.breastfeeding)Text(f.breastfeedingVolume?.let{"Measured breastfeeding: ${quantity(it,s)}"} ?: "Breastfeeding amount not measured",style=MaterialTheme.typography.bodySmall)
                            if(f.formulaName.isNotEmpty())Text(f.formulaName,style=MaterialTheme.typography.bodySmall)
                            if(f.source==FeedingSource.MIXED)Text("Breast milk ${quantity(f.breastMilk ?: 0,s)} · Formula ${quantity(f.formula ?: 0,s)}",style=MaterialTheme.typography.bodySmall)
                            if(s.intervals)previous[f.id]?.let{val delta=f.start-it.start;Text(if(delta>=0)"${gap(delta)} since last feed" else "Overlaps previous feeding",style=MaterialTheme.typography.bodySmall)}
                            if(f.notes.isNotBlank())Text(f.notes)
                        }
                        if(index<rows.lastIndex)HorizontalDivider()
                    }
                }
            }
        }
    }
}
