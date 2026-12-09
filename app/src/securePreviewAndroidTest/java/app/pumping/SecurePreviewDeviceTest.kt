package app.pumping

import app.pumping.sync.preview.RelayDisposition
import app.pumping.sync.preview.openSecureLab
import app.pumping.sync.preview.seed
import app.pumping.sync.preview.seedFeedingAndStash
import app.pumping.sync.preview.editSyntheticSession
import app.pumping.sync.preview.deleteSyntheticSession
import app.pumping.sync.preview.seedAccumulatedHistory

import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import app.pumping.sync.transport.AndroidWifiDirect
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import androidx.test.core.app.ActivityScenario
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.test.runAndroidComposeUiTest
import app.pumping.sync.preview.SecurePreviewActivity
import app.pumping.sync.transport.TransportLabActivity
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.sync.preview.PairingCard
import app.pumping.sync.preview.PreviewLan
import app.pumping.sync.preview.PREVIEW_PORT
import app.pumping.sync.preview.PreviewCoordinator
import app.pumping.sync.preview.FreshnessCheck
import app.pumping.sync.transport.AndroidIpDiscovery
import app.pumping.sync.preview.SecurePreview
import app.pumping.sync.preview.pairingQr
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import app.pumping.sync.transport.OpaqueRoute
import app.pumping.sync.transport.OpaqueSocketTransport
import app.pumping.sync.transport.RouteKind
import java.io.File
import java.net.InetAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.withTimeout
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import android.content.Context
import android.content.Intent
import android.view.WindowManager
import org.junit.Assume.assumeTrue

