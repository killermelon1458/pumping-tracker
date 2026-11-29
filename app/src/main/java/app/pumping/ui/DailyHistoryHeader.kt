package app.pumping.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import app.pumping.data.Settings
import app.pumping.domain.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Natural field widths with distributed spare space; wrap fields only when they cannot fit. */
private val DailyHeaderSpacing=object:Arrangement.Horizontal {
    override val spacing=8.dp
    override fun Density.arrange(totalSize:Int,sizes:IntArray,layoutDirection:LayoutDirection,outPositions:IntArray) {
        with(Arrangement.SpaceBetween){arrange(totalSize,sizes,layoutDirection,outPositions)}
    }
}

@Composable
internal fun DailyHistoryHeader(date:LocalDate,totals:DailyHistoryTotals,feeding:Boolean,s:Settings) {
    val id="daily-header-${if(feeding)"feeding" else "pump"}-$date"
    val labels=listOf(date.format(DateTimeFormatter.ofPattern("EEE d MMM")),
        "${totals.count} ${if(feeding)if(totals.count==1)"feed" else "feeds" else if(totals.count==1)"pump" else "pumps"}",
        dailyDurationText(totals.seconds),dailyVolumeText(totals.volume,s.displayUnit))
    val names=listOf("date","count","duration","volume")
    FlowRow(Modifier.fillMaxWidth().testTag(id),horizontalArrangement=DailyHeaderSpacing,
        verticalArrangement=Arrangement.spacedBy(2.dp)) {
        labels.forEachIndexed { index,label ->
            val metric=when(index){2->totals.seconds;3->totals.volume;else->null}
            val modifier=Modifier.testTag("$id-${names[index]}").semantics {
                if(metric!=null)stateDescription=if(metric.value==null)"Not recorded" else if(!metric.complete)"Partially known total" else "Complete total"
            }
            Text(label,if(index==0)modifier.horizontalScroll(rememberScrollState()).width(IntrinsicSize.Max) else modifier.width(IntrinsicSize.Max),
                style=MaterialTheme.typography.bodyMedium,fontWeight=if(index==3)FontWeight.Bold else null,
                softWrap=index!=0,maxLines=if(index==0)1 else Int.MAX_VALUE)
        }
    }
}
