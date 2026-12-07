package app.pumping

import app.pumping.sync.preview.openSecureLab
import app.pumping.sync.preview.seed
import app.pumping.sync.preview.seedFeedingAndStash
import app.pumping.sync.preview.seedAccumulatedHistory

import android.app.Activity
import android.app.Application
import android.app.job.JobScheduler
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
import app.pumping.observability.Observation
import app.pumping.observability.ObservationEvent
import app.pumping.observability.PathKind
import app.pumping.observability.ResultCode
import app.pumping.sync.preview.OperationalPreviewRelay
import app.pumping.sync.preview.PREVIEW_PORT
import app.pumping.sync.preview.PreviewCoordinator
import app.pumping.sync.preview.PreviewLan
import app.pumping.sync.preview.PreviewSyncJob
import app.pumping.sync.transport.AndroidIpDiscovery
import app.pumping.sync.transport.OpaqueSocketTransport
import java.net.InetAddress
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.withTimeout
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
        val events = java.util.concurrent.ConcurrentLinkedQueue<ObservationEvent>()
        val observe: (ObservationEvent) -> Unit = {
            events += it
            (context.applicationContext as PumpingApp).observability.connection(it)
        }
        val lanAddress = args.getString("relayLanAddress")
        val relay = OperationalPreviewRelay(context, observe, slot) {
            if (action == "interrupt") throw InterruptedCustody()
        }
        fun reportTiming(message: String) {
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("multiResult", "MULTI_RESULT $message")
            })
        }
        if (action == "open-and-receive" || action == "submit-offline") {
            if (action == "open-and-receive") {
                openSecureLab(context, slot).use { assertEquals(0, it.sessionCount()) }
            }
            SecurePreviewActivity.instrumentationRelaySlot = slot
            val app = context.applicationContext as Application
            app.registerActivityLifecycleCallbacks(SyntheticScreen)
            try {
                runAndroidComposeUiTest<SecurePreviewActivity> {
                    if (action == "submit-offline") {
                        val add = "Add synthetic feed and stash"
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Ready").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
                        onNodeWithText("Connection options").performScrollTo().performClick()
                        onNodeWithText(add).performScrollTo().performClick()
                    }
                    waitUntil(timeoutMillis = 45_000) {
                        val expected = if (action == "submit-offline") "Relay custody · 3 awaiting application receipts"
                            else "1 pumps · 1 feeds · 1 bags"
                        onAllNodesWithText(expected).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                    }
                }
            } finally {
                app.unregisterActivityLifecycleCallbacks(SyntheticScreen)
                SecurePreviewActivity.instrumentationRelaySlot = null
            }
            return@runBlocking
        }
        if (action == "live-backlog") {
            SecurePreviewActivity.instrumentationRelaySlot = slot
            SecurePreviewActivity.instrumentationLanEnabled = lanAddress != null
            val app = context.applicationContext as Application
            app.registerActivityLifecycleCallbacks(SyntheticScreen)
            try {
                runAndroidComposeUiTest<SecurePreviewActivity>(testTimeout = 5.minutes) {
                    waitUntil(timeoutMillis = 210_000) {
                        onAllNodesWithText("11 pumps · 12 feeds · 12 bags").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() &&
                            onAllNodesWithText("Both devices reconciled at the last check.").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                    }
                    File(folder, "ui-verified").writeText("ready")
                    withContext(Dispatchers.IO) {
                        withTimeout(120_000) {
                            while (!File(folder, "ui-finish").isFile) delay(100)
                        }
                    }
                }
            } finally {
                app.unregisterActivityLifecycleCallbacks(SyntheticScreen)
                SecurePreviewActivity.instrumentationRelaySlot = null
                SecurePreviewActivity.instrumentationLanEnabled = false
            }
            return@runBlocking
        }
        if (action == "live-enrollment") {
            val peer = openSecureLab(context, slot).use { it.activeRelationship() }
            assertFalse(relay.hasRoute(peer))
            SecurePreviewActivity.instrumentationRelaySlot = slot
            SecurePreviewActivity.instrumentationLanEnabled = true
            val app = context.applicationContext as Application
            app.registerActivityLifecycleCallbacks(SyntheticScreen)
            try {
                runAndroidComposeUiTest<SecurePreviewActivity>(testTimeout = 3.minutes) {
                    waitUntil(timeoutMillis = 90_000) { relay.hasRoute(peer) }
                    File(folder, "enrolled").writeText("ready")
                    waitUntil(timeoutMillis = 40_000) { File(folder, "enrollment-finish").isFile }
                }
            } finally {
                app.unregisterActivityLifecycleCallbacks(SyntheticScreen)
                SecurePreviewActivity.instrumentationRelaySlot = null
                SecurePreviewActivity.instrumentationLanEnabled = false
            }
            return@runBlocking
        }
        if (action == "multi-background") {
            openSecureLab(context, slot, observe).use { it.seed() }
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val submitted = android.os.SystemClock.elapsedRealtime()
            assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(PreviewSyncJob.fixtureJob(context, slot)))
            try {
                withTimeout(50_000) {
                    while (scheduler.getPendingJob(PreviewSyncJob.FIXTURE) != null) delay(250)
                }
                val completed = android.os.SystemClock.elapsedRealtime()
                openSecureLab(context, slot, observe).use { preview ->
                    val peer = preview.activeRelationship()
                    assertEquals(1, preview.pending(peer).size)
                    assertEquals(1, preview.relayCustodyCount(peer))
                }
                reportTiming("backgroundScheduleToCompletionMs=${completed - submitted}")
            } finally {
                scheduler.cancel(PreviewSyncJob.FIXTURE)
            }
            return@runBlocking
        }
        openSecureLab(context, slot, observe).use { preview ->
            suspend fun checkCycle() = assertTrue(relay.cycle(preview))
            suspend fun pending() = preview.pending(preview.activeRelationship()).size
            val coordinator = PreviewCoordinator(observe)
            suspend fun coordinated(useRelay: Boolean, expectDirect: Boolean, pollDue: Boolean = true): PreviewCoordinator.Outcome {
                val start = android.os.SystemClock.elapsedRealtime()
                coordinator.retryDirect()
                val outcome = OpaqueSocketTransport(observe = observe).use { socket ->
                    coordinator.advance(preview, { peer ->
                        PreviewLan(AndroidIpDiscovery(context)).connect(preview, peer, preview.peerRoute(peer), null,
                            socket, allowDiscovery = false) {}
                    }, relay.takeIf { useRelay }, pollDue)
                }
                assertEquals(expectDirect, outcome.directReceipts > 0)
                reportTiming("direct=${outcome.direct} relay=${outcome.relay} pending=${outcome.pending} custody=${outcome.custody} passMs=${android.os.SystemClock.elapsedRealtime() - start}")
                return outcome
            }
            fun card(artifact: String, hint: app.pumping.sync.preview.RelayHint?) =
                if (lanAddress == null) PairingCard(artifact, "", emptyList(), 0, hint)
                else PairingCard(artifact, "pumping-preview-0123456789abcdef", listOf(lanAddress), PREVIEW_PORT, hint)
            fun publish(card: PairingCard) {
                File(folder, "fingerprint").writeText(preview.fingerprint())
                File(folder, "card").writeText(card.encode())
            }
            when (action) {
                "invite" -> {
                    relay.enable(requireNotNull(args.getString("relayOrigin")))
                    publish(card(preview.invitation(), requireNotNull(relay.invite())))
                }
                "invite-lan" -> {
                    assertFalse(relay.enabled())
                    publish(card(preview.invitation(), null))
                }
                "respond-lan", "complete-lan" -> {
                    assertFalse(relay.enabled())
                    val remoteCard = PairingCard.decode(File(folder, "incoming").readText())
                    assertEquals(PREVIEW_PORT, remoteCard.port)
                    assertEquals(null, remoteCard.relay)
                    val inspected = preview.inspectForReview(remoteCard.artifact)
                    assertEquals(File(folder, "compared").readText(), inspected.peerIdentityId.toHex())
                    val paired = preview.approvePhysicallyScanned(inspected)
                    preview.rememberPeerRoute(paired.relationship, remoteCard)
                    assertFalse(relay.hasRoute(paired.relationship))
                    paired.response?.let { publish(card(it, null)) }
                }
                "enable-late" -> {
                    val peer = preview.activeRelationship()
                    relay.enable(requireNotNull(args.getString("relayOrigin")))
                    assertTrue(relay.enabled())
                    assertFalse(relay.hasRoute(peer))
                    assertFalse(relay.cycle(preview))
                    assertTrue(events.any { it.operation == Observation.RELAY_ELIGIBILITY && it.result == ResultCode.UNAVAILABLE })
                }
                "deposit-backlog" -> {
                    val peer = preview.activeRelationship()
                    assertTrue(relay.hasRoute(peer))
                    assertEquals(38, pending())
                    checkCycle()
                    assertTrue(preview.relayCustodyCount(peer) > 0)
                    assertEquals(38, pending())
                }
                "respond", "complete" -> {
                    if (action == "respond") relay.enable(requireNotNull(args.getString("relayOrigin")))
                    val remoteCard = PairingCard.decode(File(folder, "incoming").readText())
                    assertEquals(if (lanAddress == null) 0 else PREVIEW_PORT, remoteCard.port)
                    val inspected = preview.inspect(remoteCard.artifact)
                    assertEquals(File(folder, "compared").readText(), inspected.peerIdentityId.toHex())
                    val paired = preview.approvePhysicallyScanned(inspected)
                    val route = relay.approve(paired.relationship, requireNotNull(remoteCard.relay), paired.response != null)
                    preview.rememberPeerRoute(paired.relationship, remoteCard)
                    paired.response?.let { publish(card(it, requireNotNull(route))) }
                }
                "engine-backlog" -> {
                    // Android can keep the tablet screen unavailable while the physical relay still works.
                    // This fixture uses the coordinator directly and makes no foreground UI claim.
                    var nextReport = 0L
                    try {
                        withTimeout(200_000) {
                            while (true) {
                                val outcome = coordinator.advance(preview, null, relay, pollDue = true)
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now >= nextReport) {
                                    reportTiming("pending=${outcome.pending} custody=${outcome.custody} " +
                                        "applied=${preview.relayApplicationCount()} accepted=${preview.receiptCount(app.pumping.observability.PathKind.ARQS)} " +
                                        "fresh=${preview.lastRelayReconciliation != null} relay=${outcome.relay}")
                                    nextReport = now + 15_000L
                                }
                                if (outcome.pending == 0 && preview.lastRelayReconciliation != null &&
                                    preview.counts() == "11 pumps · 12 feeds · 12 bags") break
                                delay(800)
                            }
                        }
                    } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                        val results = events.groupingBy { "${it.operation}/${it.result}" }.eachCount()
                        throw AssertionError("ARQS backlog did not reconcile. Event counts: $results", timeout)
                    }
                    assertEquals(app.pumping.observability.PathKind.ARQS, preview.lastSuccessfulPath.value?.first)
                    assertTrue(events.none { it.operation == Observation.IP_EXCHANGE })
                    File(folder, "ui-verified").writeText("ready")
                    withTimeout(40_000) {
                        // A replica that has verified locally still serves its peer's freshness challenge.
                        while (!File(folder, "ui-finish").isFile) {
                            coordinator.advance(preview, null, relay, pollDue = true)
                            delay(800)
                        }
                    }
                }
                "seed-backlog" -> {
                    preview.seedAccumulatedHistory()
                    assertTrue(pending() >= 36)
                }
                "verify-backlog" -> {
                    assertEquals("11 pumps · 12 feeds · 12 bags", preview.counts())
                    assertEquals(0, pending())
                    File(folder, "journal").writeText(preview.groups().sortedBy { it.id }.joinToString("\n") { it.digest })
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
                "multi-fallback" -> {
                    preview.seed()
                    preview.seedFeedingAndStash()
                    val disabled = coordinator.advance(preview, null, null, pollDue = true)
                    assertEquals(3, disabled.pending)
                    assertEquals(0, disabled.custody)
                    assertTrue(disabled.direct == null && disabled.relay == null)
                    val first = coordinated(useRelay = true, expectDirect = false)
                    assertEquals(3, first.pending)
                    assertTrue(first.custody > 0)
                    assertTrue(events.any { it.operation == Observation.ROUTE_FALLBACK && it.path == PathKind.ARQS &&
                        it.result == ResultCode.QUEUED })
                }
                "multi-host" -> {
                    val ready = File(folder, "ready")
                    val expected = requireNotNull(args.getString("relayExpected")).toInt()
                    OpaqueSocketTransport(observe = observe).use { socket ->
                        socket.listen(InetAddress.getByName(requireNotNull(lanAddress)), PREVIEW_PORT) { wire ->
                            runBlocking { preview.receive(wire) }
                        }.use {
                            ready.writeText("ready")
                            withTimeout(40_000) {
                                while (preview.sessionCount() < expected) delay(100)
                            }
                            // A pump alone is not enough. Keep the actual LAN listener alive for dependent groups.
                            withTimeout(15_000) {
                                while (preview.counts() != "$expected pumps · 1 feeds · 1 bags") delay(100)
                            }
                            withTimeout(30_000) {
                                while (!File(folder, "host-finish").isFile) delay(100)
                            }
                            assertEquals("$expected pumps · 1 feeds · 1 bags", preview.counts())
                        }
                    }
                }
                "multi-direct" -> {
                    var end = coordinated(useRelay = true, expectDirect = true)
                    repeat(3) { if (end.pending != 0) end = coordinated(useRelay = true, expectDirect = true) }
                    assertEquals(0, end.pending)
                    assertEquals(0, end.custody)
                    assertFalse(events.any { it.operation == Observation.RELAY_SEND && it.result == ResultCode.QUEUED })
                }
                "multi-receive-background" -> {
                    repeat(2) { checkCycle() }
                    assertEquals(4, preview.sessionCount())
                }
                "multi-drain-stale" -> {
                    repeat(2) { checkCycle() }
                    assertEquals("1 pumps · 1 feeds · 1 bags", preview.counts())
                    assertTrue(events.any { it.operation == Observation.SECURE_ACCEPTANCE && it.result == ResultCode.DUPLICATE })
                    assertTrue(events.any { it.operation == Observation.RELAY_ACK && it.result == ResultCode.SUCCESS })
                }
                "multi-relay-recovery" -> {
                    preview.seed()
                    val result = coordinated(useRelay = true, expectDirect = false)
                    assertEquals(1, result.pending)
                    assertTrue(result.relay == ResultCode.FAILURE || result.relay == ResultCode.TIMEOUT)
                    File(folder, "relay-down").writeText("ready")
                    withTimeout(30_000) {
                        while (!File(folder, "lan-restored").isFile) delay(100)
                    }
                    assertEquals(0, coordinated(useRelay = true, expectDirect = true).pending)
                    assertTrue(events.any { it.operation == Observation.ROUTE_FALLBACK && it.path == PathKind.IP &&
                        it.fromPath == PathKind.ARQS && it.result == ResultCode.SUCCESS })
                }
                "multi-concurrent" -> {
                    val expected = requireNotNull(args.getString("relayExpected")).toInt()
                    preview.seed()
                    OpaqueSocketTransport(observe = observe).use { socket ->
                        socket.listen(InetAddress.getByName(requireNotNull(lanAddress)), PREVIEW_PORT) { wire ->
                            runBlocking { preview.receive(wire) }
                        }.use {
                            File(folder, "ready").writeText("ready")
                            withTimeout(35_000) {
                                while (pending() != 0 || preview.sessionCount() != expected) {
                                    coordinator.advance(preview, { peer ->
                                        PreviewLan(AndroidIpDiscovery(context)).connect(preview, peer, preview.peerRoute(peer),
                                            null, socket, allowDiscovery = false) {}
                                    }, relay, pollDue = true)
                                    delay(800)
                                }
                            }
                            val summary = preview.groups().sortedBy { it.id }.joinToString("\n") { it.digest }
                            File(folder, "journal").writeText(summary)
                            delay(500)
                        }
                    }
                }
                "multi-verify-restart" -> {
                    val expected = requireNotNull(args.getString("relayExpected")).toInt()
                    assertEquals("$expected pumps · 1 feeds · 1 bags", preview.counts())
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

    @OptIn(ExperimentalTestApi::class)
    @Test fun defaultRelayActivationViaSyntheticSyncUi() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val origin = InstrumentationRegistry.getArguments().getString("relayOrigin")
        assumeTrue(origin == app.pumping.sync.preview.DEFAULT_ARQS_RELAY)
        val context = instrumentation.targetContext
        val slot = "arqs" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)
        val relay = OperationalPreviewRelay(context, {}, slot)
        val app = context.applicationContext as Application
        SecurePreviewActivity.instrumentationRelaySlot = slot
        app.registerActivityLifecycleCallbacks(SyntheticScreen)
        try {
            assertFalse(relay.enabled())
            assertEquals(null, relay.configuredOrigin())
            runAndroidComposeUiTest<SecurePreviewActivity> {
                fun shown(label: String) = waitUntil(timeoutMillis = 25_000) {
                    onAllNodesWithText(label).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                }
                shown("Ready")
                onNodeWithText("Connection options").performScrollTo().performClick()
                onNodeWithText(requireNotNull(origin)).performScrollTo().assertExists()
                onNodeWithText("Enable ARQS relay").performScrollTo().performClick()
                shown("Disable ARQS relay")
                assertTrue(relay.enabled())
                onNodeWithText("Disable ARQS relay").performScrollTo().performClick()
                shown("ARQS disabled.")
                assertFalse(relay.enabled())
            }
            assertEquals(origin, relay.configuredOrigin())
        } finally {
            app.unregisterActivityLifecycleCallbacks(SyntheticScreen)
            SecurePreviewActivity.instrumentationRelaySlot = null
            relay.removeTestIdentity()
        }
    }

    @Test fun accumulatedBacklogThroughRealRelayBothReplicas() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val origin = InstrumentationRegistry.getArguments().getString("relayOrigin")
        assumeTrue(origin != null)
        val context = instrumentation.targetContext
        val aSlot = "arqs" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)
        val bSlot = "arqs" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)
        val arqsEvents = java.util.concurrent.ConcurrentLinkedQueue<ObservationEvent>()
        val observe: (ObservationEvent) -> Unit = { arqsEvents.add(it) }
        val aRelay = OperationalPreviewRelay(context, observe, aSlot)
        val bRelay = OperationalPreviewRelay(context, observe, bSlot)
        try {
            aRelay.enable(requireNotNull(origin))
            bRelay.enable(origin)
            openSecureLab(context, aSlot, observe).use { a ->
                openSecureLab(context, bSlot, observe).use { b ->
                    val response = b.approvePhysicallyScanned(b.inspect(a.invitation()))
                    val active = a.approvePhysicallyScanned(a.inspect(requireNotNull(response.response)))
                    val relayResponse = requireNotNull(bRelay.approve(response.relationship, aRelay.invite(), true))
                    aRelay.approve(active.relationship, relayResponse, false)
                    a.seedAccumulatedHistory()
                    val aCoordinator = PreviewCoordinator(observe)
                    val bCoordinator = PreviewCoordinator(observe)
                    // Run the same cycles as an active foreground loop, without supplying any direct route.
                    // The repeated cycles are internal continuation; input is seeded once before the initial trigger.
                    withTimeout(180_000) {
                        while (a.pendingCount(active.relationship) > 0 || b.lastRelayReconciliation == null) {
                            aCoordinator.advance(a, null, aRelay, pollDue = true)
                            bCoordinator.advance(b, null, bRelay, pollDue = true)
                            delay(300)
                        }
                    }
                    assertEquals("11 pumps · 12 feeds · 12 bags", b.counts())
                    assertEquals(0, a.pendingCount(active.relationship))
                    assertEquals(0, a.relayCustodyCount(active.relationship))
                    assertEquals(a.groups().map { it.digest }, b.groups().map { it.digest })
                    assertTrue(arqsEvents.any { it.operation == Observation.PREVIEW_RECONCILIATION &&
                        it.path == PathKind.ARQS && it.result == ResultCode.SUCCESS })
                    assertFalse(arqsEvents.any { it.path == PathKind.IP })
                    bRelay.revokeRoute(response.relationship)
                }
            }
            openSecureLab(context, bSlot).use { assertEquals("11 pumps · 12 feeds · 12 bags", it.counts()) }
        } finally {
            try {
                aRelay.removeTestIdentity()
            } finally {
                bRelay.removeTestIdentity()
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
