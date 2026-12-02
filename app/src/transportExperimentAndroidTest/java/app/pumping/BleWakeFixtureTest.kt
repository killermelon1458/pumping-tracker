package app.pumping

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.preview.PairingCard
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.transport.bt.BleWake
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Configures, reads and removes the research BLE wake scan. The scan outlives this test process, which
 * ends (and is killed) before any wake experiment starts.
 */
class BleWakeFixtureTest {
    @Test fun wake() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("wake-mode")
        assumeTrue(mode != null)
        fun emit(value: JSONObject) = instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\nBT_WAKE $value\n") })
        val lowPower = args.getString("wake-scan") != "balanced"
        when (mode) {
            "register" -> {
                val slot = args.getString("wake-slot")
                val status = if (slot == null) BleWake.register(context, lowPower) else {
                    // A stored pairing route for the initiator's LAN listener, as a real pairing card would hold.
                    args.getString("wake-lan-host")?.let { host ->
                        SecurePreview.open(context, slot, {}).use { preview ->
                            preview.rememberPeerRoute(preview.activeRelationship(), PairingCard("route",
                                "pumping-preview-0123456789abcdef", listOf(host), args.getString("wake-lan-port")!!.toInt()))
                        }
                    }
                    BleWake.enable(context, slot, JSONObject().put("prefer", args.getString("wake-prefer") ?: "auto")
                        .put("interrupt", args.getString("wake-interrupt") ?: "NONE")
                        .put("reverse", (args.getString("wake-reverse") ?: "true").toBoolean())
                        .put("release", (args.getString("wake-release") ?: "true").toBoolean())
                        .put("exec", args.getString("wake-exec") ?: "broadcast")
                        .put("link", args.getString("wake-link") ?: "race")
                        .put("budgetMs", (args.getString("wake-budget") ?: "20000").toLong()), lowPower)
                }
                emit(JSONObject().put("registered", status))
            }
            // Lifecycle probes: re-register without touching configuration or the log.
            "reregister" -> emit(JSONObject().put("registered", BleWake.register(context, lowPower, freshLog = false)))
            "configure" -> {
                val config = BleWake.config(context) ?: JSONObject()
                args.getString("wake-interrupt")?.let { config.put("interrupt", it) }
                args.getString("wake-enabled")?.let { config.put("enabled", it.toBoolean()) }
                args.getString("wake-profile")?.let { config.put("profileOpen", it.toBoolean()) }
                BleWake.writeConfig(context, config)
                emit(JSONObject().put("config", config))
            }
            "read" -> {
                val log = BleWake.log(context)
                emit(JSONObject().put("records", JSONArray(if (log.exists()) log.readLines() else emptyList<String>()))
                    .put("config", BleWake.config(context) ?: JSONObject.NULL)
                    .put("failures", BleWake.gate(context).failures()))
            }
            "unregister" -> { BleWake.disable(context); emit(JSONObject().put("unregistered", true)) }
            else -> error("Unknown wake-mode")
        }
    }
}
