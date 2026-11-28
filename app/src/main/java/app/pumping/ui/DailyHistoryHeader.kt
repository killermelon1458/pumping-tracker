package app.pumping.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.pumping.data.Settings
import app.pumping.domain.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Four equal text slots; unrestricted wrapping retains values at narrow widths/large fonts. */
@Composable
internal fun DailyHistoryHeader(date:LocalDate,totals:DailyHistoryTotals,feeding:Boolean,s:Settings) {
    val id="daily-header-${if(feeding)"feeding" else "pump"}-$date"
    val labels=listOf(date.format(DateTimeFormatter.ofPattern("EEE d MMM")),
        "${totals.count} ${if(feeding)if(totals.count==1)"feed" else "feeds" else if(totals.count==1)"pump" else "pumps"}",
        dailyDurationText(totals.seconds),dailyVolumeText(totals.volume,s.displayUnit))
    val names=listOf("date","count","duration","volume")
    Row(Modifier.fillMaxWidth().testTag(id),verticalAlignment=Alignment.CenterVertically) {
        labels.forEachIndexed { index,label ->
            if(index>0)Text("·",Modifier.padding(horizontal=3.dp).testTag("$id-separator-$index"))
            val metric=when(index){2->totals.seconds;3->totals.volume;else->null}
            Text(label,Modifier.weight(1f).testTag("$id-${names[index]}").semantics {
                if(metric!=null)stateDescription=if(metric.value==null)"Not recorded" else if(!metric.complete)"Partially known total" else "Complete total"
            },fontWeight=if(index==3)FontWeight.Bold else null,textAlign=TextAlign.Center,softWrap=true)
        }
    }
}
