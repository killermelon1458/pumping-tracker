package app.pumping

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import app.pumping.ui.appearanceOf
import app.pumping.ui.foundation.GroupLayout
import app.pumping.ui.foundation.LightSurface
import app.pumping.ui.foundation.ThemeMode
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** App-local appearance preferences: one authoritative store, compatible with 1.6.32, never in backups. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class AppearancePreferencesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var file: File
    private lateinit var data: DataStore<Preferences>
    private lateinit var store: SettingsStore

    @Before fun setUp() {
        file = File(context.cacheDir, "appearance-${System.nanoTime()}.preferences_pb")
        data = PreferenceDataStoreFactory.create(scope = scope) { file }
        store = SettingsStore(context, isolatedStore = data)
    }

    @After fun tearDown() { scope.cancel(); file.delete() }

    private fun keys() = runBlocking { data.data.first().asMap().keys.map { it.name }.toSet() }

    @Test fun freshInstallDefaultsToDarkHarmonyStandardWithoutWriting() = runBlocking {
        val s = store.settings.first()
        assertEquals(ThemeMode.DARK, appearanceOf(s).mode)
        assertEquals(GroupLayout.HYBRID, appearanceOf(s).layout)
        assertEquals(LightSurface.STANDARD, appearanceOf(s).light)
        assertTrue("reading appearance writes nothing", keys().none { it in setOf(THEME_MODE_KEY, GROUP_LAYOUT_KEY, LIGHT_SURFACE_KEY, "dark") })
    }

    @Test fun upgradeFrom1632KeepsTheExistingDarkChoiceAndSelectsNoNewLightSurface() = runBlocking {
        data.edit { it[booleanPreferencesKey("dark")] = false } // 1.6.32 stored only this key
        val a = appearanceOf(store.settings.first())
        assertEquals(ThemeMode.LIGHT, a.mode)
        assertEquals(LightSurface.STANDARD, a.light) // the existing light theme, not a new default
        // (The existing input-unit upgrade may write its own keys on first read; no appearance key is written.)
        assertTrue(keys().none { it in setOf(THEME_MODE_KEY, GROUP_LAYOUT_KEY, LIGHT_SURFACE_KEY) })
        assertFalse(store.settings.first().dark)
    }

    @Test fun lightAndDarkWriteTheExistingKeyAndFollowSystemKeepsItForDowngrade() = runBlocking {
        store.saveThemeMode("light")
        assertFalse(store.settings.first().dark)
        store.saveThemeMode("system")
        val s = store.settings.first()
        assertEquals(ThemeMode.SYSTEM, appearanceOf(s).mode)
        assertFalse("downgrade to 1.6.32 reads the last explicit choice", s.dark)
        assertTrue(s.darkTheme(systemDark = true)); assertFalse(s.darkTheme(systemDark = false))
        store.saveThemeMode("dark")
        assertEquals(ThemeMode.DARK, appearanceOf(store.settings.first()).mode)
        assertNull(data.data.first()[stringPreferencesKey(THEME_MODE_KEY)])
    }

    @Test fun layoutAndSurfaceAreStoredByStableNameAndUnknownNamesReadAsDefaults() = runBlocking {
        store.saveAppearance(GROUP_LAYOUT_KEY, GroupLayout.SEGMENTED.name)
        store.saveAppearance(LIGHT_SURFACE_KEY, LightSurface.PAPER.name)
        appearanceOf(store.settings.first()).let { assertEquals(GroupLayout.SEGMENTED, it.layout); assertEquals(LightSurface.PAPER, it.light) }
        data.edit { it[stringPreferencesKey(GROUP_LAYOUT_KEY)] = "FUTURE"; it[stringPreferencesKey(LIGHT_SURFACE_KEY)] = "FUTURE" }
        appearanceOf(store.settings.first()).let { assertEquals(GroupLayout.HYBRID, it.layout); assertEquals(LightSurface.STANDARD, it.light) }
        assertTrue(runCatching { store.saveAppearance("dark", "x") }.isFailure)
        assertTrue(runCatching { store.saveThemeMode("auto") }.isFailure)
    }

    @Test fun backupsExportOnlyTheExistingDarkFlag() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, PumpDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = Repository(db)
            val settings = SettingsStore(context, repo.dao, isolatedStore = data)
            settings.saveThemeMode("light"); settings.saveThemeMode("system")
            settings.saveAppearance(GROUP_LAYOUT_KEY, "SEGMENTED"); settings.saveAppearance(LIGHT_SURFACE_KEY, "MIST")
            val text = Backup(repo, settings).export()
            listOf(THEME_MODE_KEY, GROUP_LAYOUT_KEY, LIGHT_SURFACE_KEY, "SEGMENTED", "MIST").forEach {
                assertFalse("backup must not contain $it", text.contains(it))
            }
            assertTrue(JSONObject(text).toString().contains("\"dark\":false"))
        } finally { db.close() }
    }
}
