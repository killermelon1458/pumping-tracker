package app.pumping.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import app.pumping.data.*
import app.pumping.domain.*
import java.time.LocalDate

@Composable internal fun FeedingAnalytics(records:List<Feeding>,s:Settings,today:LocalDate) {
    var dayText by rememberSaveable{mutableStateOf(today.toString())}
    val day=LocalDate.parse(dayText);val stats=feedingTotals(records,day)
    CardBlock(Modifier.testTag("stats-feeding-summary")) {
        Text("Feeding intake",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton({dayText=day.minusDays(1).toString()}){Text("Previous day")}
            TextButton({dayText=today.toString()}){Text("Today")}
            TextButton({dayText=day.plusDays(1).toString()}){Text("Next day")}
        }
        Text(day.toString())
        Text("Known consumed: ${quantity(stats.consumed,s)}",Modifier.testTag("feeding-daily-volume"),style=MaterialTheme.typography.headlineMedium)
        Text("${stats.count} ${if(stats.count==1)"feeding" else "feedings"}",Modifier.testTag("feeding-daily-count"))
        Text("Mean known amount (${stats.measuredCount}): ${stats.average?.let{Volume.format(it,s.displayUnit)+" "+s.displayUnit} ?: "—"}")
        Text("Bottle breast milk: ${quantity(stats.breastMilk,s)}")
        Text("Formula: ${quantity(stats.formula,s)}")
        if(stats.unknownNursing>0)Text("Breastfeeding amount unknown: ${stats.unknownNursing} ${if(stats.unknownNursing==1)"feeding" else "feedings"}")
        if(stats.nursing>0)Text("Measured breastfeeding: ${quantity(stats.nursing,s)}")
        if(stats.unspecified>0)Text("Source not specified: ${quantity(stats.unspecified,s)}")
        if(stats.count==0)Text("No feedings on this day.")
    }
}
