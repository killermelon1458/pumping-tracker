package app.pumping

import android.app.Application
import androidx.room.Room
import app.pumping.data.*
import app.pumping.sync.*
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.reminders.Reminders

open class PumpingApp : Application() {
    open val db by lazy {
        Room.databaseBuilder(this, PumpDatabase::class.java, "pumping.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)
            .addCallback(object:androidx.room.RoomDatabase.Callback(){override fun onCreate(db:SupportSQLiteDatabase){installSyncTriggers(db)}})
            .build()
    }
    val repository by lazy { Repository(db) }
    open val settings by lazy { SettingsStore(this, db.dao(),sharedJourneyWriter={value,initial->repository.saveSharedJourney(value,initial)}) }
    val feedingReminders by lazy { app.pumping.reminders.FeedingReminders(this) }
    val reminders by lazy { Reminders(this) }

    override fun onCreate() {
        super.onCreate()
        reminders.createChannels()
    }
}
