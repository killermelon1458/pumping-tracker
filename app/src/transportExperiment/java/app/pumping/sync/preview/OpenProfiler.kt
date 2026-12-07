package app.pumping.sync.preview

import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.room.Room
import androidx.room.RoomDatabase
import app.pumping.R
import app.pumping.data.PumpDatabase
import java.io.File
import java.util.concurrent.Callable
import us.voidpoint.arqs.e2ee.E2ee
import us.voidpoint.arqs.e2ee.E2eeConfig
import us.voidpoint.arqs.e2ee.android.AndroidE2ee
import us.voidpoint.arqs.e2ee.android.AndroidE2eeClock
import us.voidpoint.arqs.e2ee.android.AndroidKeystoreKeyProtector
import us.voidpoint.arqs.e2ee.android.BackupExclusion
import us.voidpoint.arqs.e2ee.android.SupportSqliteStores
import us.voidpoint.arqs.e2ee.android.TransactionRunner

/**
 * Research only (cycle 3, workstream 3): times each step of SecurePreview.open on an existing slot,
 * replicating its sequence with the same library calls (SecurePreview itself is not modified). Read-only
 * apart from what open itself does (Room open, PRAGMAs, idempotent CREATE IF NOT EXISTS, re-adopting the slot's
 * own linked dataset, which reconciles). It does not
 * initialize identities: an absent identity is reported, not created. Wall and thread-CPU milliseconds per step.
 */
internal object OpenProfiler {
    private val CONFIG = E2eeConfig.builder().maxPayloadBytes(128 * 1024)
        .maxPendingInvitations(4).maxRelationships(4).maxDeferredEntries(0).build()

    fun profile(context: Context, slot: String): String {
        require(slot.matches(Regex("[a-z0-9]{1,16}")))
        val steps = StringBuilder()
        var wall = SystemClock.elapsedRealtime()
        var cpu = Debug.threadCpuTimeNanos()
        fun mark(name: String) {
            val w = SystemClock.elapsedRealtime(); val c = Debug.threadCpuTimeNanos()
            steps.append(" $name=${w - wall}/${(c - cpu) / 1_000_000}")
            wall = w; cpu = c
        }
        val start = SystemClock.elapsedRealtime()
        val file = File(File(context.noBackupFilesDir, "secure-preview"), "$slot.db")
        val room = Room.databaseBuilder(context, PumpDatabase::class.java, file.path)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()
        mark("roomBuild")
        try {
            val database = room.openHelper.writableDatabase
            mark("roomOpen")
            database.execSQL("PRAGMA synchronous=FULL")
            database.query("PRAGMA synchronous").use { it.moveToFirst() }
            mark("pragmas")
            val store = SupportSqliteStores.create(database, object : TransactionRunner {
                override fun <T> runInTransaction(body: Callable<T>): T = room.runInTransaction(body)
            })
            mark("store")
            BackupExclusion.check(context, store, R.xml.data_extraction_rules, 0)
            mark("backupCheck")
            val protector = AndroidKeystoreKeyProtector.create(context, namespace = "pumping-preview-$slot")
            mark("keystoreProtector")
            val clock = AndroidE2eeClock.create(context)
            mark("clock")
            val status = E2ee.probe(store)
            mark("probe")
            if (status == E2ee.IdentityStatus.PRESENT) {
                AndroidE2ee.load(store, protector, CONFIG, clock)
                mark("e2eeLoad")
            } else steps.append(" identity=ABSENT")
            // SecurePreview.open ends with adoptDataset, which runs a full SyncEngine.reconcile. Time it twice in
            // this process: the first run includes cold (unoptimized debug) code, the second shows the data-
            // proportional part. Only the slot's own current dataset is adopted: the same idempotent step open runs.
            val repository = app.pumping.data.Repository(room)
            mark("repository")
            val local = kotlinx.coroutines.runBlocking { repository.sync.localState() }
            if (local.linked) {
                kotlinx.coroutines.runBlocking { repository.sync.adoptDataset(local.dataset) }
                mark("adoptCold")
                kotlinx.coroutines.runBlocking { repository.sync.adoptDataset(local.dataset) }
                mark("adoptWarm")
                steps.append(" groups=${kotlinx.coroutines.runBlocking { repository.sync.groups() }.size}")
            } else steps.append(" dataset=UNLINKED")
            steps.append(" dbKb=${file.length() / 1024}")
        } finally {
            room.close()
        }
        return "openProfile totalMs=${SystemClock.elapsedRealtime() - start}${steps} (wall/threadCpu ms) " +
            "processCpuMs=${Process.getElapsedCpuTime()}"
    }
}
