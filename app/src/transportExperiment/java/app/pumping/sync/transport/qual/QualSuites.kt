package app.pumping.sync.transport.qual

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import app.pumping.sync.preview.PairingCard
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.transport.bt.BleAdvertiser
import app.pumping.sync.transport.bt.BleWake
import app.pumping.sync.transport.bt.BluetoothCapabilities
import app.pumping.sync.transport.bt.BluetoothChannel
import app.pumping.sync.transport.bt.BluetoothRoute
import app.pumping.sync.transport.bt.BluetoothStreamServer
import app.pumping.sync.transport.session.OpenSyncInitiator
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** The isolated synthetic slot the qualification app uses. Reset starts a new slot and deletes the old file. */
internal object QualSlot {
    private fun file(context: Context) = File(File(context.noBackupFilesDir, "qualification").apply { mkdirs() }, "slot.txt")

    fun current(context: Context): String = file(context).takeIf { it.exists() }?.readText()?.trim()
        ?.takeIf { it.matches(Regex("q[0-9a-f]{8}")) } ?: reset(context)

    fun reset(context: Context): String {
        peerFile(context).delete()
        file(context).takeIf { it.exists() }?.readText()?.trim()?.let { old ->
            BleWake.disable(context)
            File(File(context.noBackupFilesDir, "secure-preview"), "$old.db").delete()
        }
        val slot = "q" + ByteArray(4).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        file(context).writeText(slot)
        return slot
    }

    /** Paired state of the slot: the active relationship count and synthetic record counts, or null if unopened. */
    suspend fun status(context: Context): JSONObject = runCatching {
        SecurePreview.open(context, current(context), {}).use { preview ->
            val peer = preview.activeRelationshipOrNull()
            JSONObject().put("paired", peer != null).put("counts", preview.counts())
                .put("trustedPeer", trustedPeer(context) ?: JSONObject.NULL)
                .put("pendingOut", peer?.let { preview.pending(it).size } ?: 0)
                .put("fingerprint", short(preview.fingerprint()))
        }
    }.getOrElse { JSONObject().put("paired", false).put("error", it.javaClass.simpleName) }

    suspend fun seed(context: Context): String = SecurePreview.open(context, current(context), {}).use { it.seed(); it.counts() }

    fun short(hex: String): String = hex.take(16).chunked(4).joinToString(" ")

    /** Trusted peer identity recorded at pairing (trust on first use); cleared only by reset or re-pair. */
    private fun peerFile(context: Context) = File(File(context.noBackupFilesDir, "qualification").apply { mkdirs() }, "trusted-peer.txt")
    fun trustedPeer(context: Context): String? = peerFile(context).takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
    fun trust(context: Context, fingerprint: String) = peerFile(context).writeText(fingerprint)
}

/**
 * Trust-on-first-use pairing for the isolated experiment APK and synthetic slot only (owner-approved,
 * 2026-12-02). Both phones explicitly enter a bounded pairing window (host 3 min, joiner 30 s scan); the two
 * public pairing artifacts cross Bluetooth LE and are accepted without a mandatory fingerprint comparison.
 * [confirm] stays as an optional hook (null = accept). The fingerprints shown and recorded come from the
 * artifacts received, never from a value the peer merely claims, so they remain meaningful for optional
 * inspection. A slot that already has a trusted peer refuses a new pairing (unexpected identity change)
 * unless the user explicitly re-pairs, which starts a fresh slot. After pairing, the unchanged E2EE library
 * authenticates every message, with its replay protection and receipts. The production QR flow is untouched.
 */
internal object PairingSuite {
    private fun alreadyPaired(peer: String) = JSONObject().put("paired", false).put("rejected", "IDENTITY_CHANGE")
        .put("reason", "Already paired with $peer. Use Re-pair to replace the trusted phone.")

