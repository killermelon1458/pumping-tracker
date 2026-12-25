package app.pumping.ui.visual

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import app.pumping.data.Repository
import app.pumping.data.Settings
import app.pumping.scenario.ConflictScenarios
import app.pumping.scenario.ReviewStores
import app.pumping.sync.*
import app.pumping.ui.PUMPING_IDENTITY
import app.pumping.ui.foundation.*
import app.pumping.ui.review.ConflictReviewPage
import app.pumping.ui.review.ReviewSource
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Conflict review over the engine's own reviews of the invented scenarios (followup 21). Candidate references. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ConflictReviewVisualTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var zone: TimeZone
    private lateinit var locale: Locale
    private val stores by lazy { ReviewStores() }
    private val metric = Settings(displayUnit = "mL", stashInputUnit = "mL", clock24 = true)
    private val imperial = Settings(displayUnit = "oz", stashInputUnit = "oz", clock24 = false)

    @Before fun fixtures() {
        zone = TimeZone.getDefault(); locale = Locale.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC")); Locale.setDefault(Locale.US)
    }
    @After fun restore() { stores.close(); TimeZone.setDefault(zone); Locale.setDefault(locale) }

    private fun show(set: ConflictScenarios.Set, focus: ((SyncConflict) -> Boolean)? = null, s: Settings = metric, dark: Boolean = true,
                     layout: GroupLayout = GroupLayout.HYBRID, scale: Float = 1f, peer: String? = null) =
        show(runBlocking { stores.scenario(set).first }, focus, s, dark, layout, scale, peer)

    private fun show(a: Repository, focus: ((SyncConflict) -> Boolean)?, s: Settings = metric, dark: Boolean = true,
                     layout: GroupLayout = GroupLayout.HYBRID, scale: Float = 1f, peer: String? = null) {
        val conflicts = runBlocking { a.db.syncDao().allConflicts() }
        val id = focus?.let { conflicts.first(it).id }
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) {
                AppTheme(PUMPING_IDENTITY.defaultPalette, dark, layout) { Surface(color = MaterialTheme.colorScheme.background) {
                    ConflictReviewPage(conflicts, s, peer, ReviewSource(a::readReviews, a::previewReview, a::resolveReview) { _, _, _ -> }, id) {}
                } }
            }
        }
        await(if (id == null) hasText("to review", substring = true) else hasText("Your choice"))
    }
    private fun await(m: SemanticsMatcher) { compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle() }
    private fun about(id: String): (SyncConflict) -> Boolean = { id in it.data }

    private fun dialog(choice: String, name: String) {
        compose.onNode(hasTestTag("choice") and hasText(choice, substring = true)).performScrollTo().performClick()
        await(hasTestTag("outcome-Kept") or hasTestTag("outcome-Removed"))
        VisualCheck.compare(name, compose.onNodeWithTag("outcome-dialog").captureToImage().asAndroidBitmap()).message?.let { throw AssertionError(it) }
    }

    @Test fun listDark() { show(ConflictScenarios.Set.RECORDS); compose.verifyVisual("review-list-dark") }
    @Test fun listLightOz() { show(ConflictScenarios.Set.DUPLICATES, s = imperial, dark = false, layout = GroupLayout.SEGMENTED); compose.verifyVisual("review-list-light-oz") }
    @Test fun listLargeFont() { show(ConflictScenarios.Set.STASH, scale = 1.5f); compose.verifyVisual("review-list-large-font") }

    @Config(qualifiers = "w411dp-h1500dp-xhdpi")
    @Test fun editsDark() { show(ConflictScenarios.Set.RECORDS, about("fx2-c1-pump"), peer = "Partner phone"); compose.verifyVisual("review-edits-dark") }
    @Config(qualifiers = "w360dp-h1900dp-xhdpi")
    @Test fun editsLargeFontLight() { show(ConflictScenarios.Set.RECORDS, about("fx2-c1-pump"), s = imperial, dark = false, scale = 1.5f); compose.verifyVisual("review-edits-large-font-light") }
    @Config(qualifiers = "w411dp-h1300dp-xhdpi")
    @Test fun deleteDark() { show(ConflictScenarios.Set.RECORDS, about("fx2-c2-pump")); compose.verifyVisual("review-delete-dark"); dialog("Delete the pump", "review-delete-outcome-dark") }
    @Config(qualifiers = "w411dp-h1500dp-xhdpi")
    @Test fun routineDark() { show(ConflictScenarios.Set.ROUTINE, about("c7-power")); compose.verifyVisual("review-routine-dark") }
    @Config(qualifiers = "w411dp-h1400dp-xhdpi")
    @Test fun identicalLight() { show(ConflictScenarios.Set.PT0032, about("r3-power"), dark = false); compose.verifyVisual("review-identical-light") }
    @Config(qualifiers = "w411dp-h1500dp-xhdpi")
    @Test fun duplicatePumpDark() { show(ConflictScenarios.Set.DUPLICATES, about("c10-pump-a")); compose.verifyVisual("review-duplicate-dark"); dialog("keep 112 mL", "review-duplicate-outcome-dark") }
    @Config(qualifiers = "w411dp-h1500dp-xhdpi")
    @Test fun overdrawnDark() { show(ConflictScenarios.Set.STASH, { it.kind == "INVENTORY" }); compose.verifyVisual("review-overdrawn-dark") }

    @Config(qualifiers = "w411dp-h1700dp-xhdpi")
    @Test fun backupRestoresDeletedDark() { show(runBlocking { stores.backupReview(true) }, { true }); compose.verifyVisual("review-backup-dark"); dialog("Restore from the backup", "review-backup-outcome-dark") }
    @Test fun backupSavedPumpDark() { show(runBlocking { stores.backupItems() }, about("wearable")); compose.verifyVisual("review-backup-saved-pump-dark"); dialog("Show Wearable", "review-backup-saved-pump-outcome-dark") }
    @Test fun backupListDark() { show(runBlocking { stores.backupItems() }, null); compose.verifyVisual("review-backup-list-dark") }
    @Config(qualifiers = "w411dp-h1700dp-xhdpi")
    @Test fun longDeviceNameLight() { show(ConflictScenarios.Set.RECORDS, about("fx2-c1-pump"), dark = false, scale = 1.3f, peer = "Grandparents' living-room tablet (upstairs)"); compose.verifyVisual("review-long-name-light") }
    // The allocation review has no reference: bags that share a number are told apart by a device code, which is random here.
    @Config(qualifiers = "w411dp-h1700dp-xhdpi")
    @Test fun bagNumberLargeFontDark() { show(ConflictScenarios.Set.STASH, { "#3" in it.data || "number\":3" in it.data && it.kind == "SEMANTIC" }, scale = 1.3f); compose.verifyVisual("review-bag-number-large-font-dark") }

    @Config(qualifiers = "w1138dp-h712dp-xhdpi")
    @Test fun expandedDark() { show(ConflictScenarios.Set.RECORDS, about("fx2-c1-pump")); compose.verifyVisual("review-expanded-dark") }
}
