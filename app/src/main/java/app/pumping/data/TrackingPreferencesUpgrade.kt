package app.pumping.data

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first

private val applied = booleanPreferencesKey("trackingStoreUpgrade14")
private val recoverable = setOf("pumpingInputUnit", "feedingInputUnit", "stashInputUnit",
    "inputUnit", "unit", "displayUnit", "dark", "24h", "intervals", "fridge", "freezer",
    "deep", "deepDays", "savings", "timePickerStyle", "feedingRecordEnd",
    "feedingMinutes", "feedingReference", "feedingAutomatic", "reminderMinutes", "pumpReference",
    "morningHour", "partsAt", "partsDays", "expiryAlerts")

internal class TrackingPreferencesUpgrade(context: Context) : DataMigration<Preferences> {
    private val previous = File(context.noBackupFilesDir, "sync-interface/tracking.preferences_pb")
    override suspend fun shouldMigrate(currentData: Preferences) = previous.isFile && currentData[applied] != true

    override suspend fun migrate(currentData: Preferences): Preferences {
        val scope = CoroutineScope(Dispatchers.IO)
        try {
            val former = PreferenceDataStoreFactory.create(scope = scope) { previous }.data.first()
            return mergeTrackingPreferences(currentData, former)
        } finally {
            scope.cancel()
        }
    }

    override suspend fun cleanUp() = Unit
}

internal fun mergeTrackingPreferences(current: Preferences, former: Preferences): Preferences =
    current.toMutablePreferences().apply {
        val existing = current.asMap().keys.map { it.name }.toSet()
        for ((key, value) in former.asMap()) {
            if (key.name !in existing && (key.name in recoverable || key.name.startsWith("editor-layout-"))) {
                @Suppress("UNCHECKED_CAST")
                set(key as Preferences.Key<Any>, value)
            }
        }
        this[applied] = true
    }