    /** Host: advertises, sends its invitation, then waits (bounded) for the joiner's response. */
    suspend fun host(context: Context, status: (String) -> Unit, confirm: (suspend (String) -> Boolean)? = null): JSONObject {
        val slot = QualSlot.current(context)
        QualSlot.trustedPeer(context)?.let { return alreadyPaired(it) }
        return SecurePreview.open(context, slot, {}).use { preview ->
            val invitation = preview.invitation()
            val own = QualSlot.short(preview.fingerprint())
            val response = CompletableDeferred<String>()
            var peerRoute: String? = null
            BluetoothStreamServer(context, BluetoothChannel.L2CAP_LE, idleMillis = 120_000) { bytes ->
                val request = JSONObject(bytes.decodeToString())
                when (request.optString("op")) {
                    "hello" -> JSONObject().put("invitation", invitation).put("route", ownRoute(context, preview))
                    "response" -> {
                        peerRoute = request.optString("route").takeIf { it.isNotEmpty() }
                        response.complete(request.getString("response")); JSONObject().put("ok", true)
                    }
                    else -> JSONObject().put("error", "unknown")
                }.toString().encodeToByteArray()
            }.use { server ->
                BleAdvertiser(context).use { advertiser ->
                    advertiser.start(server.psm, LabPurpose.token(LabPurpose.PAIRING), lowLatency = true)
                    status("Waiting for the other phone. This phone's fingerprint: $own")
                    val text = withTimeout(180_000) { response.await() }
                    val artifact = preview.inspect(text)
                    val peer = QualSlot.short(artifact.peerIdentityId.toHex())
                    if (confirm != null && !confirm(peer)) return@use JSONObject().put("paired", false).put("reason", "Fingerprint not confirmed")
                    preview.approvePhysicallyScanned(artifact)
                    val lan = rememberRoute(preview, peerRoute)
                    QualSlot.trust(context, peer)
                    JSONObject().put("paired", true).put("role", "host").put("peerFingerprint", peer).put("ownFingerprint", own)
                        .put("peerHomeNetworkAddresses", lan)
                }
            }
        }
    }

    /**
     * This phone's current Wi-Fi addresses and the open-sync LAN port, so the other phone can try the home
     * network first when woken (Bluetooth-assisted LAN sync). Routing hints only; they are kept in the
     * synthetic slot like the QR pairing card's, and never written to results or exports.
     */
    private fun ownRoute(context: Context, preview: SecurePreview): String =
        PairingCard.forListener(context, "route", "pumping-preview-" + preview.fingerprint().take(16), OpenSyncInitiator.LAN_PORT).encode()

    /** Stores the peer's routing hints; returns how many home-network addresses it offered. */
    private suspend fun rememberRoute(preview: SecurePreview, text: String?): Int {
        val card = text?.let { runCatching { PairingCard.decode(it) }.getOrNull() } ?: return 0
        preview.rememberPeerRoute(preview.activeRelationship(), card)
        return card.addresses.size
    }

    /** Joiner: finds the host, then answers the invitation. */
    suspend fun join(context: Context, status: (String) -> Unit, confirm: (suspend (String) -> Boolean)? = null): JSONObject {
        val slot = QualSlot.current(context)
        QualSlot.trustedPeer(context)?.let { return alreadyPaired(it) }
        status("Looking for a phone that is hosting pairing (30 s)…")
        val hint = withTimeout(30_000) { LabPurpose.scan(context, LabPurpose.PAIRING).first() }
        return SecurePreview.open(context, slot, {}).use { preview ->
            BluetoothRoute(context, hint.device, BluetoothChannel.L2CAP_LE, hint.psm).use { route ->
                val hello = JSONObject(route.exchange("""{"op":"hello"}""".encodeToByteArray(), replyBudget = 8_192).decodeToString())
                val artifact = preview.inspect(hello.getString("invitation"))
                val peer = QualSlot.short(artifact.peerIdentityId.toHex())
                if (confirm != null && !confirm(peer)) return@use JSONObject().put("paired", false).put("reason", "Fingerprint not confirmed")
                val result = preview.approvePhysicallyScanned(artifact)
                val lan = rememberRoute(preview, hello.optString("route").takeIf { it.isNotEmpty() })
                val reply = route.exchange(JSONObject().put("op", "response").put("response", result.response)
                    .put("route", ownRoute(context, preview)).toString().encodeToByteArray(), replyBudget = 2_048)
                check(JSONObject(reply.decodeToString()).optBoolean("ok")) { "Host did not accept the response" }
                QualSlot.trust(context, peer)
                status("Paired with $peer")
                JSONObject().put("paired", true).put("role", "joiner").put("peerFingerprint", peer).put("peerHomeNetworkAddresses", lan)
                    .put("ownFingerprint", QualSlot.short(preview.fingerprint()))
            }
        }
    }
}

