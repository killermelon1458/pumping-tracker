package app.pumping.sync.preview

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.data.*
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.sync.installSyncTriggers
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import us.voidpoint.arqs.e2ee.ApplicationContext

private const val DATASET = "0a2b4dd8-770c-4bd8-9c50-f47226761c96"
private val PREVIEW_CONTEXT = ApplicationContext.of("dev.killermelon1458.pumping.synthetic-preview")

internal suspend fun openSecureLab(context: Context, slot: String = "device", observe: (ObservationEvent) -> Unit = {}): SecurePreview =
    withContext(Dispatchers.IO) {
        require(slot.matches(Regex("[a-z0-9]{1,16}")))
        val folder = File(context.noBackupFilesDir, "secure-preview").apply { mkdirs() }
        val room = Room.databaseBuilder(context, PumpDatabase::class.java, File(folder, "$slot.db").path)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    installSyncTriggers(db)
                    db.execSQL("CREATE TABLE preview_inbox (peer TEXT NOT NULL, message TEXT NOT NULL, payload BLOB NOT NULL, PRIMARY KEY(peer,message))")
                    db.execSQL("CREATE TABLE preview_outbox (peer TEXT NOT NULL, operation TEXT NOT NULL, wire BLOB NOT NULL, PRIMARY KEY(peer,operation))")
                }
            }).build()
        try {
            val preview = SecurePreview.attach(context, Repository(room, observe = observe),
                "pumping-preview-$slot", PREVIEW_CONTEXT, observe, lab = true)
            val local = preview.labRepository().sync.localState()
            if (!local.linked || local.dataset != DATASET) preview.labRepository().sync.adoptDataset(DATASET)
            preview
        } catch (failure: Throwable) {
            room.close()
            throw failure
        }
    }


internal suspend fun SecurePreview.seed() {
    val repository = labRepository()
    val started = syncClock()
    val now = System.currentTimeMillis()
    repository.saveSession(Session(start = now - 60_000, end = now, activeSeconds = 60, volume = 25_000))
    observeLab(Observation.PREVIEW_LOCAL_COMMIT, started)
}

internal suspend fun SecurePreview.seedFeedingAndStash() {
    val repository = labRepository()
    val started = syncClock()
    val now = System.currentTimeMillis()
    repository.addBag(Allocation(100_000, "Fridge", 4), now)
    val bag = repository.dao.allBags().last()
    repository.saveFeeding(
        Feeding(start = now, total = 30_000),
        listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 40_000)),
    )
    observeLab(Observation.PREVIEW_LOCAL_COMMIT, started)
}

internal suspend fun SecurePreview.editSyntheticSession() {
    val repository = labRepository()
    val session = repository.dao.allSessions().single()
    repository.saveSession(session.copy(volume = session.volume + 1_000))
}

internal suspend fun SecurePreview.deleteSyntheticSession() {
    val repository = labRepository()
    repository.deleteSession(repository.dao.allSessions().single().id)
}

internal suspend fun SecurePreview.seedAccumulatedHistory() {
    val repository = labRepository()
    // Fixed synthetic dates spread out the rows so the transport fixture tests reconciliation
    // throughput independently of the separately tested overlap/duplicate review policy.
    val base = 1_700_000_000_000L
    repeat(12) { index ->
        val start = base + index * 86_400_000L
        repository.saveSession(Session(start = start, end = start + 60_000,
            activeSeconds = 60, volume = 25_000L + index * 1_000L))
        repository.addBag(Allocation(100_000, "Fridge", 4), start)
        val bag = repository.dao.allBags().last()
        repository.saveFeeding(Feeding(start = start, total = 30_000),
            listOf(FeedingWithdrawalRequest(bagId = bag.id, amount = 40_000)))
    }
    val sessions = repository.dao.allSessions()
    repository.saveSession(sessions.first().copy(volume = 42_000))
    repository.deleteSession(sessions.last().id)
}