/** Only this synthetic test runner creates the two isolated preview replicas. */
class SecurePreviewDeviceTest {
    /** USB supplies public pairing fixtures and test commands. TCP carries the sealed operation and receipt. */
    @OptIn(ExperimentalTestApi::class)
    @Test fun twoDeviceFixture() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val action = args.getString("previewAction")
        assumeTrue(action != null)
        val slot = requireNotNull(args.getString("previewSlot"))
        val folder = File(instrumentation.targetContext.filesDir, "secure-preview-fixtures/$slot").apply { mkdirs() }
        fun input(name: String) = File(folder, name).readText().trim()
        fun output(name: String, value: String) {
            File(folder, "$name.partial").apply { writeText(value) }
                .also { check(it.renameTo(File(folder, name))) }
        }
        val context = instrumentation.targetContext
        val observe = (context.applicationContext as PumpingApp).observability::connection
        fun pack(artifact: String): String {
            val prefs = context.getSharedPreferences("preview-lan", Context.MODE_PRIVATE)
            val name = prefs.getString("service", null) ?: ("pumping-preview-" +
                UUID.randomUUID().toString().replace("-", "").take(16)).also {
                check(prefs.edit().putString("service", it).commit())
            }
            val card = PairingCard.forListener(context, artifact, name, PREVIEW_PORT)
            output("hint-count", card.addresses.size.toString())
            return card.encode()
        }
        suspend fun awaitFlag(timeoutMillis: Long, ready: () -> Boolean) = withContext(Dispatchers.IO) {
            withTimeout(timeoutMillis) {
                while (!ready()) kotlinx.coroutines.delay(100)
            }
        }
        if (action == "live-backlog" || action == "live-backlog-pause" || action == "live-backlog-peer") {
            SecurePreviewActivity.instrumentationRelaySlot = slot
            SecurePreviewActivity.instrumentationLanEnabled = true
            try {
                runAndroidComposeUiTest<SecurePreviewActivity>(testTimeout = 4.minutes) {
                    runOnUiThread {
                        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        if (Build.VERSION.SDK_INT >= 27) {
                            activity?.setTurnScreenOn(true)
                            activity?.setShowWhenLocked(true)
                        }
                    }
                    val total = "11 pumps · 12 feeds · 12 bags"
                    if (action == "live-backlog-pause") {
                        waitUntil(timeoutMillis = 65_000) {
                            onAllNodesWithText("pumps ·", substring = true).fetchSemanticsNodes(atLeastOneRootRequired = false)
                                .any { node ->
                                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                                        it.text != "0 pumps · 0 feeds · 0 bags" && it.text != total
                                    }
                                } && onAllNodesWithText("Last verified reconciliation ·", substring = true)
                                .fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
                        }
                        val running = requireNotNull(activity)
                        runOnUiThread { assertTrue(running.moveTaskToBack(true)) }
                        awaitFlag(15_000) { !running.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
                        output("backgrounded", "partial")
                        awaitFlag(30_000) { File(folder, "resume").exists() }
                        context.startActivity(Intent(context, SecurePreviewActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                        awaitFlag(15_000) { running.lifecycle.currentState == Lifecycle.State.RESUMED }
                        output("resumed", "ready")
                    }
                    if (action == "live-backlog-peer") {
                        // Keep the producer's actual listener available while the other device is paused and catching up.
                        waitUntil(timeoutMillis = 155_000) {
                            File(folder, "opener-verified").isFile || File(folder, "finish").isFile
                        }
                    }
                    try {
                        waitUntil(timeoutMillis = if (action == "live-backlog-peer") 45_000 else 115_000) {
                            val complete = onAllNodesWithText(total)
                                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                            val verified = onAllNodesWithText("Both devices reconciled at the last check.")
                                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                            complete && verified
                        }
                    } catch (timeout: ComposeTimeoutException) {
                        val reachedTotal = onAllNodesWithText(total)
                            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                        throw AssertionError(
                            "Foreground reconciliation timed out (lifecycle=${activity?.lifecycle?.currentState}, " +
                                "expected record counts reached=$reachedTotal)",
                            timeout
                        )
                    }
                    output("verified", "matched")
                    awaitFlag(120_000) { File(folder, "finish").exists() }
                }
            } finally {
                SecurePreviewActivity.instrumentationLanEnabled = false
                SecurePreviewActivity.instrumentationRelaySlot = null
            }
            return@runBlocking
        }
        val foreground = if (action?.startsWith("direct-") == true) ActivityScenario.launch(TransportLabActivity::class.java) else null
        try {
            openSecureLab(context, slot, observe).use { preview ->
                when (action) {
                    "invite" -> {
                        output("artifact", preview.invitation())
                        output("fingerprint", preview.fingerprint())
                    }
                    "respond", "complete" -> {
                        val artifact = preview.inspect(input("incoming"))
                        assertEquals(input("compared"), artifact.peerIdentityId.toHex())
                        val result = preview.approvePhysicallyScanned(artifact)
                        output("fingerprint", preview.fingerprint())
                        result.response?.let { output("artifact", it) }
                    }
                    "invite-card" -> {
                        output("artifact", pack(preview.invitation()))
                        output("fingerprint", preview.fingerprint())
                    }
                    "respond-card", "complete-card" -> {
                        val card = PairingCard.decode(input("incoming"))
                        val artifact = preview.inspectForReview(card.artifact)
                        assertEquals(input("compared"), artifact.peerIdentityId.toHex())
                        val result = preview.approvePhysicallyScanned(artifact)
                        preview.rememberPeerRoute(result.relationship, card)
                        output("fingerprint", preview.fingerprint())
                        result.response?.let { output("artifact", pack(it)) }
                    }
                    "seed-unarmed" -> preview.seed()
                    "seed-backlog" -> {
                        preview.seedAccumulatedHistory()
                        assertTrue(preview.pendingCount(preview.activeRelationship()) >= 36)
                    }
                    "host", "direct-host", "host-pull", "host-backlog" -> {
                        val direct = if (action == "direct-host") AndroidWifiDirect(instrumentation.targetContext) {
                            android.util.Log.i("PumpingDirectFixture", it)
                        } else null
                        try {
                            val received = CompletableDeferred<Unit>()
                            OpaqueSocketTransport(observe = observe).use { transport ->
                                val ip = direct?.host()?.ownerAddress
                                    ?: InetAddress.getByName(requireNotNull(args.getString("previewHost")))
                                transport.listen(ip, 0) { envelope ->
                                    runBlocking {
                                        preview.receive(envelope).also {
                                            val completed = if (action == "host-pull" || action == "host-backlog") {
                                                preview.pendingCount(preview.activeRelationship()) == 0
                                            } else preview.sessionCount() == 1
                                            if (completed) received.complete(Unit)
                                        }
                                    }
                                }.use { listener ->
                                    if (direct != null) {
                                        check(Build.VERSION.SDK_INT >= 29)
                                        val context = instrumentation.targetContext
                                        val p2p = requireNotNull(context.getSystemService(WifiP2pManager::class.java))
                                        val channel = requireNotNull(p2p.initialize(context, context.mainLooper, null))
                                        try {
                                            val name = withTimeout(5_000) {
                                                suspendCancellableCoroutine<String> { cont ->
                                                    p2p.requestDeviceInfo(channel) {
                                                        if (cont.isActive) cont.resume(it?.deviceName.orEmpty())
                                                    }
                                                }
                                            }
                                            require(name.isNotBlank()) { "No local P2P name for fixture peer selection" }
                                            output("peer", name)
                                        } finally {
                                            channel.close()
                                        }
                                    }
                                    output("port", listener.port.toString())
                                    if (direct == null) output("route", PairingCard("test-route-only",
                                        "pumping-preview-0123456789abcdef", listOf(ip.hostAddress!!.substringBefore('%')),
                                        listener.port).encode())
                                    withTimeout(95_000) { received.await() }
                                    assertEquals(if (action == "host-backlog") 11 else 1, preview.sessionCount())
                                    // Permit the transport worker to flush its completed reply before closing.
                                    kotlinx.coroutines.delay(if (action in setOf("host-pull", "host-backlog")) 4_000 else 800)
                                }
                            }
                        } finally {
                            direct?.disconnect()
                        }
                    }
                    "send", "direct-send", "pull", "pull-backlog" -> {
                        assertEquals(0, preview.sessionCount())
                        if (action !in setOf("pull", "pull-backlog")) preview.seed()
                        val committed = android.os.SystemClock.elapsedRealtime()
                        val direct = if (action == "direct-send") AndroidWifiDirect(instrumentation.targetContext) {
                            android.util.Log.i("PumpingDirectFixture", it)
                        } else null
                        try {
                            OpaqueSocketTransport(observe = observe).use { transport ->
                                val peer = preview.activeRelationship()
                                val route = if (direct != null) {
                                    val target = input("peer")
                                    val found = withTimeout(18_000) {
                                        direct.discover().first { peers -> peers.count { it.name == target } == 1 }
                                    }.single { it.name == target }
                                    val host = requireNotNull(direct.connect(found).ownerAddress.hostAddress)
                                    transport.route(RouteKind.WIFI_DIRECT, host, requireNotNull(args.getString("previewPort")).toInt())
                                } else {
                                    val host = requireNotNull(args.getString("previewHost"))
                                    if ('%' in host) {
                                        // This fixture already knows the explicitly scoped physical IPv6 route.
                                        // Normal cards leave link-local IPv6 scoping to NSD.
                                        transport.route(RouteKind.IP, host, requireNotNull(args.getString("previewPort")).toInt())
                                            .also { preview.probe(peer, it) }
                                    } else requireNotNull(PreviewLan(AndroidIpDiscovery(context)).connect(
                                        preview, peer, PairingCard.decode(input("route")), null, transport,
                                    ) {})
                                }
                                val sending = android.os.SystemClock.elapsedRealtime()
                                if (action == "pull-backlog") {
                                    assertEquals(0, preview.pendingCount(peer))
                                    val coordinator = PreviewCoordinator(observe)
                                    var check = true
                                    var rounds = 0
                                    var pulled = 0
                                    var verified = false
                                    withTimeout(90_000) {
                                        while (check && !verified) {
                                            val outcome = coordinator.advance(preview, { route }, null, pollDue = false,
                                                checkDirect = check)
                                            rounds++
                                            pulled += outcome.pulled
                                            verified = outcome.freshness == FreshnessCheck.VERIFIED
                                            check = outcome.pulled > 0
                                        }
                                    }
                                    assertTrue("Expected completed authenticated reconciliation", verified)
                                    assertTrue("Expected multi-slice backlog, rounds=$rounds pulled=$pulled", rounds > 4 && pulled >= 36)
                                    assertEquals("11 pumps · 12 feeds · 12 bags", preview.counts())
                                    assertEquals(0, preview.pendingCount(peer))
                                } else if (action == "pull") {
                                    assertEquals(0, preview.pendingCount(peer))
                                    assertEquals(app.pumping.sync.preview.FreshnessCheck.RECEIVED, preview.reconcileDirect(peer, route))
                                    assertEquals(app.pumping.sync.preview.FreshnessCheck.VERIFIED, preview.reconcileDirect(peer, route))
                                    assertEquals(1, preview.sessionCount())
                                } else preview.send(peer, preview.groups().single(), route)
                                instrumentation.sendStatus(2, android.os.Bundle().apply {
                                    val elapsed = android.os.SystemClock.elapsedRealtime()
                                    val timing = if (action == "pull") "pull-and-verify-ms=${elapsed - sending}"
                                        else "commit-to-receipt-ms=${elapsed - committed} send-to-receipt-ms=${elapsed - sending}"
                                    putString("stream", "\nSYNTHETIC_LATENCY $timing\n")
                                })
                            }
                        } finally {
                            direct?.disconnect()
                        }
                    }
                    "verify" -> assertEquals(1, preview.sessionCount())
                    "verify-backlog" -> {
                        assertEquals("11 pumps · 12 feeds · 12 bags", preview.counts())
                        assertEquals(0, preview.pendingCount(preview.activeRelationship()))
                        output("digest", preview.groups().sortedBy { it.id }.joinToString(",") { it.digest })
                    }
                    else -> error("Unknown test fixture action")
                }
            }
        } finally {
            foreground?.close()
        }
    }

    @Test fun seededPreviousApkUpgradeFixture() = runBlocking {
        val registry = InstrumentationRegistry.getInstrumentation()
        val phase = InstrumentationRegistry.getArguments().getString("syntheticUpgradePhase")
        assumeTrue(phase in setOf("seed", "verify"))
        val context = registry.targetContext
        val expected = File(context.filesDir, "synthetic-upgrade-fixture-journal")
        // Keep the calls in this upgrade fixture compatible with the packaged 1.6.10-dev preview.
        openSecureLab(context, "upgradefixture").use { store ->
            if (phase == "seed") {
                assertEquals("0 pumps · 0 feeds · 0 bags", store.counts())
                store.seed()
                store.seedFeedingAndStash()
            }
            assertEquals("1 pumps · 1 feeds · 1 bags", store.counts())
            val journal = store.groups().sortedBy { it.id }.joinToString("\n") { it.digest }
            assertTrue(journal.isNotBlank())
            if (phase == "seed") expected.writeText(journal) else assertEquals(expected.readText(), journal)
        }
    }

    @Test fun expiredLocalResponseCannotBeRestoredForApproval() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val aSlot = UUID.randomUUID().toString().replace("-", "").take(12)
        val bSlot = UUID.randomUUID().toString().replace("-", "").take(12)
        openSecureLab(context, aSlot).use { a ->
            openSecureLab(context, bSlot).use { b ->
                val shortLived = a.invitation(lifetimeMillis = 1)
                val response = requireNotNull(b.approvePhysicallyScanned(b.inspect(shortLived)).response)
                kotlinx.coroutines.delay(10)
                assertTrue(runCatching { a.inspectForReview(response) }.exceptionOrNull()
                    is app.pumping.sync.preview.UnavailablePairingReview)
                assertEquals(null, a.activeRelationshipOrNull())
            }
        }
    }