/** Sleeping-peer wake and open-sync for the qualification slot (shared with the lab harness's wake path). */
internal object WakeSuite {
    /**
     * Executors for the woken phone's session: "job-auto" (an expedited job, with a network requirement when the
     * request offers the home network; measured to keep LAN usable under Battery Saver; falls back to the wake
     * event itself below Android 12) or "broadcast" (inside the wake event). [armedWallMs] lets the woken
     * session report how long the phone had been idle since wake was allowed (long-idle test).
     */
    fun enable(context: Context, exec: String = "job-auto"): Int =
        BleWake.enable(context, QualSlot.current(context), JSONObject().put("exec", exec).put("budgetMs", 45_000L)
            .put("armedWallMs", System.currentTimeMillis()).put("qualification", true), lowPower = true)

    fun executor(context: Context): String = BleWake.config(context)?.optString("exec", "broadcast") ?: "job-auto"

    fun disable(context: Context) = BleWake.disable(context)

    fun enabled(context: Context): Boolean = BleWake.config(context)?.optBoolean("enabled") == true

    /** Opens the slot as "the user opened the app" and runs one bounded sync opportunity. */
    suspend fun openSync(context: Context, lan: Boolean = false, timeoutMs: Long = 45_000): JSONObject =
        OpenSyncInitiator(context, QualSlot.current(context), l2cap = true, lan = lan, timeoutMillis = timeoutMs).run()

    /** Last sessions this phone ran after being woken (from the wake log; metrics only). */
    fun recentWakeSessions(context: Context, limit: Int = 5): List<String> =
        BleWake.log(context).takeIf { it.exists() }?.readLines()?.filter { it.contains("session result=") }?.takeLast(limit).orEmpty()
}

/** Power, standby and background state relevant to background sync, read from public APIs. */
internal object PowerStatus {
    fun snapshot(context: Context): JSONObject {
        val power = context.getSystemService(PowerManager::class.java)
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val level = battery?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100) }
        val bucket = if (Build.VERSION.SDK_INT >= 28) context.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket else null
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        return JSONObject()
            .put("batterySaver", power?.isPowerSaveMode)
            .put("deviceIdle", power?.isDeviceIdleMode)
            .put("ignoringBatteryOptimizations", power?.isIgnoringBatteryOptimizations(context.packageName))
            .put("standbyBucket", bucket?.let(::bucketName) ?: "unavailable (API < 28)")
            .put("dataSaver", connectivity?.restrictBackgroundStatus?.let { when (it) { 1 -> "off"; 2 -> "whitelisted"; 3 -> "on"; else -> "$it" } })
            .put("plugged", plugged != 0).put("batteryLevel", level)
    }

    fun capabilities(context: Context): JSONObject {
        val caps = BluetoothCapabilities.probe(context)
        return JSONObject().put("report", caps.report()).put("l2capBlocker", caps.l2capBlocker()?.name ?: JSONObject.NULL)
            .put("missingPermissions", caps.missingPermissions.joinToString(","))
            .put("expeditedJobs", Build.VERSION.SDK_INT >= 31)
    }

    private fun bucketName(bucket: Int) = when (bucket) {
        5 -> "exempted"
        UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "active"
        UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "working_set"
        UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "frequent"
        UsageStatsManager.STANDBY_BUCKET_RARE -> "rare"
        45 -> "restricted"
        else -> "$bucket"
    }
}
