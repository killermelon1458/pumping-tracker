package app.pumping

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pumping.data.*
import app.pumping.sync.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * PT-0045: whatever review is open when the app exports a backup, the app can import that backup again, in every
 * supported mode, with the same records and the review still open. Files that are really inconsistent stay rejected.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class BackupReviewRecoveryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val settings by lazy { SettingsStore(context) }
    private val opened = mutableListOf<PumpDatabase>()
    private val names = mutableListOf<String>()

    private fun store(): Repository {
        val name = "backup-review-${UUID.randomUUID()}.db"
        names += name
        return Repository(Room.databaseBuilder(context, PumpDatabase::class.java, name).allowMainThreadQueries().build().also { opened += it })
    }

    @After fun close() {
        opened.forEach { it.close() }
        names.forEach { context.deleteDatabase(it) }
    }

    private suspend fun pair(a: Repository, b: Repository) {
        val dataset = a.sync.localState().dataset
        a.sync.adoptDataset(dataset)
        b.sync.adoptDataset(dataset)
    }

    private suspend fun exchange(a: Repository, b: Repository) = repeat(2) {
        a.sync.groups().reversed().forEach { b.sync.receive(it) }
        b.sync.groups().reversed().forEach { a.sync.receive(it) }
    }

    private fun pump(id: String = "pump", start: Long = 1_000_000, notes: String = "") =
        Session(id, start, start + 1_200_000, 1200, 100_000, notes = notes, created = start, updated = start)

    private fun feed(id: String, start: Long = 5_000_000) =
        Feeding(id, start, start + 600_000, 60_000, FeedingSource.BREAST_MILK, 60_000, created = start, updated = start)

    private suspend fun reviews(repo: Repository) = repo.db.syncDao().allConflicts()
    private suspend fun export(repo: Repository) = Backup(repo, settings).export()

    /** Two linked replicas with a common pump, then [edit] offline on both. */
    private suspend fun diverge(prepare: suspend (Repository) -> Unit = { it.saveSession(pump()) },
                                edit: suspend (Repository, Repository) -> Unit): Repository {
        val a = store()
        val b = store()
        pair(a, b)
        prepare(a)
        exchange(a, b)
        edit(a, b)
        exchange(a, b)
        return a
    }

    private suspend fun allocation() = diverge { a, b ->
        a.saveSession(pump(), listOf(Allocation(75_000, "Fridge", 4)))
        b.saveSession(pump(), listOf(Allocation(60_000, "Freezer", 180)))
    }

    /** Every kind of review the engine produces, each with its expected kind and summary. */
    private val states: Map<String, Pair<String, suspend () -> Repository>> = linkedMapOf(
        "record edits" to ("STRUCTURAL Competing changes need review" to suspend {
            diverge { a, b -> a.saveSession(pump(notes = "a")); b.saveSession(pump(notes = "b")) }
        }),
        "edit and deletion" to ("DELETE_EDIT Competing changes need review" to suspend {
            diverge { a, b -> a.saveSession(pump(notes = "a")); b.deleteSession("pump") }
        }),
        "power routine" to ("STRUCTURAL Competing power-pump routines" to suspend {
            fun phases(vararg seconds: Long) = seconds.mapIndexed { i, s ->
                SessionPhase("phase-$i", "pump", i, if (i % 2 == 0) PhaseKind.PUMP else PhaseKind.REST, s)
            }
            val power = pump().copy(powerStatus = PowerPumpStatus.POWER, activeSeconds = 900)
            diverge({ it.saveSession(power, phases = phases(600, 300, 300)) }) { a, b ->
                a.saveSession(power, phases = phases(300, 300, 600))
                b.saveSession(power.copy(activeSeconds = 600), phases = phases(300, 600, 300))
            }
        }),
        "competing resolutions" to ("RESOLUTION Competing changes need review" to suspend {
            val a = store(); val b = store()
            pair(a, b); a.saveSession(pump()); exchange(a, b)
            a.saveSession(pump(notes = "a")); b.saveSession(pump(notes = "b")); exchange(a, b)
            val review = reviews(a).single()
            val groups = JSONObject(review.data).getJSONArray("groups")
            a.sync.selectVersion(review.id, groups.getString(0))
            b.sync.selectVersion(review.id, groups.getString(1))
            exchange(a, b); a
        }),
        "duplicate pumps" to ("SEMANTIC Possible duplicate pumps · Pump times overlap" to suspend {
            diverge { a, b -> a.saveSession(pump("pump-a", 9_000_000)); b.saveSession(pump("pump-b", 9_030_000)) }
        }),
        "duplicate feeds" to ("SEMANTIC Possible duplicate feeds · Feeding times overlap" to suspend {
            diverge { a, b -> a.saveFeeding(feed("feed-a")); b.saveFeeding(feed("feed-b")) }
        }),
        "duplicate withdrawals" to ("SEMANTIC Possible duplicate Stash withdrawals" to suspend {
            diverge({ it.addBag(Allocation(90_000, "Fridge", 4), 1_000_000) }) { a, b ->
                val bag = a.dao.allBags().single().id
                a.useBag(bag, 20_000, "Donation", 3_000_000, ""); b.useBag(bag, 20_000, "Donation", 3_010_000, "")
            }
        }),
        "shared bag label" to ("SEMANTIC Bags share a numerical label" to suspend {
            diverge { a, b -> a.addBag(Allocation(90_000, "Fridge", 4), 1_000_000); b.addBag(Allocation(50_000, "Freezer", 180), 9_000_000) }
        }),
        "duplicate bags" to ("SEMANTIC Bags share a numerical label · Possible duplicate bags" to suspend {
            diverge { a, b -> a.addBag(Allocation(90_000, "Fridge", 4), 1_000_000); b.addBag(Allocation(90_000, "Fridge", 4), 1_000_500) }
        }),
        "overdrawn bag" to ("INVENTORY Bag #1 inventory needs reconciliation" to suspend {
            diverge({ it.addBag(Allocation(90_000, "Fridge", 4), 1_000_000) }) { a, b ->
                val bag = a.dao.allBags().single().id
                a.useBag(bag, 60_000, "Donation", 3_000_000, ""); b.useBag(bag, 50_000, "Other", 4_000_000, "")
            }
        }),
        "bags exceed output" to ("ALLOCATION Linked bags exceed measured pump output" to suspend { allocation() }),
        "backup versions" to ("STRUCTURAL Backup versions need review" to suspend {
            val a = store(); val b = store()
            pair(a, b); a.saveSession(pump()); val old = export(a)
            a.saveSession(pump(notes = "newer")); exchange(a, b); a.sync.compact(a.sync.checkpointCandidate().digest)
            Backup(a, settings).import(old, sharedConfirmed = true); a
        }),
        "backup restores deleted" to ("DELETE_EDIT Backup restoration needs review" to suspend {
            val a = store(); val b = store()
            pair(a, b); a.saveSession(pump()); val old = export(a)
            a.deleteSession("pump"); exchange(a, b)
            Backup(a, settings).import(old, sharedConfirmed = true, restoreDeleted = true); a
        }),
    )

    private val unrelated: suspend () -> String = { export(store().also { it.saveSession(pump("unrelated", 90_000_000)) }) }

    /** Each supported way to import the file. Returns the store that received it. */
    private val modes: Map<String, suspend (Repository, String) -> Repository> = linkedMapOf(
        "Replace, new install" to { _, text ->
            store().also { Backup(it, settings).import(text, replace = true, replaceConfirmed = true) }
        },
        "Replace, same device" to { source, text ->
            source.also { Backup(it, settings).import(text, replace = true, replaceConfirmed = true, sharedConfirmed = true, separateDataset = true) }
        },
        "Merge, new install" to { _, text -> store().also { Backup(it, settings).import(text) } },
        "Merge, same device" to { source, text -> source.also { Backup(it, settings).import(text, sharedConfirmed = true) } },
        "Merge twice" to { _, text -> store().also { r -> repeat(2) { Backup(r, settings).import(text) } } },
        "Merge into a linked history" to { _, text ->
            store().also { r -> pair(r, store()); Backup(r, settings).import(text, sharedConfirmed = true) }
        },
        "Merge an unrelated file afterwards" to { _, text ->
            store().also { Backup(it, settings).import(text); Backup(it, settings).import(unrelated()) }
        },
        "Re-export, then Replace" to { _, text ->
            val first = store().also { Backup(it, settings).import(text, replace = true, replaceConfirmed = true) }
            store().also { Backup(it, settings).import(export(first), replace = true, replaceConfirmed = true) }
        },
    )

    private suspend fun records(repo: Repository) = listOf(
        repo.dao.allSessions().filterNot { it.id == "unrelated" }, repo.dao.allPhases(), repo.dao.allBags(), repo.dao.allMovements(),
        repo.feeding.allFeedings(), repo.feeding.allWithdrawals(), repo.dao.deletions()).map { it.toSet() }

    private suspend fun held(repo: Repository) = repo.dao.allBags().filter { repo.db.syncDao().held(it.id) }.map { it.id }.toSet()

    @Test fun everyOpenReviewSurvivesEveryImportMode() = runBlocking {
        val failures = mutableListOf<String>()
        for ((name, state) in states) for ((mode, import) in modes) {
            val source = state.second()
            val open = reviews(source).associate { it.id to "${it.kind} ${it.summary}" }
            assertTrue("$name: $open", state.first in open.values)
            val before = records(source)
            val heldBefore = held(source)
            val text = export(source)
            runCatching {
                val target = import(source, text)
                assertEquals("records", before, records(target))
                assertEquals("reviews", open, reviews(target).associate { it.id to "${it.kind} ${it.summary}" })
                assertTrue("held bags", held(target).containsAll(heldBefore))
            }.onFailure { failures += "$name | $mode | ${it.message?.take(160)}" }
        }
        assertEquals(failures.joinToString("\n"), 0, failures.size)
    }

    /** The same device can still take in another file while its own review is open. */
    @Test fun unrelatedBackupMergesWhileAReviewIsOpen() = runBlocking {
        val failures = mutableListOf<String>()
        for ((name, state) in states) {
            val source = state.second()
            val open = reviews(source).map { it.id }.toSet()
            runCatching {
                Backup(source, settings).import(unrelated(), sharedConfirmed = true)
                assertNotNull(source.dao.session("unrelated"))
                assertEquals(open, reviews(source).map { it.id }.toSet())
            }.onFailure { failures += "$name | ${it.message?.take(160)}" }
        }
        assertEquals(failures.joinToString("\n"), 0, failures.size)
    }

    /** After unpairing, open reviews exist only as live reviews, not as restored ones. */
    @Test fun unrelatedBackupMergesAfterUnpairing() = runBlocking {
        for (name in listOf("overdrawn bag", "bags exceed output")) {
            val source = states.getValue(name).second()
            source.sync.separateDataset()
            val open = reviews(source).map { it.kind }
            assertTrue(name, open.isNotEmpty())
            val held = held(source)
            Backup(source, settings).import(unrelated())
            assertNotNull(source.dao.session("unrelated"))
            assertEquals(name, open, reviews(source).map { it.kind })
            assertEquals(name, held, held(source))
        }
    }

    /** The safety backup saved before Replace brings the reviewed records back. */
    @Test fun safetyBackupRestoresAfterReplace() = runBlocking {
        val device = allocation()
        val before = records(device)
        val review = reviews(device).single { it.kind == "ALLOCATION" }.id
        val safety = export(device)
        Backup(device, settings).import(unrelated(), replace = true, replaceConfirmed = true, sharedConfirmed = true, separateDataset = true)
        assertEquals(listOf("unrelated"), device.dao.allSessions().map { it.id })
        Backup(device, settings).import(safety, replace = true, replaceConfirmed = true)
        assertEquals(before, records(device))
        assertTrue(reviews(device).any { it.id == review })
    }

    /** Correcting the pump from the restored review clears it, and the corrected state is importable too. */
    @Test fun restoredAllocationReviewCanBeResolved() = runBlocking {
        val target = store().also { Backup(it, settings).import(export(allocation()), replace = true, replaceConfirmed = true) }
        val review = reviews(target).single { it.kind == "ALLOCATION" }
        assertTrue(runCatching { target.sync.keepBoth(review.id) }.isFailure)
        target.sync.resolveEditing(review.id) { target.saveSession(pump().copy(volume = 140_000)) }
        assertTrue(reviews(target).none { it.kind == "ALLOCATION" })
        val again = store().also { Backup(it, settings).import(export(target), replace = true, replaceConfirmed = true) }
        assertEquals(records(target), records(again))
        assertTrue(reviews(again).none { it.kind == "ALLOCATION" })
    }

    /** Only the reviewed state is accepted. A rejected file leaves the existing store, and its reviews, unchanged. */
    @Test fun inconsistentFilesAreStillRejected() = runBlocking {
        val source = allocation()
        val text = export(source)
        val review = reviews(source).single { it.kind == "ALLOCATION" }.id
        fun edited(change: (JSONObject) -> Unit) = JSONObject(text).also(change).toString()
        fun JSONObject.rows(key: String) = getJSONArray(key).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        fun JSONObject.withoutReviews(match: (String) -> Boolean) =
            put("sync_business", JSONArray(rows("sync_business").filterNot { it.getString("table") == "sync_reviews" && match(it.toString()) }))
        val files = mapOf(
            "no review" to edited { it.withoutReviews { true } },
            "only the other review" to edited { it.withoutReviews { row -> "ALLOCATION" in row } },
            "smaller pump" to edited { it.rows("sessions").single().put("volume", 90_000) },
            "larger bag" to edited { j ->
                val bag = j.rows("bags").first().put("initial", 80_000)
                j.rows("movements").single { it.getString("bagId") == bag.getString("id") }.put("delta", 80_000)
            },
            "another linked bag" to edited { j ->
                val bag = JSONObject(j.rows("bags").first().toString()).put("id", "extra").put("number", 9)
                j.getJSONArray("bags").put(bag)
                j.getJSONArray("movements").put(JSONObject(j.rows("movements").first().toString()).put("id", "extra-add").put("bagId", "extra"))
            },
            "stock differs from its bag" to edited { j -> j.rows("movements").first().put("delta", 1_000) },
            "decided review" to edited { j ->
                val row = SyncRow("sync_decisions", SyncRows.key("sync_decisions", review),
                    stableJson(JSONObject().put("id", review).put("action", "keep-both").put("suppressed", "[]")))
                j.getJSONArray("sync_business").put(row.json())
            },
        )
        val existing = allocation()
        existing.sync.separateDataset()
        val before = records(existing) to reviews(existing)
        for ((name, file) in files) for (replace in listOf(true, false)) for (target in listOf(existing, store())) {
            val failure = runCatching { Backup(target, settings).import(file, replace = replace, replaceConfirmed = replace) }.exceptionOrNull()
            assertNotNull("$name replace=$replace", failure)
            if (target !== existing) {
                assertEquals("$name replace=$replace",
                    if (name.startsWith("stock")) "Invalid addition ledger" else "Allocations exceed output", failure?.message)
                assertTrue(target.dao.allSessions().isEmpty() && target.dao.allBags().isEmpty())
            }
            assertEquals("$name replace=$replace", before, records(existing) to reviews(existing))
        }
        // The open review on this device does not vouch for a file that lost it.
        val stripped = JSONObject(export(existing)).withoutReviews { true }.toString()
        assertEquals("Allocations exceed output",
            runCatching { Backup(existing, settings).import(stripped, replace = true, replaceConfirmed = true) }.exceptionOrNull()?.message)
        assertEquals(before, records(existing) to reviews(existing))
    }
}
