package app.pumping.sync.preview

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import us.voidpoint.arqs.e2ee.InspectedArtifact
import us.voidpoint.arqs.e2ee.RelationshipId

internal fun pairingQr(text: String): Bitmap =
    BarcodeEncoder().encodeBitmap(text, BarcodeFormat.QR_CODE, 640, 640)

/** Pairing material remains in memory across configuration changes, never in saved instance state. */
internal data class PairingReview(val text: String, val external: Boolean)

internal class PairingUiState : ViewModel() {
    var pendingScan by mutableStateOf<PairingReview?>(null)
    var reviewedBy by mutableStateOf<SecurePreview?>(null)
    var scannedCard by mutableStateOf<PairingCard?>(null)
    var replace by mutableStateOf<RelationshipId?>(null)
    var scanned by mutableStateOf<InspectedArtifact?>(null)
    var external by mutableStateOf(false)
    var offered by mutableStateOf<String?>(null)
    /** Used by the synthetic laboratory screen only. */
    var qrInstruction by mutableStateOf("")
    var offeredKind by mutableStateOf(OfferKind.INVITATION)
    /** The guided QR screen is open. Closing it keeps [offered] available until it is cancelled or used. */
    var qrOpen by mutableStateOf(false)

    fun offer(code: String, kind: OfferKind) {
        offered = code
        offeredKind = kind
        qrOpen = true
    }

    fun clearOffer() {
        offered = null
        qrOpen = false
    }

    /** A fresh state, as a newly opened Synchronization screen has (Settings-hosted page left by the user). */
    fun reset() {
        pendingScan = null; reviewedBy = null; scannedCard = null; replace = null; scanned = null; external = false
        qrInstruction = ""; offeredKind = OfferKind.INVITATION; clearOffer()
    }
}

internal enum class OfferKind { INVITATION, RESPONSE }

@Composable
internal fun PairingApprovalDialog(
    invitation: Boolean,
    fingerprint: String,
    onCancel: () -> Unit,
    onApprove: () -> Unit,
    external: Boolean = false,
    replace: Boolean = false,
) {
    var details by remember { mutableStateOf(external) }
    var comparison by remember { mutableStateOf("") }
    val matches = comparison.filterNot { it.isWhitespace() || it == ':' || it == '-' }.equals(fingerprint, true)
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (invitation) "Approve invitation?" else "Approve response?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (external) {
                    Text("Verify the full peer fingerprint in person or over a separate authenticated channel. Do not rely on a fingerprint sent with the pairing data.")
                    OutlinedTextField(comparison, { comparison = it.take(160) }, label = { Text("Independently verified full fingerprint") })
                    if (!matches) Text("Approval requires the complete matching fingerprint.")
                } else Text("Approve only if you scanned this code directly from the intended device’s screen while the device is with you. Cancel if the code came from a message, photo, or another source.")
                if (replace) Text("This device is already known. Approving a new exchange replaces its previous pairing on this device. Approving the same exchange retries it.")
                Text(if (invitation) "After approving, show your response QR to the device that invited you."
                    else "Approval completes pairing for this invitation.")
                TextButton(onClick = { details = !details }) {
                    Text(if (details) "Hide peer fingerprint" else "Show peer fingerprint")
                }
                if (details) SelectionContainer { Text(fingerprint) }
            }
        },
        confirmButton = { TextButton(onClick = onApprove, enabled = !external || matches) {
            Text(if (external) "Approve verified device" else "I scanned it directly · Approve")
        } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