    @Test fun accumulatedMixedBacklogConvergesAndRecoversLostPullReceipt() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sender = UUID.randomUUID().toString().replace("-", "").take(12)
        val receiver = UUID.randomUUID().toString().replace("-", "").take(12)
        openSecureLab(context, sender).use { a ->
            openSecureLab(context, receiver).use { b ->
                val invited = b.approvePhysicallyScanned(b.inspect(a.invitation()))
                a.approvePhysicallyScanned(a.inspect(requireNotNull(invited.response)))
                a.seedAccumulatedHistory()
                val peer = b.activeRelationship()
                assertEquals(0, b.pendingCount(peer))
                val expected = a.pendingCount(a.activeRelationship())
                assertTrue(expected >= 36)
                OpaqueSocketTransport().use { transport ->
                    var replies = 0
                    val listener = transport.listen(InetAddress.getByName("127.0.0.1"), 0) { request ->
                        val reply = runBlocking { a.receive(request) }
                        // Fail one reply after authenticated acceptance; the route remains usable when retried.
                        if (++replies == 8) throw java.io.EOFException("Fixture closed response")
                        reply
                    }
                    listener.use {
                        val route = transport.route(RouteKind.IP, "127.0.0.1", it.port)
                        val coordinator = PreviewCoordinator {}
                        var next = coordinator.advance(b, { route }, null, pollDue = false, checkDirect = true)
                        var rounds = 1
                        assertTrue("Initial slice: $next", next.pulled > 0)
                        withTimeout(90_000) {
                            while (next.needsDirectFollowup) {
                                next = coordinator.advance(b, { route }, null, pollDue = false, checkDirect = true)
                                rounds++
                            }
                        }
                        assertTrue(rounds > 4)
                        assertEquals(FreshnessCheck.VERIFIED, next.freshness)
                        assertEquals("11 pumps · 12 feeds · 12 bags", b.counts())
                        assertEquals(0, a.pendingCount(a.activeRelationship()))
                        assertEquals(a.groups().map { it.digest }, b.groups().map { it.digest })
                    }
                }
            }
        }
        openSecureLab(context, receiver).use {
            assertEquals("11 pumps · 12 feeds · 12 bags", it.counts())
            assertEquals(0, it.pendingCount(it.activeRelationship()))
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun openingPreviewAutomaticallyDrainsMixedBacklogToVerified() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val aSlot = UUID.randomUUID().toString().replace("-", "").take(12)
        val bSlot = UUID.randomUUID().toString().replace("-", "").take(12)
        openSecureLab(context, aSlot).use { a ->
            OpaqueSocketTransport().use { socket ->
                socket.listen(null, 0) { request -> runBlocking { a.receive(request) } }.use { listener ->
                    val card = PairingCard.forListener(context, a.invitation(),
                        "pumping-preview-0123456789abcdef", listener.port)
                    assumeTrue("This foreground fixture needs an app-visible Wi-Fi interface", card.addresses.isNotEmpty())
                    openSecureLab(context, bSlot).use { b ->
                        val pairing = b.approvePhysicallyScanned(b.inspect(card.artifact))
                        a.approvePhysicallyScanned(a.inspect(requireNotNull(pairing.response)))
                        b.rememberPeerRoute(pairing.relationship, card)
                        assertEquals(0, b.pendingCount(pairing.relationship))
                    }
                    a.seedAccumulatedHistory()
                    SecurePreviewActivity.instrumentationLanEnabled = true
                    SecurePreviewActivity.instrumentationRelaySlot = bSlot
                    try {
                        runAndroidComposeUiTest<SecurePreviewActivity> {
                            waitUntil(timeoutMillis = 85_000) {
                                onAllNodesWithText("11 pumps · 12 feeds · 12 bags").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() &&
                                    onAllNodesWithText("Both devices reconciled at the last check.").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                            }
                        }
                    } finally {
                        SecurePreviewActivity.instrumentationLanEnabled = false
                        SecurePreviewActivity.instrumentationRelaySlot = null
                    }
                    assertEquals(0, a.pendingCount(a.activeRelationship()))
                    openSecureLab(context, bSlot).use { b ->
                        assertEquals(a.groups().map { it.digest }, b.groups().map { it.digest })
                    }
                }
            }
        }
    }

