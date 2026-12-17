package app.pumping.ui.lab

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.pumping.BuildConfig
import app.pumping.ui.foundation.*

/** Build-time product palette for the GUI identity (Gradle property `pumpingGuiPalette`; default pink). */
object LabProductTheme {
    val DEFAULT: ProductPalette = ProductPalette.entries.firstOrNull { it.name.equals(BuildConfig.LAB_PRODUCT_PALETTE, true) }
        ?: ProductPalette.PINK
}

/** Lab page: the shared [AppPage] with a persistent "Demo" marker, so simulated pages never look like real Settings. */
@Composable
fun LabPage(
    title: String,
    scroll: androidx.compose.foundation.ScrollState,
    onBack: () -> Unit,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) = AppPage(title, scroll, onBack, subtitle, trailing = { DemoBadge() }, backTag = "lab-back", content = content)

@Composable
fun DemoBadge(modifier: Modifier = Modifier) {
    Surface(modifier, shape = CircleShape, color = LocalAppRoles.current.warningContainer,
        contentColor = LocalAppRoles.current.onWarningContainer) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Science, null, Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Demo", style = MaterialTheme.typography.labelMedium)
        }
    }
}
