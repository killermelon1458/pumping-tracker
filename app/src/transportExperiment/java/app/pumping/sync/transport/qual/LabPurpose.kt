package app.pumping.sync.transport.qual

import android.content.Context
import app.pumping.sync.transport.bt.BleHint
import app.pumping.sync.transport.bt.bleScan
import java.security.SecureRandom
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter

/**
 * Qualification-lab advertisements are version-1 listener hints whose first token byte names the purpose;
 * the other three bytes are random per session. Sync requests (version 2) never match, so a lab client
 * cannot dial a sync opportunity, and pairing and endurance hosts cannot be confused with each other.
 * Purpose bytes identify the test type only, never a device or person.
 */
internal object LabPurpose {
    const val ENDURANCE: Byte = 0x45 // 'E'
    const val PAIRING: Byte = 0x50 // 'P'
    private val random = SecureRandom()

    fun token(purpose: Byte): ByteArray = ByteArray(4).also { random.nextBytes(it); it[0] = purpose }

    fun scan(context: Context, purpose: Byte): Flow<BleHint> =
        bleScan(context, lowLatency = true).filter { it.version == 1 && it.token[0] == purpose }
}
