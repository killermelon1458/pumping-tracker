package app.pumping

import app.pumping.sync.preview.openSecureLab

import android.content.Intent
import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.preview.PairingCard
import app.pumping.sync.preview.SecurePreview
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.pumping.sync.preview.SecurePreviewActivity
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource

class UnifiedPreviewUiTest {
    @get:Rule(order = 0) val isolatedPreview: ExternalResource = object : ExternalResource() {
        override fun before() {
            SecurePreviewActivity.instrumentationRelaySlot = UUID.randomUUID().toString().replace("-", "").take(14)
        }

        override fun after() {
            SecurePreviewActivity.instrumentationRelaySlot = null
        }
    }
    @get:Rule(order = 1) val compose = createAndroidComposeRule<SecurePreviewActivity>()

    @Before fun keepTestWindowVisible() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= 27) {
                activity.setTurnScreenOn(true)
                activity.setShowWhenLocked(true)
            }
        }
    }

    private fun recreatePreview() {
        compose.activityRule.scenario.recreate()
        keepTestWindowVisible()
    }

    @Test fun manualExchangeIsVisibleAndInvalidDataCannotReachApproval() {
        val manual = "Enter pairing data manually"
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Ready").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Fallback host only · port 38493").assertDoesNotExist()
        compose.onNodeWithText(manual).performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Invitation or response").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Invitation or response").performTextInput("not a pairing card")
        compose.onNodeWithText("Review data").performClick()
        val invalid = "Invalid or unsupported pairing data. Generate a new code in this version."
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(invalid).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Approve verified device").assertDoesNotExist()
        compose.onNodeWithText("Connection options").performScrollTo().performClick()
        compose.onNodeWithText("Fallback host only · port 38493").performScrollTo().assertIsDisplayed()
    }

    @Test fun offeredQrAndUnapprovedPeerSurviveRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val card = runBlocking {
            openSecureLab(context, UUID.randomUUID().toString().replace("-", "").take(14)).use {
                PairingCard(it.invitation(), "", emptyList(), 0).encode()
            }
        }
        fun waitFor(label: String) = compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        waitFor("Ready")
        compose.onNodeWithText("Show invitation QR").performScrollTo().performClick()
        waitFor("On the other device, tap Scan pairing QR and scan this invitation directly from this screen.")
        recreatePreview()
        compose.onNodeWithContentDescription("Pairing QR").performScrollTo().assertIsDisplayed()
        waitFor("Ready")
        compose.onNodeWithText("Enter pairing data manually").performScrollTo().assertIsEnabled().performClick()
        waitFor("Invitation or response")
        compose.onNodeWithText("Invitation or response").performTextInput(card)
        compose.onNodeWithText("Review data").performClick()
        waitFor("Approve invitation?")
        repeat(2) {
            recreatePreview()
            waitFor("Approve invitation?")
            compose.onNodeWithText("Approve verified device").assertIsNotEnabled()
        }
        compose.onNodeWithText("Cancel", substring = false).performClick()
        recreatePreview()
        waitFor("Show invitation QR")
        compose.onNodeWithText("Approve invitation?").assertDoesNotExist()
    }

    @Test fun singleEnabledLauncherAndReachableReport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val launchers = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName), 0)
        assertEquals(1, launchers.size)
        assertEquals(if (BuildConfig.BUILD_TRACK.isEmpty()) "Pumping Dev" else "Pumping GUI", launchers.single().loadLabel(context.packageManager).toString())
        compose.onNodeWithText("Export test report").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Save file").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Share").assertIsDisplayed()
    }

}
