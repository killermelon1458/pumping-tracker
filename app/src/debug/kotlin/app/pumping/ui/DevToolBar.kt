package app.pumping.ui

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * Visible return path shared by every development tool: back to Profile -> Development tools in the normal app
 * (the tools are opened from there, so finishing returns to it). Android Back does the same.
 */
@Composable
fun DevToolBar(activity: Activity, title: String) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton({ activity.finish() }, Modifier.testTag("dev-tools-back")) { Text("← Development tools") }
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Text(DevBuildInfo.label(activity), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("dev-build-label"))
    }
}
