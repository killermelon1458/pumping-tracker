package app.pumping.observability

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalObservabilityTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun boundedDetailsAndDurableIndependentAggregatesExpire() {
        var time = Instant.parse("2026-11-30T12:00:00Z")
        val file = files.root.resolve("metrics.json")
        fun journal() = LocalJournal(file, true, { time }, detailLimit = 2)
        repeat(5) {
            journal().add(ObservationEvent(Observation.IP_EXCHANGE, ResultCode.SUCCESS, PathKind.IP,
                AddressFamily.IPV6, durationMs = 300, bytes = 40))
        }
        journal().add(ObservationEvent(Observation.ROUTE_FALLBACK, ResultCode.SUCCESS, PathKind.WIFI_DIRECT,
            fromPath = PathKind.IP))
        val state = journal().snapshot()
        assertEquals(2, state.getJSONArray("events").length())
        assertEquals(4L, state.getLong("omittedDetails"))
        val total = state.getJSONObject("daily").getJSONObject("2026-11-30")
            .getJSONArray("IP_EXCHANGE/IP/SUCCESS")
        assertEquals(5, total.getInt(0))
        assertEquals(200, total.getInt(1))
        assertEquals(5, total.getInt(3))
        assertTrue(journal().summary().contains("IP→WIFI_DIRECT"))
        time = time.plusSeconds(31 * 86_400L)
        assertEquals(0, journal().snapshot().getJSONArray("events").length())
        assertTrue(journal().summary().contains("5 of 5"))
        time = time.plusSeconds(60 * 86_400L)
        assertEquals("No connection observations recorded.", journal().summary())
    }

    @Test fun defaultsCriticalLoggingExportClearAndEngineeringUpgradeGate() {
        val storage = files.newFolder()
        val prefix = UUID.randomUUID().toString()
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getNoBackupFilesDir() = storage
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("$prefix-$name", mode)
        }
        val app = LocalObservability(context, engineeringBuild = true)
        assertFalse(app.verbose.value)
        assertTrue(app.analytics.value)
        app.diagnostic(Observation.APP_START, ResultCode.STARTED)
        app.recordCrash()
        val diagnostics = export(app, LocalObservability.Stream.DIAGNOSTICS)
        assertFalse(diagnostics.has("daily"))
        assertEquals("UNCAUGHT_ERROR", diagnostics.getJSONArray("events").getJSONObject(0).getString("operation"))
        app.setVerbose(true)
        assertTrue(LocalObservability(context, true).verbose.value)
        app.setAnalytics(false)
        repeat(10) { app.connection(ObservationEvent(Observation.IP_EXCHANGE, ResultCode.SUCCESS)) }
        assertFalse(LocalObservability(context, true).analytics.value)
        assertFalse(export(app, LocalObservability.Stream.CONNECTIONS).has("daily"))
        app.setAnalytics(true)
        assertFalse(LocalObservability(context, false).analytics.value)
        app.clear(LocalObservability.Stream.DIAGNOSTICS)
        assertEquals(0, export(app, LocalObservability.Stream.DIAGNOSTICS).getJSONArray("events").length())
    }

    @Test fun privacySafeEncodingDoesNotPreserveFreeTextOrUnboundedCounters() {
        val journal = LocalJournal(File(files.root, "diagnostics.json"), false)
        // Only enumerated technical outcomes can cross the recording API. Throwable text,
        // backup fields and record identifiers are absent from its inputs.
        journal.add(ObservationEvent(Observation.BACKUP_ERROR, ResultCode.INVALID,
            durationMs = Long.MAX_VALUE, bytes = Int.MAX_VALUE))
        val row = journal.snapshot().getJSONArray("events").getJSONObject(0)
        assertEquals(setOf("epochMinute", "operation", "result", "durationMs", "bytes"),
            row.keys().asSequence().toSet())
        assertEquals(86_400_000L, row.getLong("durationMs"))
        assertEquals(32 * 1024 * 1024, row.getInt("bytes"))
    }

    private fun export(store: LocalObservability, stream: LocalObservability.Stream): JSONObject =
        ByteArrayOutputStream().use {
            store.export(stream, it)
            JSONObject(it.toString("UTF-8"))
        }
}
