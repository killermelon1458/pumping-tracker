package app.pumping

import androidx.test.core.app.ActivityScenario
import android.view.WindowManager
import android.app.job.JobScheduler
import android.net.TrafficStats
import android.os.Process
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import app.pumping.data.Allocation
import app.pumping.data.Feeding
import app.pumping.data.FeedingWithdrawalRequest
import app.pumping.data.Session
import app.pumping.data.feeding
import app.pumping.data.saveFeeding
import app.pumping.sync.TrackingSyncStatusStore
import app.pumping.sync.preview.ConnectionCheck
import app.pumping.sync.preview.TrackingSyncRuntime
import app.pumping.sync.preview.JoinChoice
import app.pumping.sync.syncHash
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Runs only on dedicated test installations. USB transfers public pairing artifacts and fixture metadata. */
class TrackingInterfaceDeviceTest {
    @Test fun exchange() = runBlocking<Unit> {
        assumeTrue(BuildConfig.TRACKING_SYNC)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val action = arguments.getString("trackingAction")
        assumeTrue(action != null && instrumentation is TrackingQualificationRunner)
        val slot = requireNotNull(arguments.getString("trackingSlot")).also { require(it.matches(Regex("[a-f0-9]{12}"))) }
        val app = instrumentation.targetContext.applicationContext as PumpingApp
        val folder = File(app.filesDir, "tracking-interface-fixtures/$slot").apply { mkdirs() }
        fun output(name: String, value: String) {
            File(folder, "$name.tmp").apply { writeText(value) }.also { check(it.renameTo(File(folder, name))) }
        }
        fun input(name: String) = File(folder, name).readText().trim()
        val mode = requireNotNull(arguments.getString("trackingMode"))
        require(mode in setOf("ip", "relay", "both"))
        val runtime = withContext(Dispatchers.Main) { TrackingSyncRuntime.get(app) }

        fun uidTraffic() = TrafficStats.getUidTxBytes(Process.myUid()) to TrafficStats.getUidRxBytes(Process.myUid())
        suspend fun confirmQuiet(phase: String) {
            assertFalse(runtime.options.value.enabled)
            val start = uidTraffic()
            assertTrue("The platform must support app UID counters", start.first >= 0 && start.second >= 0)
            runtime.requestNow()
            assertFalse(runtime.background())
            delay(25_000)
            val jobs = app.getSystemService(JobScheduler::class.java).allPendingJobs.map { it.id }
            assertTrue(jobs.none { it == 14027 || it == 14028 })
            assertEquals("App UID traffic changed in $phase", start, uidTraffic())
            output(phase, "tx=${start.first} rx=${start.second} trackingJobs=0")
        }

        if (action == "relay-off-restart") {
            assertFalse(runtime.options.value.enabled)
            assertTrue(app.repository.sync.localState().linked)
            assertTrue(runtime.hasRelayRoute())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                confirmQuiet("disabled-reopened")
                scenario.moveToState(Lifecycle.State.CREATED)
                confirmQuiet("disabled-background")
            }
            assertEquals(input("disabled-dataset"), app.repository.sync.localState().dataset)
            return@runBlocking
        }

        suspend fun saveReplacementBackup(stamp: String, expectedId: String) {
            runtime.approveMerge(stamp, JoinChoice.REPLACE) { backup ->
                val saved = File(folder, "recovery.json")
                saved.writeBytes(backup)
                assertTrue(saved.readBytes().contentEquals(backup))
                assertTrue(saved.readText().contains("replace-local-only"))
                assertTrue(saved.readText().contains(expectedId))
            }
        }

        if (action == "snapshot") {
            output("sessions", app.repository.dao.allSessions().joinToString("\n") { it.id })
            output("feedings", app.repository.feeding.allFeedings().joinToString("\n") { it.id })
            output("bags", app.repository.dao.allBags().joinToString("\n") { it.id })
            return@runBlocking
        }

        if (action == "conflict-edit") {
            val index = arguments.getString("trackingSide")!!.toInt()
            withContext(Dispatchers.Main) { runtime.configure(runtime.options.value.copy(paused = true)) }
            assertTrue(app.repository.sync.localState().linked)
            val shared = requireNotNull(app.repository.dao.session("replace-source-0"))
            app.repository.saveSession(shared.copy(notes = "Independent edit $index"))
            val at = 1_690_000_000_000L + index * 86_400_000L
            app.repository.saveSession(Session(id = "after-held-operation-$index", start = at,
                end = at + 60_000, activeSeconds = 60, volume = 37_123))
            return@runBlocking
        }

