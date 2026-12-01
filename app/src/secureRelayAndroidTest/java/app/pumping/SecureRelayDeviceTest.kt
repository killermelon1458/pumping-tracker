package app.pumping

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runAndroidComposeUiTest
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.preview.OperationalPreviewRelay
import app.pumping.sync.preview.PairingCard
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.preview.SecurePreviewActivity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Each invocation opens an isolated DB, with no direct transport or listener. */
class SecureRelayDeviceTest {
    private class InterruptedCustody : Exception()

    @OptIn(ExperimentalTestApi::class)
    @Test fun relayOnly() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val action = args.getString("relayAction")
        assumeTrue(action != null)
        val slot = requireNotNull(args.getString("relaySlot"))
        require(slot.matches(Regex("arqs[a-z0-9]{5,16}")))
        val folder = File(context.filesDir, "secure-preview-fixtures/$slot").apply { mkdirs() }
        val observe = (context.applicationContext as PumpingApp).observability::connection
        val relay = OperationalPreviewRelay(context, observe, slot) {
            if (action == "interrupt") throw InterruptedCustody()
        }
        if (action == "open-and-receive" || action == "submit-offline") {
            if (action == "open-and-receive") {
                SecurePreview.open(context, slot).use { assertEquals(0, it.sessionCount()) }
            }
            SecurePreviewActivity.instrumentationRelaySlot = slot
            val app = context.applicationContext as Application
            app.registerActivityLifecycleCallbacks(SyntheticScreen)
            try {
                runAndroidComposeUiTest<SecurePreviewActivity> {
                    if (action == "submit-offline") {
                        val add = "Add synthetic feed and stash"
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Ready").fetchSemanticsNodes().isNotEmpty() }
                        onNodeWithText("Connection options").performScrollTo().performClick()
                        onNodeWithText(add).performScrollTo().performClick()
                    }
                    waitUntil(timeoutMillis = 45_000) {
                        val expected = if (action == "submit-offline") "Relay custody · 3 awaiting application receipts"
                            else "1 pumps · 1 feeds · 1 bags"
                        onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty()
                    }
                }
            } finally {
                app.unregisterActivityLifecycleCallbacks(SyntheticScreen)
                SecurePreviewActivity.instrumentationRelaySlot = null
            }
            return@runBlocking
        }
        SecurePreview.open(context, slot, observe).use { preview ->
            suspend fun checkCycle() = assertTrue(relay.cycle(preview))
            suspend fun pending() = preview.pending(preview.activeRelationship()).size
            fun publish(card: PairingCard) {
                File(folder, "fingerprint").writeText(preview.fingerprint())
                File(folder, "card").writeText(card.encode())
            }
            when (action) {
                "invite" -> {
                    relay.enable(requireNotNull(args.getString("relayOrigin")))
                    publish(PairingCard(preview.invitation(), "", emptyList(), 0, requireNotNull(relay.invite())))
                }
                "respond", "complete" -> {
                    if (action == "respond") relay.enable(requireNotNull(args.getString("relayOrigin")))
                    val card = PairingCard.decode(File(folder, "incoming").readText())
                    assertEquals(0, card.port)
                    val inspected = preview.inspect(card.artifact)
                    assertEquals(File(folder, "compared").readText(), inspected.peerIdentityId.toHex())
                    val paired = preview.approvePhysicallyScanned(inspected)
                    val route = relay.approve(paired.relationship, requireNotNull(card.relay), paired.response != null)
                    paired.response?.let { publish(PairingCard(it, "", emptyList(), 0, requireNotNull(route))) }
                }
                "interrupt" -> {
                    preview.seed()
                    assertEquals(1, pending())
                    try {
                        checkCycle()
                        error("Expected interruption after relay custody")
                    } catch (_: InterruptedCustody) {
                        assertEquals(1, pending())
                    }
                }
                "retry" -> {
                    checkCycle()
                    assertEquals(1, pending())
                }
                "receive" -> {
                    repeat(3) { checkCycle() }
                    assertEquals(1, preview.sessionCount())
                    assertEquals("1 pumps · 1 feeds · 1 bags", preview.counts())
                }
                "confirmed" -> {
                    repeat(3) { checkCycle() }
                    assertEquals(0, pending())
                }
                "disable" -> {
                    relay.disable()
                    assertFalse(relay.cycle(preview))
                }
                "cleanup" -> relay.revokeRoute(preview.activeRelationship())
                "remove-node" -> relay.removeTestIdentity()
                else -> error("Unsupported synthetic relay fixture action")
            }
        }
    }

    /** Keep the isolated synthetic fixture visible on dedicated devices without changing lock settings. */
    private object SyntheticScreen : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, state: Bundle?) {
            if (activity !is SecurePreviewActivity) return
            if (Build.VERSION.SDK_INT >= 27) {
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
}
