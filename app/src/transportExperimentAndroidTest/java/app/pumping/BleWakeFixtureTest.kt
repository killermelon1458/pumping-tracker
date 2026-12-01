package app.pumping

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.transport.bt.BleWake
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Registers, reads and removes the research BLE wake scan. The scan outlives this test process. */
class BleWakeFixtureTest {
    @Test fun wake() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val mode = InstrumentationRegistry.getArguments().getString("wake-mode")
        assumeTrue(mode != null)
        fun emit(value: JSONObject) = instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\nBT_WAKE $value\n") })
        when (mode) {
            "register" -> {
                val status = BleWake.register(context, InstrumentationRegistry.getArguments().getString("wake-scan") != "balanced")
                InstrumentationRegistry.getArguments().getString("wake-slot")?.let { BleWake.slotFile(context).writeText(it) }
                emit(JSONObject().put("registered", status))
            }
            "read" -> {
                val log = BleWake.log(context)
                emit(JSONObject().put("records", JSONArray(if (log.exists()) log.readLines() else emptyList<String>())))
            }
            "unregister" -> { BleWake.unregister(context); emit(JSONObject().put("unregistered", true)) }
            else -> error("Unknown wake-mode")
        }
    }
}