    @Test fun encryptedRoomTransferRetriesExactBytesAfterReplyLossAndReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun slot() = UUID.randomUUID().toString().replace("-", "").take(12)
        val slotA = slot()
        val slotB = slot()
        var a = openSecureLab(context, slotA)
        var b = openSecureLab(context, slotB)
        try {
            assertNotEquals(a.fingerprint(), b.fingerprint())
            val invitationText = a.invitation()
            val tampered = invitationText.toCharArray().also { chars ->
                val i = chars.lastIndex - 8
                chars[i] = if (chars[i] == 'A') 'B' else 'A'
            }.concatToString()
            val scannedTampered = decodePairingQr(tampered)
            assertEquals(tampered, scannedTampered)
            assertTrue(runCatching { b.inspect(scannedTampered) }.isFailure)
            val card = PairingCard(invitationText, "pumping-preview-0123456789abcdef",
                listOf("192.0.2.10", "2001:db8::1"), 38493)
            val scannedCard = PairingCard.decode(decodePairingQr(card.encode()))
            assertEquals(card, scannedCard)
            assertTrue(runCatching { PairingCard.decode(card.copy(addresses = listOf("example.org")).encode()) }.isFailure)
            val invitation = b.inspect(scannedCard.artifact)
            assertEquals(a.fingerprint(), invitation.peerIdentityId.toHex())
            val response = b.approvePhysicallyScanned(invitation)
            val originalFingerprint = a.fingerprint()
            a.close()
            b.close()
            a = openSecureLab(context, slotA)
            b = openSecureLab(context, slotB)
            assertEquals(originalFingerprint, a.fingerprint())
            val retry = b.approvePhysicallyScanned(b.inspect(decodePairingQr(invitationText)))
            assertEquals(response.response, retry.response)
            val responseCard = PairingCard(requireNotNull(retry.response), "", emptyList(), 0)
            assertEquals(responseCard, PairingCard.decode(responseCard.encode()))
            val scannedResponse = a.inspect(PairingCard.decode(decodePairingQr(responseCard.encode())).artifact)
            assertEquals(b.fingerprint(), scannedResponse.peerIdentityId.toHex())
            val relationship = a.approvePhysicallyScanned(scannedResponse).relationship
            assertEquals(response.relationship, relationship)
            b.rememberPeerRoute(relationship, scannedCard)
            a.seed()
            val operation = a.groups().single()
            var original: ByteArray? = null
            val lostReply = object : OpaqueRoute {
                override val kind = RouteKind.IP
                override suspend fun exchange(message: ByteArray): ByteArray {
                    original = message.copyOf()
                    assertEquals(us.voidpoint.arqs.e2ee.ReceiveOutcome.ACCEPTED, b.accept(message).outcome)
                    error("Simulated process interruption after acceptance")
                }
            }
            assertTrue(runCatching { a.send(relationship, operation, lostReply) }.isFailure)
            assertEquals(0, b.sessionCount())
            val identityA = a.fingerprint()
            val identityB = b.fingerprint()
            a.close()
            b.close()
            a = openSecureLab(context, slotA)
            b = openSecureLab(context, slotB)
            assertEquals(identityA, a.fingerprint())
            assertEquals(identityB, b.fingerprint())
            assertEquals(scannedCard.copy(artifact = "route"), b.peerRoute(relationship))
            b.recoverInbox()
            assertEquals(1, b.sessionCount())
            assertEquals(us.voidpoint.arqs.e2ee.ReceiveOutcome.DUPLICATE, b.accept(requireNotNull(original)).outcome)
            OpaqueSocketTransport().use { transport ->
                val loopback = InetAddress.getByName("127.0.0.1")
                transport.listen(loopback, 0) { wire ->
                    runBlocking { b.receive(wire) }
                }.use { listener ->
                    val route = transport.route(RouteKind.IP, "127.0.0.1", listener.port)
                    a.probe(relationship, route)
                    a.send(relationship, operation, object : OpaqueRoute by route {
                        override suspend fun exchange(message: ByteArray): ByteArray {
                            assertTrue(requireNotNull(original).contentEquals(message))
                            return route.exchange(message)
                        }
                    })
                }
            }
            assertEquals(1, b.sessionCount())
            assertEquals(0, b.groups().count { it.id != operation.id })
            a.seedFeedingAndStash()
            val loop = object : OpaqueRoute {
                override val kind = RouteKind.IP
                override suspend fun exchange(message: ByteArray) = b.receive(message)
            }
            for (group in a.outgoing().filter { it.id != operation.id }) {
                a.send(relationship, group, loop)
                a.send(relationship, group, loop)
            }
            assertEquals("1 pumps · 1 feeds · 1 bags", b.counts())
            a.editSyntheticSession()
            val edited = a.pending(relationship).single()
            val editWire = a.prepare(relationship, edited)
            val initialSubmission = a.submission("fixture-edit", editWire)
            assertTrue(runCatching {
                b.relayReceive(relationship, editWire) { error("Synthetic relay cannot queue the return receipt") }
            }.isFailure)
            assertEquals(edited.id, a.pending(relationship).single().id)
            a.close()
            b.close()
            a = openSecureLab(context, slotA)
            b = openSecureLab(context, slotB)
            val sameSubmission = a.submission("fixture-edit", a.prepare(relationship, edited))
            assertEquals(initialSubmission.first, sameSubmission.first)
            assertTrue(initialSubmission.second.contentEquals(sameSubmission.second))
            assertEquals(RelayDisposition.CONSUMED, b.relayReceive(relationship, editWire) { receipt ->
                assertEquals(RelayDisposition.CONSUMED, a.relayReceive(relationship, receipt) { error("Receipt must not generate a receipt") })
            })
            assertTrue(a.pending(relationship).isEmpty())
            a.deleteSyntheticSession()
            a.send(relationship, a.pending(relationship).single(), loop)
            assertEquals("0 pumps · 1 feeds · 1 bags", b.counts())

            // A later group may reach the inbox before its dependency by a different transport.
            a.seed()
            a.editSyntheticSession()
            val (created, amended) = a.pending(relationship)
            b.accept(a.prepare(relationship, amended))
            b.close()
            b = openSecureLab(context, slotB)
            b.recoverInbox()
            assertEquals(0, b.sessionCount())
            a.send(relationship, created, loop)
            a.send(relationship, amended, loop)
            assertEquals("1 pumps · 1 feeds · 1 bags", b.counts())
            assertTrue(a.pending(relationship).isEmpty())

            // No scheduling call or prepared envelope precedes this replica closing.
            b.seed()
            b.close()
            b = openSecureLab(context, slotB)
            assertEquals(1, b.pendingCount(relationship))
            assertEquals(0, a.pendingCount(relationship))
            var exchanged = 0
            val receiptLost = object : OpaqueRoute by loop {
                override suspend fun exchange(message: ByteArray): ByteArray {
                    if (++exchanged == 2) error("Synthetic interruption before returning the pull receipt")
                    return loop.exchange(message)
                }
            }
            assertTrue(runCatching { a.reconcileDirect(relationship, receiptLost) }.isFailure)
            assertEquals(1, b.pendingCount(relationship))
            assertEquals(2, a.sessionCount())
            assertEquals(app.pumping.sync.preview.FreshnessCheck.RECEIVED, a.reconcileDirect(relationship, loop))
            assertEquals(0, b.pendingCount(relationship))
            assertEquals(2, a.sessionCount())
            assertEquals(app.pumping.sync.preview.FreshnessCheck.VERIFIED, a.reconcileDirect(relationship, loop))
            assertTrue(a.lastReconciliation.value != null)
        } finally {
            a.close()
            b.close()
        }
    }

    private fun decodePairingQr(artifact: String): String {
        val bitmap = pairingQr(artifact)
        return try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)),
                mapOf(DecodeHintType.TRY_HARDER to true)).text
        } finally {
            bitmap.recycle()
        }
    }

}
