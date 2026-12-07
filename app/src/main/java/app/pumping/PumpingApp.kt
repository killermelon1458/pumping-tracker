package app.pumping

import android.app.Application
import androidx.room.Room
import app.pumping.data.*
import app.pumping.sync.*
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.reminders.Reminders
import app.pumping.observability.*
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File

open class PumpingApp : Application() {
    private val integrationDirectory by lazy { File(noBackupFilesDir, "sync-interface").apply { mkdirs() } }

    open val db by lazy {
        val path = if (BuildConfig.SYNC_INTERFACE_TEST_DATA) File(integrationDirectory, "tracking.db").absolutePath
            else "pumping.db"
        Room.databaseBuilder(this, PumpDatabase::class.java, path)
            .apply {
                if (BuildConfig.SYNC_INTERFACE_TEST_DATA) {
                    setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE)
                }
            }
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)
            .addCallback(object : androidx.room.RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) = installSyncTriggers(db)
                override fun onOpen(db: SupportSQLiteDatabase) {
                    if (BuildConfig.SYNC_INTERFACE_TEST_DATA) db.execSQL("PRAGMA synchronous=FULL")
                    observability.diagnostic(Observation.DATABASE_OPEN, ResultCode.SUCCESS)
                }
            })
            .build()
    }
    val observability by lazy { LocalObservability(this) }
    val repository by lazy { Repository(db, observe = observability::connection) }
    open val settings by lazy {
        val testPreferences = if (BuildConfig.SYNC_INTERFACE_TEST_DATA) {
            PreferenceDataStoreFactory.create {
                File(integrationDirectory, "tracking.preferences_pb")
            }
        } else null
        SettingsStore(this, db.dao(), testPreferences,
            sharedJourneyWriter = { value, initial -> repository.saveSharedJourney(value, initial) })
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
