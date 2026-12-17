package app.pumping.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Established Pump action styling, shared without changing Pump's geometry. */
internal data class LogAction(val label:String,val icon:ImageVector,val action:()->Unit,val tag:String="")
@Composable internal fun LogActions(actions:List<LogAction>) {
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        actions.forEach { item ->
            Surface(Modifier.weight(1f).testTag(item.tag).clickable(onClick=item.action),shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.surfaceVariant) {
                Column(Modifier.padding(vertical=20.dp,horizontal=5.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Icon(item.icon,item.label,tint=MaterialTheme.colorScheme.primary)
                    Text(item.label,style=MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
@Composable internal fun LastLog(label:String,value:String,tag:String="", controls: (@Composable () -> Unit)? = null,
                                  trailing: (@Composable () -> Unit)? = null) {
    TrackingHeaderRow(label, trailing, controls)
    Text(value,Modifier.testTag(tag),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
}
