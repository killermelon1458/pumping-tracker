package app.pumping.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.pumping.data.*
import app.pumping.domain.*
import java.time.LocalDate

@Composable
fun FeedingScreen(records: List<Feeding>, s: Settings, now: Long, log: () -> Unit, edit: (Feeding) -> Unit, reminder: () -> Unit, formulas: () -> Unit) {
    var dayText by rememberSaveable {mutableStateOf(dayOf(now).toString())}
    var dayOnly by rememberSaveable {mutableStateOf(false)}
    val day=LocalDate.parse(dayText);val stats=feedingTotals(records,day)
    val last=latestFeeding(records,now)
    LazyColumn(Modifier.fillMaxSize().testTag("feeding-history"),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        item {
            Heading("Feeding")
            Text(if(last==null)"No feeding recorded yet" else if(feedingReferenceTime(last,s.feedingReference)>now)"Recorded feeding reference is in the future" else "Last feeding · ${pumpElapsedText(now-feedingReferenceTime(last,s.feedingReference))} ago",Modifier.testTag("last-feeding"),style=MaterialTheme.typography.headlineSmall)
            Button(log,Modifier.fillMaxWidth().testTag("log-feeding")){Text("Log Feeding")}
            Row {TextButton(reminder){Text("Next Feeding")};TextButton(formulas){Text("My Formulas")}}
        }
        item {CardBlock {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton({dayText=day.minusDays(1).toString();dayOnly=true}){Text("Previous day")}
                TextButton({dayText=dayOf(now).toString();dayOnly=true}){Text("Today")}
                TextButton({dayText=day.plusDays(1).toString();dayOnly=true}){Text("Next day")}
            }
            Text(day.toString(),style=MaterialTheme.typography.titleMedium)
            Text("Known consumed: ${quantity(stats.consumed,s)}",Modifier.testTag("feeding-daily-volume"),style=MaterialTheme.typography.headlineSmall)
            Text("${stats.count} ${if(stats.count==1)"feeding" else "feedings"}",Modifier.testTag("feeding-daily-count"))
            Text("Mean known amount (${stats.measuredCount}): ${stats.average?.let{Volume.format(it,s.displayUnit)+" "+s.displayUnit} ?: "—"}")
            Text("Bottle breast milk: ${quantity(stats.breastMilk,s)} · Formula: ${quantity(stats.formula,s)}")
            if(stats.unknownNursing>0)Text("Breastfeeding amount unknown: ${stats.unknownNursing} ${if(stats.unknownNursing==1)"feeding" else "feedings"}")
            if(stats.nursing>0)Text("Measured breastfeeding: ${quantity(stats.nursing,s)}")
            if(stats.unspecified>0)Text("Source not specified: ${quantity(stats.unspecified,s)}")
        } }
        val ordered=records.sortedWith(compareByDescending<Feeding>{it.start}.thenBy{it.id})
        item {TextButton({dayOnly=!dayOnly}) {Text(if(dayOnly)"History: Selected day" else "History: All days")}}
        val matching=if(dayOnly)ordered.filter{dayOf(it.start)==day} else ordered
        if(matching.isEmpty())item{Text("No feedings on this day. Log a feeding without pumps, bags or formula profiles.")}
        matching.groupBy{dayOf(it.start)}.forEach { (date,rows) ->
            item{Text(date.toString(),style=MaterialTheme.typography.titleMedium)}
            items(rows,key={it.id}) { f ->
                CardBlock {Column(Modifier.fillMaxWidth().testTag("feeding-${f.id}").clickable{edit(f)}) {
                    Text("${clock(f.start,s)} · ${if(f.breastfeeding && f.total==0L && f.breastfeedingVolume==null)"Amount not measured" else quantity(feedingMeasured(f),s)+if(f.breastfeeding && f.breastfeedingVolume==null)" known" else ""}",style=MaterialTheme.typography.titleLarge)
                    if(f.end!=null)Text("Until ${clock(f.end,s)}",style=MaterialTheme.typography.bodySmall)
                    if(f.source!=FeedingSource.UNKNOWN || f.breastfeeding)Text(feedingMethod(f))
                    if(f.breastfeeding)Text(f.breastfeedingVolume?.let{"Measured breastfeeding: ${quantity(it,s)}"} ?: "Breastfeeding amount not measured")
                    if(f.formulaName.isNotEmpty())Text(f.formulaName)
                    if(f.source==FeedingSource.MIXED)Text("Breast milk ${quantity(f.breastMilk ?: 0,s)} · Formula ${quantity(f.formula ?: 0,s)}")
                    if(f.notes.isNotBlank())Text(f.notes)
                    val previous=ordered.filter{it.start<f.start}.maxByOrNull{it.start}
                    previous?.let{val gap=f.start-feedingReferenceTime(it,s.feedingReference);Text(if(gap>=0)"${pumpElapsedText(gap)} since previous feeding" else "Overlaps previous feeding",style=MaterialTheme.typography.bodySmall)}
                } }
            }
        }
    }
}
