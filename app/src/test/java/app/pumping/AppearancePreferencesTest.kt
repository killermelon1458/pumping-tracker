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
import app.pumping.ui.PUMPING_IDENTITY
import app.pumping.ui.appearanceOf
import app.pumping.ui.foundation.IconStyle
import app.pumping.ui.foundation.ProductPalette
import app.pumping.ui.shell.AppearanceChoice
import app.pumping.ui.shell.ShellIdentity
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

    @Test fun paletteAndIconStyleAreIndependentStableAndDefaultToTheProduct() = runBlocking {
        appearanceOf(store.settings.first()).let {
            assertNull("no stored palette: the product default applies", it.palette)
            assertEquals(ProductPalette.PINK, it.palette(PUMPING_IDENTITY))
            assertEquals(ProductPalette.TEAL, it.palette(ShellIdentity("Another product", ProductPalette.TEAL)))
            assertEquals(IconStyle.COLORFUL, it.icons)
        }
        assertTrue(keys().none { it in setOf(PALETTE_KEY, ICON_STYLE_KEY) })
        store.saveAppearance(PALETTE_KEY, ProductPalette.TEAL.name)
        store.saveAppearance(ICON_STYLE_KEY, IconStyle.MONOCHROME.name)
        appearanceOf(store.settings.first()).let {
            assertEquals(ProductPalette.TEAL, it.palette(PUMPING_IDENTITY))
            assertEquals(IconStyle.MONOCHROME, it.icons)
            assertEquals("palette and icons leave the other choices alone", GroupLayout.HYBRID, it.layout)
            assertEquals(LightSurface.STANDARD, it.light)
        }
        data.edit { it[stringPreferencesKey(PALETTE_KEY)] = "FUTURE"; it[stringPreferencesKey(ICON_STYLE_KEY)] = "FUTURE" }
        appearanceOf(store.settings.first()).let { assertNull(it.palette); assertEquals(IconStyle.COLORFUL, it.icons) }
    }

    @Test fun choicesPersistAcrossARestart() = runBlocking {
        store.saveThemeMode("light")
        store.saveAppearance(PALETTE_KEY, "BLUE"); store.saveAppearance(ICON_STYLE_KEY, "MONOCHROME")
        store.saveAppearance(GROUP_LAYOUT_KEY, "SEGMENTED"); store.saveAppearance(LIGHT_SURFACE_KEY, "LINEN")
        scope.cancel() // the process ends
        val restartScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val reopened = SettingsStore(context, isolatedStore = PreferenceDataStoreFactory.create(scope = restartScope) { file })
            assertEquals(AppearanceChoice(ThemeMode.LIGHT, GroupLayout.SEGMENTED, LightSurface.LINEN, ProductPalette.BLUE, IconStyle.MONOCHROME),
                appearanceOf(reopened.settings.first()))
        } finally { restartScope.cancel() }
    }

    @Test fun upgradeFrom1634KeepsEveryStoredChoiceAndWritesNothingNew() = runBlocking {
        // 1.6.34 stored at most these appearance keys.
        data.edit {
            it[booleanPreferencesKey("dark")] = false
            it[stringPreferencesKey(THEME_MODE_KEY)] = "system"
            it[stringPreferencesKey(GROUP_LAYOUT_KEY)] = "CONTINUOUS"
            it[stringPreferencesKey(LIGHT_SURFACE_KEY)] = "LINEN"
        }
        val before = keys()
        val a = appearanceOf(store.settings.first())
        assertEquals(AppearanceChoice(ThemeMode.SYSTEM, GroupLayout.CONTINUOUS, LightSurface.LINEN, null, IconStyle.COLORFUL), a)
        assertEquals(ProductPalette.PINK, a.palette(PUMPING_IDENTITY))
        assertTrue(keys().none { it in setOf(PALETTE_KEY, ICON_STYLE_KEY) })
        assertTrue(before.all { it in keys() })
    }

    @Test fun backupsExportOnlyTheExistingDarkFlag() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, PumpDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = Repository(db)
            val settings = SettingsStore(context, repo.dao, isolatedStore = data)
            settings.saveThemeMode("light"); settings.saveThemeMode("system")
            settings.saveAppearance(GROUP_LAYOUT_KEY, "SEGMENTED"); settings.saveAppearance(LIGHT_SURFACE_KEY, "MIST")
            settings.saveAppearance(PALETTE_KEY, "TEAL"); settings.saveAppearance(ICON_STYLE_KEY, "MONOCHROME")
            val text = Backup(repo, settings).export()
            listOf(THEME_MODE_KEY, GROUP_LAYOUT_KEY, LIGHT_SURFACE_KEY, PALETTE_KEY, ICON_STYLE_KEY, "SEGMENTED", "MIST", "TEAL", "MONOCHROME").forEach {
                assertFalse("backup must not contain $it", text.contains(it))
            }
            assertTrue(JSONObject(text).toString().contains("\"dark\":false"))
        } finally { db.close() }
    }
}