        if (action == "replace-seed") {
            assertTrue(app.repository.dao.allSessions().isEmpty())
            val rows = arguments.getString("trackingInitial")!!.toInt()
            app.repository.sync.change {
                repeat(rows) { index ->
                    val start = 1_500_000_000_000 + index * 86_400_000L
                    val id = if (rows == 1) "replace-local-only" else "replace-source-$index"
                    app.repository.saveSession(Session(id = id, start = start, end = start + 60_000,
                        activeSeconds = 60, volume = 30_000, notes = "Checkpoint fixture · ".repeat(6)))
                }
                if (rows > 1) {
                    val at = 1_550_000_000_000L
                    app.repository.addBag(Allocation(100_000, "Fridge", 4), at)
                    val bag = app.repository.dao.allBags().single()
                    app.repository.saveFeeding(Feeding(id = "replace-source-feeding", start = at, total = 20_000),
                        listOf(FeedingWithdrawalRequest(id = "replace-source-link", bagId = bag.id, amount = 40_000)))
                    output("bag", bag.id)
                    val deletion = Session(id = "replace-source-deleted", start = at, end = at + 60_000,
                        activeSeconds = 60, volume = 31_000)
                    app.repository.saveSession(deletion)
                    app.repository.deleteSession(deletion.id)
                }
            }
            return@runBlocking
        }

