package app.pumping

import android.app.Application
import androidx.room.Room
import app.pumping.data.*
import app.pumping.sync.*
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.reminders.Reminders
import app.pumping.observability.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File

open class PumpingApp : Application() {
    private fun database(path: String) = Room.databaseBuilder(this, PumpDatabase::class.java, path)
        .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE)
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)
        .addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) = installSyncTriggers(db)
            override fun onOpen(db: SupportSQLiteDatabase) {
                db.execSQL("PRAGMA synchronous=FULL")
                observability.diagnostic(Observation.DATABASE_OPEN, ResultCode.SUCCESS)
            }
        }).build()

    open val db by lazy {
        val normal = database("pumping.db")
        val former = File(noBackupFilesDir, "sync-interface/tracking.db")
        if (former.isFile) runBlocking(Dispatchers.IO) {
            val target = Repository(normal)
            if (normal.syncDao().importEvent(interfaceRecoveryEventId(target)) == null) {
                val previous = database(former.absolutePath)
                try { recoverTrackingStore(target, Repository(previous)) }
                finally { previous.close() }
            }
        }
        normal
    }
    val observability by lazy { LocalObservability(this) }
    val repository by lazy { Repository(db, observe = observability::connection) }
    open val settings by lazy {
        SettingsStore(this, db.dao(), sharedJourneyWriter = { value, initial -> repository.saveSharedJourney(value, initial) })
    }
    val feedingReminders by lazy { app.pumping.reminders.FeedingReminders(this) }
    val reminders by lazy { Reminders(this) }

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous != null) {
            Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
                try {
                    observability.recordCrash()
                } finally {
                    previous.uncaughtException(thread, failure)
                }
            }
        }
        observability.diagnostic(Observation.APP_START, ResultCode.STARTED)
        reminders.createChannels()
    }
}
