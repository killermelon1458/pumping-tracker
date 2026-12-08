package app.pumping.sync.preview

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal fun qrTitle(kind: OfferKind) = when (kind) {
    OfferKind.INVITATION -> "Let the other device scan this code"
    OfferKind.RESPONSE -> "Show this response to the inviting device"
}

internal fun qrSteps(kind: OfferKind) = when (kind) {
    OfferKind.INVITATION -> listOf(
        "On the other device, open Profile › Synchronization, choose Enable synchronization and pair, then Scan pairing QR.",
        "The other device approves this invitation and then shows a response code.",
        "Tap Scan response below and scan that response here to finish pairing.",
    )
    OfferKind.RESPONSE -> listOf(
        "On the device that showed the invitation, tap Scan response and scan this code.",
        "That device approves this one to finish pairing.",
        "Then both devices review the shared history. Nothing is combined until you approve it.",
    )
}

/**
 * Focused screen for one pairing artifact. Back closes it without cancelling, so an invitation can be shown again or
 * its response scanned from the settings screen. Cancellation is a separate, explicit action.
 */
@Composable
internal fun PairingQrScreen(
    code: String,
    kind: OfferKind,
    onScanResponse: () -> Unit,
    onCopy: () -> Unit,
    onClose: () -> Unit,
    onCancelPairing: () -> Unit,
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("pairing-qr-screen"), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (kind == OfferKind.INVITATION) "Step 1 of 2 · Invitation" else "Step 2 of 2 · Response",
                        Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                    )
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Text(qrTitle(kind), Modifier.fillMaxWidth().semantics { heading() },
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                val bitmap = remember(code) { pairingQr(code).asImageBitmap() }
                val window = LocalWindowInfo.current.containerSize
                val density = LocalDensity.current
                val side = with(density) { minOf(window.width.toDp() - 40.dp, window.height.toDp() * 0.55f, 360.dp) }.coerceAtLeast(180.dp)
                // Always dark modules on white with a quiet zone, also in the dark theme, so cameras can read it.
                Image(bitmap, "Pairing QR", Modifier.size(side).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(8.dp))
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    qrSteps(kind).forEachIndexed { index, step ->
                        Row {
                            Text("${index + 1}.", Modifier.width(22.dp), fontWeight = FontWeight.Bold)
                            Text(step)
                        }
                    }
                }
                if (kind == OfferKind.INVITATION) {
                    Button(onClick = onScanResponse, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Scan response") }
                    Text(
                        "The invitation expires after 10 minutes. Approve only a device that is with you.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Button(onClick = onClose, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Done") }
                    Text(
                        "If the other device could not scan it, you can show this response again from Synchronization.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onCopy) { Text("Copy pairing data") }
                    if (kind == OfferKind.INVITATION) TextButton(onClick = onCancelPairing) { Text("Cancel pairing") }
                }
            }
        }
    }
}
