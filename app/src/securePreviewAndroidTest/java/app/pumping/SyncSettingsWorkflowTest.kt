package app.pumping

import android.graphics.Bitmap
import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.SyncPairing
import app.pumping.sync.TrackingSyncStatusStore
import app.pumping.sync.preview.OfferKind
import app.pumping.sync.preview.ConnectionCheck
import app.pumping.sync.preview.DEFAULT_ARQS_RELAY
import app.pumping.sync.preview.relayOrigin
import app.pumping.sync.preview.PairingReview
import app.pumping.sync.preview.PairingUiState
import app.pumping.sync.preview.TrackingSynchronizationActivity
import app.pumping.sync.preview.TrackingSyncRuntime
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

private typealias SyncRule = AndroidComposeTestRule<ActivityScenarioRule<TrackingSynchronizationActivity>, TrackingSynchronizationActivity>

/** Shared helpers: dedicated synthetic installations only (TrackingQualificationRunner). */
internal class SyncScreen(private val compose: SyncRule, private val tag: String) {
    val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PumpingApp
    val runtime get() = runBlocking { withContext(Dispatchers.Main) { TrackingSyncRuntime.get(app) } }
    val pairing get() = ViewModelProvider(compose.activity)[PairingUiState::class.java]

    fun wake() = compose.activityRule.scenario.onActivity { activity ->
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 27) {
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
        }
    }

    fun await(text: String, timeout: Long = 15_000L, substring: Boolean = false) = compose.waitUntil(timeout) {
        compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    fun scrollTo(text: String) {
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(text))
    }

    fun click(text: String) {
        scrollTo(text)
        compose.onNode(hasText(text) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
    }

    fun clickInDialog(text: String) = compose.onNode(hasText(text) and hasClickAction()).performClick()

    fun neverPairPrompt() = compose.onNodeWithText("Pair with the other device").assertDoesNotExist()

    /** Full-screen capture, including dialogs, into the app's external files for owner review. */
    fun shot(name: String) {
        compose.waitForIdle()
        Thread.sleep(400)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val folder = File(app.getExternalFilesDir(null), "gui-screenshots").apply { mkdirs() }
        File(folder, "$tag-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun configure(enabled: Boolean, ip: Boolean = true, remote: Boolean = false, paused: Boolean = false) = runBlocking {
        withContext(Dispatchers.Main) {
            val r = TrackingSyncRuntime.get(app)
            r.configure(r.options.value.copy(enabled = enabled, ip = ip, remote = remote, paused = paused))
        }
    }
}

class SyncSettingsWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<TrackingSynchronizationActivity>()
    private val screen = SyncScreen(compose, "single")

    @Before fun dedicatedInstallationOnly() {
        assumeTrue(BuildConfig.TRACKING_SYNC &&
            InstrumentationRegistry.getInstrumentation() is TrackingQualificationRunner &&
            InstrumentationRegistry.getArguments().getString("guiWorkflow") == "single")
        screen.wake()
    }

    @Test fun setupPairingControlsLifecycleAndBackNavigation() {
        // Start from synchronization off with remote relay off: this test never contacts a relay.
        screen.configure(enabled = false, remote = false)
        screen.await("Sync between caregivers")
        screen.neverPairPrompt()
        compose.onNodeWithText("Enable synchronization and pair").assertIsEnabled()
        compose.onNodeWithContentDescription("Local network (IP)").assertIsOn()
        compose.onNodeWithContentDescription("Remote synchronization").assertIsOff()
        compose.onNodeWithText("Show invitation QR").assertDoesNotExist()
        compose.onNodeWithText("Connections").assertDoesNotExist()
        screen.shot("01-disabled-intro")
        // Neither connection selected: the primary action explains why it is unavailable.
        compose.onNodeWithContentDescription("Local network (IP)").performClick()
        compose.onNodeWithText("Choose at least one way to connect.").assertExists()
        compose.onNodeWithText("Enable synchronization and pair").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Local network (IP)").performClick()

        // Device name is the first control and saves itself; no Save button.
        compose.onNodeWithTag("device-name").assertIsDisplayed()
        compose.onNodeWithText("Save device name").assertDoesNotExist()
        compose.onNodeWithTag("device-name").performTextReplacement("Kitchen tablet")
        compose.waitUntil(5_000L) { screen.runtime.options.value.deviceName == "Kitchen tablet" }
        // Advanced works before enabling: the relay address is editable, persisted and restorable, never tested by itself.
        screen.click("Advanced")
        compose.onNodeWithTag("relay-server").performTextReplacement("https://relay.example.org")
        screen.click("Save address")
        compose.waitUntil(5_000L) { screen.runtime.options.value.relayOrigin == relayOrigin("https://relay.example.org") }
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        screen.scrollTo("Test relay server")
        assertEquals(false, screen.runtime.options.value.enabled)
        assertEquals(null, screen.runtime.checks.value[ConnectionCheck.RELAY_SERVER])
        compose.onNodeWithText("Test relay server").assertIsEnabled()
        screen.shot("01b-advanced-before-enable")
        screen.click("Restore default")
        compose.waitUntil(5_000L) { screen.runtime.options.value.relayOrigin == DEFAULT_ARQS_RELAY }
        assertEquals(null, screen.runtime.checks.value[ConnectionCheck.RELAY_SERVER])
        screen.click("Advanced")

        screen.click("Enable synchronization and pair")
        screen.await("Pair with the other device")
        compose.waitUntil(15_000L) {
            compose.onAllNodes(hasText("Show invitation QR") and isEnabled()).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithText("Scan pairing QR").assertIsEnabled()
        compose.onNodeWithText("Enter pairing data manually").assertIsEnabled()
        compose.onNodeWithText("Checking pairing…").assertDoesNotExist()
        compose.onNodeWithText("Unpair device").assertDoesNotExist()
        screen.shot("02-unpaired")
        // Peer tests are unavailable without a pairing and say why; the relay server test needs the relay on.
        screen.scrollTo("Test local connection to paired device")
        compose.onNodeWithText("Test local connection to paired device").assertIsNotEnabled()
        compose.onNodeWithText("Available after pairing.").assertExists()
        compose.onNodeWithText("Test remote connection to paired device").assertDoesNotExist() // relay is off
        compose.onNodeWithText("Test relay server").assertDoesNotExist()
        screen.shot("03-connections-unpaired")

        // Invalid manual pairing data is rejected without any change.
        screen.click("Enter pairing data manually")
        compose.onNode(hasSetTextAction() and hasText("Pairing data")).performTextInput("{\"p\":1,\"e\":\"not a pairing artifact\"}")
        screen.clickInDialog("Review")
        screen.await("isn't a valid Pumping pairing code", substring = true)
        screen.await("Pair with the other device")
        screen.shot("04-invalid-manual-data")

        // A name typed just before pairing is saved before the invitation is created.
        compose.onNodeWithTag("device-name").performTextReplacement("Nursery phone")
        screen.click("Show invitation QR")
        compose.waitUntil(5_000L) { screen.runtime.options.value.deviceName == "Nursery phone" }

        // Guided invitation: focused screen, back keeps the invitation, explicit cancel ends it.
        screen.await("Let the other device scan this code")
        compose.onNodeWithContentDescription("Pairing QR").assertIsDisplayed()
        compose.onAllNodesWithText("Scan response").assertCountEquals(2) // QR screen and the pairing card behind it
        compose.onNodeWithText("Step 1 of 2 · Invitation").assertExists()
        assertEquals(OfferKind.INVITATION, screen.pairing.offeredKind)
        screen.shot("05-invitation-qr")
        pressBack()
        screen.await("Pairing in progress")
        compose.onNodeWithText("Let the other device scan this code").assertDoesNotExist()
        screen.shot("06-pairing-in-progress")
        screen.click("Show invitation again")
        screen.await("Let the other device scan this code")
        screen.clickInDialog("Close")
        screen.click("Cancel pairing")
        screen.await("Pairing cancelled", substring = true)
        screen.await("Pair with the other device")
        assertEquals(null, screen.pairing.offered)

        // Pause and resume are distinct from turning off; nothing is unpaired.
        screen.click("Pause synchronization")
        screen.await("Synchronization paused")
        screen.shot("07-paused-unpaired")
        screen.click("Resume")
        screen.await("Pair with the other device")

        // Identity-dependent advanced controls appear once an identity exists.
        screen.click("Advanced")
        screen.await("This device's fingerprint")
        screen.scrollTo("Reset synchronization identity")
        compose.onNodeWithText("Export synchronization report").assertExists()
        screen.shot("08-advanced")

        // Abandoned setup can be cancelled; the screen returns to the introduction.
        screen.click("Cancel setup and turn sync off")
        screen.await("Sync between caregivers")
        assertEquals(false, screen.runtime.options.value.enabled)
        assertNotEquals(SyncPairing.UNKNOWN, TrackingSyncStatusStore.status.value.pairing)
        screen.shot("09-setup-cancelled")
        androidx.test.espresso.Espresso.pressBackUnconditionally() // system back leaves synchronization settings
        compose.waitUntil(10_000L) { compose.activityRule.scenario.state.isAtLeast(androidx.lifecycle.Lifecycle.State.DESTROYED) }
    }
}

/**
 * Two dedicated installations, orchestrated over USB: the host shuttles each public pairing artifact as a file.
 * The camera is the only replaced step: the artifact is delivered exactly as a scan result would be.
 */
class SyncPairingWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<TrackingSynchronizationActivity>()
    private val role: String? = InstrumentationRegistry.getArguments().getString("guiWorkflow")
    private val screen = SyncScreen(compose, role ?: "none")
    private val folder get() = File(screen.app.filesDir, "gui-workflow").apply { mkdirs() }

    private fun publish(name: String, value: String) =
        File(folder, "$name.tmp").apply { writeText(value) }.let { check(it.renameTo(File(folder, name))) }

    private fun receive(name: String, timeout: Long = 240_000L): String {
        val file = File(folder, name)
        val deadline = System.currentTimeMillis() + timeout
        while (!file.isFile) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for $name" }
            Thread.sleep(250)
        }
        return file.readText().trim()
    }

    private fun scanned(text: String) = compose.runOnUiThread { screen.pairing.pendingScan = PairingReview(text, false) }

    @Before fun dedicatedInstallationOnly() {
        assumeTrue(BuildConfig.TRACKING_SYNC &&
            InstrumentationRegistry.getInstrumentation() is TrackingQualificationRunner && role in setOf("inviter", "responder"))
        screen.wake()
    }

    private fun reviewAndMerge() {
        screen.await("Device trusted · review shared history", timeout = 60_000L)
        screen.neverPairPrompt()
        screen.shot("linking")
        screen.await("Merge records", timeout = 120_000L)
        screen.shot("review")
        screen.click("Merge records")
        // The linking card also says "Paired with…"; wait for the mutual approval itself.
        compose.waitUntil(180_000L) { TrackingSyncStatusStore.status.value.pairing == SyncPairing.PAIRED }
        screen.await("Sync now")
        screen.shot("operational")
        screen.scrollTo("Test local connection to paired device")
        compose.onNodeWithText("Test local connection to paired device").assertIsEnabled()
        screen.shot("connections-paired")
        publish("${role}-done", "ok")
    }

    @Test fun guidedQrPairing() {
        File(folder, "${role}-done").delete()
        // Start each two-device run from a fresh synthetic identity; tracking records are not touched.
        val runtime = screen.runtime // resolves on the main thread itself; never nest it inside a Main block
        runBlocking { withContext(Dispatchers.Main) { runtime.resetIdentity() } }
        // guiRemote=true pairs with remote synchronization on (hosted ARQS, disposable synthetic identities).
        val remote = InstrumentationRegistry.getArguments().getString("guiRemote") == "true"
        screen.configure(enabled = true, remote = remote)
        screen.await("Pair with the other device", timeout = 30_000L)
        compose.waitUntil(30_000L) {
            compose.onAllNodes(hasText("Show invitation QR") and isEnabled()).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        if (role == "inviter") {
            screen.click("Show invitation QR")
            screen.await("Let the other device scan this code")
            screen.shot("invitation")
            publish("invitation", requireNotNull(screen.pairing.offered))
            val response = receive("response")
            // The QR screen's Scan response opens the camera; deliver the artifact as its scan result instead.
            screen.clickInDialog("Close")
            screen.await("Pairing in progress")
            scanned(response)
            screen.await("Approve response?")
            screen.shot("approve-response")
            screen.clickInDialog("I scanned it directly · Approve")
            compose.waitUntil(30_000L) { screen.pairing.offered == null }
            reviewAndMerge()
        } else {
            val invitation = receive("invitation")
            compose.onNodeWithText("Scan pairing QR").assertIsEnabled()
            scanned(invitation)
            screen.await("Approve invitation?")
            screen.shot("approve-invitation")
            screen.clickInDialog("I scanned it directly · Approve")
            screen.await("Show this response to the inviting device", timeout = 30_000L)
            compose.onNodeWithText("Step 2 of 2 · Response").assertExists()
            assertEquals(OfferKind.RESPONSE, screen.pairing.offeredKind)
            screen.shot("response-qr")
            publish("response", requireNotNull(screen.pairing.offered))
            screen.clickInDialog("Done")
            reviewAndMerge()
        }
        // Both devices end with the same causal status: never an unpaired prompt.
        compose.onNodeWithText("Pair device").assertDoesNotExist()
    }
}
