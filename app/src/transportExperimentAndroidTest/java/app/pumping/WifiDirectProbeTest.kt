package app.pumping

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.transport.AndroidWifiDirect
import app.pumping.sync.transport.TransportLabActivity
import app.pumping.sync.transport.bt.reasonName
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Isolated native Wi-Fi Direct radio probes for the bounded Tab S6 investigation. No pairing or data.
 * Reports action outcomes and peer counts only; peer names and addresses are not printed.
 */
class WifiDirectProbeTest {
    @Test fun probe() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("p2p-mode")
        assumeTrue(mode != null)
        fun emit(value: JSONObject) = instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\nP2P_RESULT $value\n") })
        val foreground = if (args.getString("p2p-foreground") == "true") ActivityScenario.launch(TransportLabActivity::class.java) else null
        val power = instrumentation.targetContext.getSystemService(android.os.PowerManager::class.java)
        val keyguard = instrumentation.targetContext.getSystemService(android.app.KeyguardManager::class.java)
        val state = JSONObject().put("mode", mode).put("interactive", power.isInteractive)
            .put("locked", keyguard.isKeyguardLocked).put("foreground", foreground != null)
        val trace = mutableListOf<String>()
        AndroidWifiDirect(instrumentation.targetContext) {
            Log.i("PumpingDirectFixture", it)
            synchronized(trace) { if (trace.size < 40) trace += it }
        }.use { direct ->
            val start = SystemClock.elapsedRealtime()
            try {
                when (mode) {
                    "discover" -> {
                        val peers = withTimeoutOrNull(args.getString("p2p-seconds")?.toLong()?.times(1_000) ?: 15_000) {
                            direct.discover().first { it.isNotEmpty() }
                        }
                        emit(state.put("result", "SUCCESS").put("peers", peers?.size ?: 0)
                            .put("ms", SystemClock.elapsedRealtime() - start))
                    }
                    "group" -> {
                        val group = direct.host()
                        emit(state.put("result", "SUCCESS").put("owner", group.localOwner).put("ms", SystemClock.elapsedRealtime() - start))
                        delay((args.getString("p2p-hold-seconds")?.toLong() ?: 0) * 1_000)
                    }
                    else -> error("Unknown p2p-mode")
                }
            } catch (failure: Exception) {
                emit(state.put("result", failure.reasonName()).put("ms", SystemClock.elapsedRealtime() - start)
                    .put("trace", synchronized(trace) { trace.joinToString(" | ") }))
            } finally {
                direct.disconnect()
                foreground?.close()
            }
        }
    }
}
