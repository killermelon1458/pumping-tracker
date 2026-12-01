package app.pumping

import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.transport.OpaqueSocketTransport
import app.pumping.sync.transport.RouteKind
import app.pumping.sync.transport.aware.AndroidWifiAware
import app.pumping.sync.transport.bt.BtProbe
import app.pumping.sync.transport.bt.TrialStats
import app.pumping.sync.transport.bt.reasonName
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Wi-Fi Aware feasibility fixture. Synthetic probe bytes over the existing TCP framing on an Aware data path. */
class WifiAwareFixtureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private fun emit(tag: String, value: JSONObject) = instrumentation.sendStatus(2, Bundle().apply {
        putString("stream", "\n$tag $value\n")
    })

    @Test fun fixture() = runBlocking<Unit> {
        val mode = args.getString("aware-mode")
        assumeTrue(mode != null)
        check(Build.VERSION.SDK_INT >= 29) { "Aware data path experiment needs API 29+" }
        // A real app uses Aware while visible ("while in use" location on API <= 32). Stand in for that with a
        // resumed activity shown over the keyguard, as alarm apps do; no lock or permission setting changes.
        val foreground = if (args.getString("aware-foreground") == "true")
            androidx.test.core.app.ActivityScenario.launch(app.pumping.sync.transport.bt.BluetoothLabActivity::class.java).also {
                it.onActivity { activity -> activity.setShowWhenLocked(true); activity.setTurnScreenOn(true) }
                Thread.sleep(1_500)
            } else null
        val trace = mutableListOf<String>()
        AndroidWifiAware(context) { line ->
            synchronized(trace) { trace += line }
            if (line == "publish started") emit("AWARE_READY", JSONObject())
        }.use { aware ->
          try {
            emit("AWARE_CAPS", JSONObject().put("availability", aware.availability()?.name ?: "AVAILABLE")
                .put("foreground", foreground != null)
                .put("importance", android.app.ActivityManager.RunningAppProcessInfo().also {
                    android.app.ActivityManager.getMyMemoryState(it) }.importance)
                .put("locked", context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked)
                .put("fineOp", context.getSystemService(android.app.AppOpsManager::class.java).unsafeCheckOpNoThrow(
                    android.app.AppOpsManager.OPSTR_FINE_LOCATION, android.os.Process.myUid(), context.packageName))
                .put("characteristics", aware.characteristics()))
            if (mode == "caps") return@runBlocking
            val start = SystemClock.elapsedRealtime()
            try {
                when (mode) {
                    "server" -> OpaqueSocketTransport(deadlineMillis = 30_000).use { sockets ->
                        sockets.listen(null, PORT) { BtProbe.reply(it) }.use {
                            val link = aware.publishAndAccept(PORT, args.getString("aware-wait-ms")?.toLong() ?: 90_000)
                            emit("AWARE_LINK", JSONObject().put("role", "publisher").put("ms", SystemClock.elapsedRealtime() - start)
                                .put("iface", link.iface != null))
                            val stop = File(context.filesDir, "bt-stop").apply { delete() }
                            val deadline = SystemClock.elapsedRealtime() + 240_000
                            while (!stop.exists() && SystemClock.elapsedRealtime() < deadline) delay(250)
                        }
                    }
                    "client" -> {
                        val link = aware.subscribeAndConnect(args.getString("aware-wait-ms")?.toLong() ?: 90_000)
                        emit("AWARE_LINK", JSONObject().put("role", "subscriber").put("ms", SystemClock.elapsedRealtime() - start)
                            .put("peerHost", link.peerHost != null).put("port", link.peerPort))
                        val connectivity = context.getSystemService(ConnectivityManager::class.java)
                        // Fixture-only: route this process's sockets through the Aware network.
                        connectivity.bindProcessToNetwork(link.network)
                        try {
                            OpaqueSocketTransport(deadlineMillis = 30_000).use { sockets ->
                                val route = sockets.route(RouteKind.IP, requireNotNull(link.peerHost), link.peerPort)
                                for (size in (args.getString("aware-sizes") ?: "1207,131457").split(',').map { it.toInt() }) {
                                    val times = mutableListOf<Long>()
                                    var failures = 0
                                    repeat(args.getString("aware-reps")?.toInt() ?: 5) {
                                        val request = BtProbe.request(size, echo = true)
                                        val t = SystemClock.elapsedRealtime()
                                        val ok = runCatching { BtProbe.verify(request, route.exchange(request)) }.getOrDefault(false)
                                        if (ok) times += SystemClock.elapsedRealtime() - t else failures++
                                    }
                                    val median = times.sorted().getOrNull(times.size / 2)
                                    emit("AWARE_STATS", JSONObject().put("size", size).put("stats", TrialStats.of(times, failures).toString())
                                        .put("medianKiBps", median?.let { 2.0 * size / 1024 / (it.coerceAtLeast(1) / 1000.0) } ?: JSONObject.NULL))
                                }
                            }
                        } finally {
                            connectivity.bindProcessToNetwork(null)
                        }
                    }
                    else -> error("Unknown aware-mode")
                }
            } catch (failure: Exception) {
                emit("AWARE_FAILURE", JSONObject().put("mode", mode).put("result", failure.reasonName())
                    .put("exception", failure.javaClass.name + ": " + (failure.message ?: "").take(200))
                    .put("ms", SystemClock.elapsedRealtime() - start).put("trace", synchronized(trace) { trace.joinToString(" | ") }))
                throw failure
            }
          } finally {
            foreground?.close()
          }
        }
    }

    private companion object { const val PORT = 38494 }
}
