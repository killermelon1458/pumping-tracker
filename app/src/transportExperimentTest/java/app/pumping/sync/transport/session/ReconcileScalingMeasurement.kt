package app.pumping.sync.transport.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.PumpingApp
import app.pumping.data.PumpDatabase
import app.pumping.data.Repository
import app.pumping.data.Session
import app.pumping.data.newId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Measurement, not a regression test (transport research, secure-initialization workstream). Runs only with
 * PUMPING_MEASURE=1. It answers one question for the primary agent: how does the cost of
 * `SyncEngine.adoptDataset` (run by every SecurePreview.open, i.e. every woken background sync) and of applying
 * one received group grow with the number of uncompacted groups? On the S21, the woken phone's open time grew
 * by about 1 s per completed session within a batch (6.4 s to 10.5 s over five sessions).
 *
 * Robolectric's SQLite runs on the host JVM, so absolute times are not device times; the growth shape
 * (flat, linear or superlinear in history) is what carries over. Synthetic sessions only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = PumpingApp::class)
class ReconcileScalingMeasurement {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun adoptAndReceiveCostByHistory() = runBlocking {
        assumeTrue(System.getenv("PUMPING_MEASURE") == "1")
        val lines = mutableListOf("groups adoptMs receiveOneMs")
        for (n in listOf(10, 50, 100, 200, 400)) {
            val name = "reconcile-${UUID.randomUUID()}.db"
            val peerName = "reconcile-peer-${UUID.randomUUID()}.db"
            val db = Room.databaseBuilder(context, PumpDatabase::class.java, name).allowMainThreadQueries().build()
            val peerDb = Room.databaseBuilder(context, PumpDatabase::class.java, peerName).allowMainThreadQueries().build()
            try {
                val a = Repository(db)
                val b = Repository(peerDb)
                val dataset = a.sync.localState().dataset
                a.sync.adoptDataset(dataset); b.sync.adoptDataset(dataset)
                repeat(n) { i -> val start = 1_000_000L + i * 3_600_000L; a.saveSession(Session(newId(), start, start + 1_200_000, 1200, 100_000)) }
                val groups = a.sync.groups()
                // Warm up class loading and SQLite statement caches once per database.
                a.sync.adoptDataset(dataset)
                val adopt = median { a.sync.adoptDataset(dataset) }
                // The peer holds the same history except the newest group, then receives it.
                groups.dropLast(1).forEach { b.sync.receive(it) }
                val receiveStart = System.nanoTime()
                b.sync.receive(groups.last())
                val receive = (System.nanoTime() - receiveStart) / 1_000_000
                lines += "${groups.size} $adopt $receive"
            } finally {
                db.close(); peerDb.close(); context.deleteDatabase(name); context.deleteDatabase(peerName)
            }
        }
        println("RECONCILE_SCALING\n" + lines.joinToString("\n"))
    }

    private suspend fun median(block: suspend () -> Unit): Long =
        (1..3).map { val s = System.nanoTime(); block(); (System.nanoTime() - s) / 1_000_000 }.sorted()[1]
}