        if (action == "seed") {
            val start = arguments.getString("trackingStart")!!.toLong()
            repeat(8) { index ->
                val at = start + index * 86_400_000
                app.repository.saveSession(Session(start = at, end = at + 60_000, activeSeconds = 60, volume = 30_000))
            }
            app.repository.addBag(Allocation(100_000, "Fridge", 4), start)
            app.repository.saveFeeding(Feeding(start = start, total = 30_000),
                listOf(FeedingWithdrawalRequest(bagId = app.repository.dao.allBags().first { it.stored == start }.id, amount = 20_000)))
            return@runBlocking
        }

        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (android.os.Build.VERSION.SDK_INT >= 27) {
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                }
            }
            withContext(Dispatchers.Main) {
                val settings = runtime.options.value
                val configured = settings.copy(enabled = true, paused = false, ip = mode != "relay", remote = mode != "ip")
                if (configured != settings) runtime.configure(configured)
                withTimeout(15_000L) { runtime.fingerprint.filterNotNull().first() }
            }
            when (action) {
                "relay-disable-privacy" -> withContext(Dispatchers.Main) {
                    assertTrue(runtime.hasRelayRoute())
                    val dataset = app.repository.sync.localState().dataset
                    val at = 1_760_000_000_000L
                    coroutineScope {
                        val activity = async(start = CoroutineStart.UNDISPATCHED) {
                            withTimeout(80_000L) { TrackingSyncStatusStore.status.first { it.transferring } }
                        }
                        app.repository.saveSession(Session(id = "disabled-privacy-fixture", start = at,
                            end = at + 60_000, activeSeconds = 60, volume = 55_000))
                        withTimeout(80_000L) {
                            while (TrackingSyncStatusStore.status.value.let { it.pending != 1 || it.custody != 1 }) delay(250)
                        }
                        activity.await()
                    }
                    delay(2_000L)
                    repeat(20) {
                        assertFalse("Empty polls do not transfer records", TrackingSyncStatusStore.status.value.transferring)
                        delay(250)
                    }
                    assertTrue(app.getSystemService(JobScheduler::class.java).allPendingJobs.any { it.id == 14027 })
                    runtime.disable()
                    delay(2_000) // Let packets already in flight finish accounting before reading the quiet interval.
                    assertTrue(app.repository.sync.localState().linked)
                    assertTrue(runtime.hasRelayRoute())
                    output("disabled-dataset", dataset)
                    confirmQuiet("disabled-live")
                }
                "relay-reenable-privacy" -> withContext(Dispatchers.Main) {
                    assertTrue(runtime.hasRelayRoute())
                    assertEquals(input("disabled-dataset"), app.repository.sync.localState().dataset)
                    withTimeout(100_000L) {
                        while (true) {
                            val status = TrackingSyncStatusStore.status.value
                            assertFalse("A receipt for a previously uploaded operation does not transfer records", status.transferring)
                            if (status.paired && status.pending == 0 && app.repository.sync.localState().linked) break
                            delay(100)
                        }
                    }
                    assertTrue(app.repository.dao.session("disabled-privacy-fixture") != null)
                }
                "relay-privacy-receive" -> withContext(Dispatchers.Main) {
                    assertTrue(runtime.hasRelayRoute())
                    withTimeout(100_000L) {
                        while (app.repository.dao.session("disabled-privacy-fixture")?.volume != 55_000L) delay(250)
                    }
                    delay(12_000)
                }
                "late-enroll" -> withContext(Dispatchers.Main) {
                    assertTrue(runtime.options.value.ip && runtime.options.value.remote)
                    withTimeout(70_000L) { while (!runtime.hasRelayRoute()) delay(300) }
                }
                "combined-mutation", "combined-receive" -> withContext(Dispatchers.Main) {
                    assertTrue(runtime.options.value.ip && runtime.options.value.remote)
                    val date = 1_728_000_000_000L
                    if (action == "combined-mutation") {
                        app.repository.saveSession(Session(start = date, end = date + 60_000,
                            activeSeconds = 60, volume = 35_000))
                    }
                    withTimeout(110_000L) {
                        while (app.repository.dao.allSessions().size != 17 ||
                            TrackingSyncStatusStore.status.value.pending != 0) delay(400)
                    }
                    assertEquals(35_000L, app.repository.dao.allSessions().single { it.start == date }.volume)
                    delay(8_000L)
                }
                "connection" -> withContext(Dispatchers.Main) {
                    assertTrue(runtime.options.value.ip && runtime.hasRelayRoute())
                    runtime.testConnection(remote = false)
                    assertEquals("The paired device answered over IP.", runtime.checks.value[ConnectionCheck.IP_PEER])
                    runtime.testConnection(remote = true)
                    assertEquals("The paired device answered through the relay.", runtime.checks.value[ConnectionCheck.RELAY_PEER])
                    delay(5_000L)
                }
                "relay-select" -> {
                    assertFalse(runtime.options.value.ip)
                    assertTrue(runtime.options.value.remote)
                    assertTrue(runtime.hasRelayRoute())
                }
                "relay-deposit" -> withContext(Dispatchers.Main) {
                    assertFalse(runtime.options.value.ip)
                    assertTrue(runtime.hasRelayRoute())
                    val settings = runtime.options.value
                    runtime.configure(settings.copy(paused = true))
                    val sessions = app.repository.dao.allSessions().sortedBy { it.start }
                    app.repository.saveSession(sessions[1].copy(volume = 42_000))
                    app.repository.deleteSession(sessions.first().id)
                    val date = 1_735_000_000_000L
                    repeat(5) { index ->
                        val at = date + index * 57_600_000
                        app.repository.saveSession(Session(start = at, end = at + 60_000,
                            activeSeconds = 60, volume = 30_000))
                    }
                    assertEquals(0, TrackingSyncStatusStore.status.value.custody)
                    runtime.configure(settings)
                    withTimeout(110_000L) {
                        while (TrackingSyncStatusStore.status.value.let { it.pending != 7 || it.custody != 7 }) delay(400)
                    }
                }
                "relay-drain" -> withContext(Dispatchers.Main) {
                    val since = System.currentTimeMillis() - 3_000L
                    assertFalse(runtime.options.value.ip)
                    withTimeout(150_000L) {
                        while (app.repository.dao.allSessions().size != arguments.getString("trackingFinal")!!.toInt() ||
                            TrackingSyncStatusStore.status.value.let { it.pending != 0 || (it.mutualAt ?: 0) < since }) delay(400)
                    }
                    val sessions = app.repository.dao.allSessions()
                    assertFalse(sessions.any { it.start == 1_700_000_000_000L })
                    assertEquals(42_000L, sessions.single { it.start == 1_700_086_400_000L }.volume)
                    val groups = app.repository.sync.groups()
                    output("journal", syncHash(groups.sortedBy { it.id }.joinToString(":") { it.digest }))
                    // Give the peer another relay window to receive its comparison result.
                    delay(21_000L)
                }
                "invite" -> {
                    assertFalse(app.repository.sync.localState().linked)
                    assertFalse(TrackingSyncStatusStore.status.value.paired)
                    withContext(Dispatchers.Main) {
                        delay(1_500)
                        output("card", runtime.invitation())
                        output("fingerprint", requireNotNull(runtime.fingerprint.value))
                    }
                }
                "respond", "complete" -> withContext(Dispatchers.Main) {
                    val card = input("incoming")
                    assertEquals(input("compared"), runtime.inspect(card).peerIdentityId.toHex())
                    val response = runtime.approve(card)
                    if (action == "respond") {
                        output("card", requireNotNull(response))
                        output("fingerprint", requireNotNull(runtime.fingerprint.value))
                    } else assertEquals(null, response)
                    assertFalse(app.repository.sync.localState().linked)
                }
                "conflict-drain" -> withContext(Dispatchers.Main) {
                    assertFalse(runtime.options.value.ip)
                    assertTrue(runtime.hasRelayRoute())
                    withTimeout(130_000L) {
                        while (app.repository.dao.session("after-held-operation-0") == null ||
                            app.repository.dao.session("after-held-operation-1") == null ||
                            app.repository.db.syncDao().allConflicts().none { it.kind == "STRUCTURAL" } ||
                            TrackingSyncStatusStore.status.value.pending != 0) delay(400)
                    }
                    // Received in full and waiting for a decision (followup 22 C).
                    assertTrue(app.repository.sync.progress().complete)
                    assertTrue(app.repository.db.syncDao().hasUnappliedGroups(app.repository.sync.localState().dataset))
                    delay(12_000L)
                }
                "reset-identity" -> withContext(Dispatchers.Main) {
                    val before = app.repository.dao.allSessions().associateBy(Session::id)
                    val fingerprint = requireNotNull(runtime.fingerprint.value)
                    runtime.resetIdentity()
                    assertTrue(fingerprint != runtime.fingerprint.value)
                    assertFalse(runtime.options.value.enabled)
                    assertFalse(app.repository.sync.localState().linked)
                    assertEquals(before, app.repository.dao.allSessions().associateBy(Session::id))
                    if (mode != "ip") runtime.removeDedicatedTestRelay()
                }
                "replace-approve" -> withContext(Dispatchers.Main) {
                    val preview = withTimeout(75_000L) { runtime.preview.filterNotNull().first() }
                    assertFalse(app.repository.sync.localState().linked)
                    assertEquals("replace-local-only", app.repository.dao.allSessions().single().id)
                    saveReplacementBackup(preview.stamp, "replace-local-only")
                    output("replacement-approved", "backup-ready")
                }
                "replace-interrupt", "replace-interrupt-with-edit" -> withContext(Dispatchers.Main) {
                    assertTrue(File(folder, "recovery.json").isFile)
                    withTimeout(140_000L) {
                        while (true) {
                            val partial = withContext(Dispatchers.IO) {
                                val sql = app.repository.db.openHelper.writableDatabase
                                sql.query("SELECT count(*) FROM tracking_checkpoint_parts").use { row ->
                                    check(row.moveToFirst())
                                    row.getInt(0) > 0
                                }
                            }
                            if (partial) break
                            delay(125L)
                        }
                    }
                    assertFalse(app.repository.sync.localState().linked)
                    assertEquals("replace-local-only", app.repository.dao.allSessions().single().id)
                    if (action == "replace-interrupt-with-edit") {
                        val date = 1_820_000_000_000L
                        app.repository.saveSession(Session(id = "replace-added-after-approval", start = date,
                            end = date + 60_000L, activeSeconds = 60, volume = 31_000))
                    }
                }
                "replace-source", "replace-resume" -> withContext(Dispatchers.Main) {
                    val isSource = action == "replace-source"
                    if (isSource) {
                        val preview = withTimeout(100_000L) {
                            runtime.preview.filterNotNull().first { it.requestedReplacement }
                        }
                        assertFalse(preview.counts.comparisonAvailable)
                        runtime.approveMerge(preview.stamp, JoinChoice.SHARE)
                    } else {
                        val saved = File(folder, "recovery.json")
                        assertTrue(saved.readText().contains("replace-local-only"))
                        if (app.repository.dao.session("replace-added-after-approval") != null) {
                            assertFalse(saved.readText().contains("replace-added-after-approval"))
                            val preview = withTimeout(75_000L) {
                                runtime.preview.filterNotNull().first { it.choice == JoinChoice.REPLACE && !it.approved }
                            }
                            assertFalse(app.repository.sync.localState().linked)
                            saveReplacementBackup(preview.stamp, "replace-added-after-approval")
                        }
                    }
                    val expected = arguments.getString("trackingFinal")!!.toInt()
                    withTimeout(230_000L) {
                        while (true) {
                            val status = TrackingSyncStatusStore.status.value
                            val local = app.repository.sync.localState()
                            val sessions = app.repository.dao.allSessions()
                            val pages = withContext(Dispatchers.IO) {
                                app.repository.db.openHelper.writableDatabase.query("SELECT count(*) FROM tracking_checkpoint_parts")
                                    .use { cursor -> check(cursor.moveToFirst()); cursor.getInt(0) }
                            }
                            output("replacement-progress", "linked=${local.linked} sessions=${sessions.size} pending=${status.pending} mutual=${status.mutualAt != null} pages=$pages")
                            if (local.linked && sessions.size == expected && status.mutualAt != null && status.pending == 0) break
                            delay(400)
                        }
                    }
                    assertNullRecordRemoved(app)
                    val bag = app.repository.dao.allBags().single()
                    val link = app.repository.feeding.allWithdrawals().single()
                    assertEquals("replace-source-link", link.id)
                    assertEquals("replace-source-feeding", link.feedingId)
                    assertEquals(bag.id, link.bagId)
                    assertTrue(app.repository.dao.deletions().any { it.id == "replace-source-deleted" })
                    assertEquals(60_000L, app.repository.dao.remaining(bag.id))
                    val groups = app.repository.sync.groups()
                    assertEquals("checkpoint", groups.single().kind)
                    output("journal", syncHash(groups.single().digest))
                    delay(18_000L)
                }
                "name-and-progress" -> withContext(Dispatchers.Main) {
                    val since = arguments.getString("trackingSince")!!.toLong()
                    val expectedName = arguments.getString("trackingPeerName")!!
                    runtime.nameDevice(arguments.getString("trackingName")!!)
                    val start = arguments.getString("trackingStart")!!.toLong()
                    val marker = arguments.getString("trackingMarker")!!
                    app.repository.saveSession(Session(id = marker, start = start, end = start + 60_000,
                        activeSeconds = 60, volume = 64_137))
                    val incomingId = arguments.getString("trackingIncoming")!!
                    withTimeout(90_000L) {
                        while (app.repository.dao.session(incomingId)?.volume != 64_137L ||
                            runtime.pairedName.value != expectedName ||
                            TrackingSyncStatusStore.status.value.let { (it.lastSynced ?: 0) < since || it.pending != 0 }) {
                            delay(350)
                        }
                    }
                    // Leave a bounded window for the other peer's final progress comparison.
                    delay(15_000L)
                }
                "review" -> withContext(Dispatchers.Main) {
                    val expected = arguments.getString("trackingInitial")!!.toInt()
                    val preview = withTimeout(75_000L) { runtime.preview.filterNotNull().first() }
                    assertFalse(app.repository.sync.localState().linked)
                    assertEquals(expected, app.repository.dao.allSessions().size)
                    runtime.approveMerge(preview.stamp)
                    val final = arguments.getString("trackingFinal")!!.toInt()
                    val expectedFeeds = arguments.getString("trackingFeeds")?.toInt() ?: 2
                    val expectedBags = arguments.getString("trackingBags")?.toInt() ?: 2
                    withTimeout(170_000L) {
                        while (true) {
                            val status = TrackingSyncStatusStore.status.value
                            val sessions = app.repository.dao.allSessions().size
                            val feeds = app.repository.feeding.allFeedings().size
                            val bags = app.repository.dao.allBags().size
                            output("progress", "sessions=$sessions feeds=$feeds bags=$bags linked=${app.repository.sync.localState().linked} review=${status.awaitingApproval} pending=${status.pending} mutual=${status.mutualAt != null}")
                            if (sessions == final && feeds == expectedFeeds && bags == expectedBags && status.mutualAt != null && status.pending == 0) break
                            delay(400)
                        }
                    }
                    if (arguments.getString("trackingBags") == null) {
                        app.repository.dao.allBags().forEach { assertEquals(80_000L, app.repository.dao.remaining(it.id)) }
                    }
                    // Keep the sender and receiver visible through a complete final-check window.
                    delay(21_000L)
                    val groups = app.repository.sync.groups()
                    output("journal", syncHash(groups.sortedBy { it.id }.joinToString(":") { it.digest }))
                }
                "verify" -> {
                    assertTrue(app.repository.sync.localState().linked)
                    assertEquals(arguments.getString("trackingFinal")!!.toInt(), app.repository.dao.allSessions().size)
                    val groups = app.repository.sync.groups()
                    assertEquals(input("journal"), syncHash(groups.sortedBy { it.id }.joinToString(":") { it.digest }))
                }
                "unpair" -> withContext(Dispatchers.Main) {
                    val count = app.repository.dao.allSessions().size
                    runtime.unpair()
                    assertEquals(count, app.repository.dao.allSessions().size)
                    assertFalse(app.repository.sync.localState().linked)
                    if (mode != "ip") runtime.removeDedicatedTestRelay()
                }
                else -> error("Unknown fixture action")
            }
        } finally {
            scenario.close()
        }
    }
    private suspend fun assertNullRecordRemoved(app: PumpingApp) {
        assertFalse(app.repository.dao.allSessions().any { it.id == "replace-local-only" })
        assertFalse(app.repository.dao.deletions().any { it.id == "replace-local-only" })
        assertFalse(app.repository.dao.allSessions().any { it.id == "replace-source-deleted" })
    }

}
