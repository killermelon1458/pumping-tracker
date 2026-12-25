package app.pumping

import app.pumping.data.*
import app.pumping.domain.*
import app.pumping.sync.*
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Followup 22 CP1: the rules of a Merge import while paired, for both importers, and journals written by earlier versions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = PumpingApp::class)
class PairedImportRulesTest {
    private val stores = PairedStores()
    @After fun close() = stores.close()

    private val day = 86_400_000L
    private fun pump(id: String, d: Int, notes: String = "", volume: Long = 100_000) =
        Session(id, d * day, d * day + 1_200_000, 1200, volume, notes = notes, created = 1, updated = 1)
    private fun milk(id: String, d: Int, ml: Long) = Feeding(id, d * day + 7_200_000, null, ml * 1000, FeedingSource.BREAST_MILK, ml * 1000, null, null, created = 1, updated = 1)
    private suspend fun import(r: Repository, text: String, restore: Boolean = false) = stores.backup(r).import(text, sharedConfirmed = true, restoreDeleted = restore)
    private suspend fun export(r: Repository) = stores.backup(r).export()
    private suspend fun phone(text: String? = null) = stores.store().also { r -> text?.let { stores.backup(r).import(it) } }
    private suspend fun paired(text: String): Pair<Repository, Repository> { val a = phone(text); val b = phone(); stores.merge(a, b); return a to b }
    private suspend fun same(a: Repository, b: Repository) {
        stores.exchange(a, b)
        assertEquals(records(a), records(b))
        assertEquals(reviews(a).map { it.id }.toSet(), reviews(b).map { it.id }.toSet())
        for (r in listOf(a, b)) assertFalse("nothing is held", r.db.syncDao().hasUnappliedGroups(r.sync.localState().dataset))
    }
    private suspend fun choose(r: Repository, c: SyncConflict, backup: Boolean) = r.sync.selectVersion(c.id, "${c.id}:${if (backup) "accept-backup" else "retain-current"}")

    @Test fun theSameFileOnBothDevicesAndAgain() = runBlocking {
        val other = phone(); other.saveSession(pump("x", 1), listOf(Allocation(50_000, "Fridge", 4))); other.saveFeeding(milk("f", 1, 20))
        val text = export(other)
        val (a, b) = paired(export(phone().also { it.saveSession(pump("own", 9)) }))
        import(a, text); import(b, text) // before they synchronize
        same(a, b)
        assertTrue(reviews(a).isEmpty())
        val before = records(a)
        import(a, text); import(b, text); same(a, b)
        assertEquals(before, records(a)); assertTrue(reviews(a).isEmpty())
        assertEquals(1, a.dao.allBags().size)
    }

    @Test fun deletedRecordsStayDeletedAndNewRecordsKeepWorkingWithoutThem() = runBlocking {
        val other = phone()
        other.saveSession(pump("gone", 1), listOf(Allocation(50_000, "Fridge", 4)))
        other.saveFormula(FormulaProfile("formula", "Formula", created = 1, updated = 1))
        val shared = export(other)
        // Only in the second backup: a feed with the formula and a bag from the pump.
        other.saveFeeding(Feeding("new-feed", 2 * day, null, 60_000, FeedingSource.FORMULA, null, 60_000, "formula", created = 1, updated = 1))
        other.saveSession(pump("gone", 1), listOf(Allocation(30_000, "Freezer", 180)))
        val later = export(other)
        val (a, b) = paired(shared)
        val kept = a.dao.allBags().single()
        a.deleteSession("gone", deleteLinkedBags = false); a.deleteFormula("formula")
        same(a, b)
        val before = records(a)
        import(a, later); same(a, b)
        assertNull(a.dao.session("gone")); assertTrue(a.feeding.allFormulas().isEmpty())
        assertEquals("records here are unchanged", before, records(a).filterKeys { it in before })
        assertNull(a.feeding.feeding("new-feed")!!.formulaProfileId)
        assertEquals(listOf(null, null), a.dao.allBags().map { it.sourceSession })
        assertTrue(reviews(a).isEmpty())
        // Restoring is a separate, explicit approval, and can still be refused.
        import(a, later, restore = true); same(a, b)
        val restore = reviews(b).single()
        assertNull(b.dao.session("gone"))
        choose(b, restore, true); same(a, b)
        assertNotNull(a.dao.session("gone")); assertNotNull(a.feeding.allFormulas().single())
        assertEquals("formula", a.feeding.feeding("new-feed")!!.formulaProfileId)
        assertTrue(a.dao.allBags().all { it.sourceSession == "gone" })
        assertEquals(kept.id, a.dao.allBags().single { it.id == kept.id }.id)
    }

    @Test fun editedIntervalsStayUntilDecided() = runBlocking {
        fun routine(vararg s: Long) = s.mapIndexed { i, v -> SessionPhase("ph$i", "power", i, if (i % 2 == 0) PhaseKind.PUMP else PhaseKind.REST, v) }
        val old = routine(600, 300, 300)
        val record = Session("power", day, day + 1_200_000, 900, 90_000, powerStatus = PowerPumpStatus.POWER, created = 1, updated = 1)
        val first = phone(); first.saveSession(record, phases = old); first.saveSession(pump("other", 5))
        val text = export(first)
        // The same intervals in another order, then a different list with new identities.
        for (now in listOf(listOf(old[2].copy(position = 0), old[1], old[0].copy(position = 2)),
            listOf(SessionPhase("n0", "power", 0, PhaseKind.PUMP, 900), SessionPhase("n1", "power", 1, PhaseKind.REST, 300)))) for (backup in listOf(false, true)) {
            val (a, b) = paired(text)
            a.saveSession(record, phases = now); same(a, b)
            import(a, text); same(a, b)
            assertEquals(now, a.dao.phases("power"))
            assertEquals("the pump is named", setOf("sessions/power"), a.readReviews().reviews.single().subjects.map { "${it.substringBefore('/')}/${recordId(it)}" }.toSet())
            choose(b, reviews(b).single(), backup); same(a, b)
            assertEquals(if (backup) old else now, a.dao.phases("power"))
            assertNotNull(a.dao.session("other"))
        }
    }

    @Test fun returnedStockAndMergedDuplicatesAreNotReopened() = runBlocking {
        val first = phone()
        first.saveSession(pump("one", 1), listOf(Allocation(80_000, "Fridge", 4)))
        val bag = first.dao.allBags().single()
        first.saveFeeding(milk("feed", 1, 30), listOf(FeedingWithdrawalRequest("use", bag.id, 30_000)))
        first.saveSession(pump("one-again", 1), emptyList())
        val text = export(first)
        val (a, b) = paired(text)
        a.reverseFeedingWithdrawal("use", confirmed = true)
        a.mergeDuplicateSessions(reviews(a).single().id, "one-again")
        same(a, b)
        val before = records(a)
        import(b, text); same(a, b)
        assertEquals(before, records(b)); assertTrue(reviews(b).isEmpty())
        assertEquals(80_000L, b.dao.remaining(bag.id))
    }

    /** Neither device had the record, and each imported a different version of it before they synchronized. */
    @Test fun onlyTheCompetingRecordWaits() = runBlocking {
        val one = phone(); one.saveSession(pump("x", 1, "first")); (2..6).forEach { one.saveSession(pump("one$it", it)) }
        val two = phone(); two.saveSession(pump("x", 1, "second")); (12..16).forEach { two.saveSession(pump("two$it", it)) }
        val (a, b) = paired(export(phone().also { it.saveSession(pump("own", 30)) }))
        import(a, export(one)); import(b, export(two)); stores.exchange(a, b)
        for (r in listOf(a, b)) assertEquals(11, r.dao.allSessions().size)
        val c = reviews(a).single()
        a.sync.selectVersion(c.id, c.groups().last()); same(a, b)
        assertEquals(12, a.dao.allSessions().size)
    }

    @Test fun deletingOrKeepingARecordFromAPairingBaselineSettlesItsLinks() = runBlocking {
        val first = phone(); first.saveSession(pump("s", 1), listOf(Allocation(50_000, "Fridge", 4)))
        val text = export(first)
        for (delete in listOf(true, false)) {
            val a = phone(text); val b = phone(text)
            a.deleteSession("s", deleteLinkedBags = false)
            b.saveSession(pump("s", 1, "edited")); b.saveFeeding(milk("b-feed", 1, 10), listOf(FeedingWithdrawalRequest("w", b.dao.allBags().single().id, 10_000)))
            stores.merge(a, b)
            // The bag's version that belongs to the pump cannot be decided before the pump. That is refused, and nothing is stored.
            val bag = reviews(b).single { it.kind == "STRUCTURAL" }; val held = records(b)
            val answers = bag.groups().map { b.previewReview(bag.id, ReviewAction.Select(it)) }
            assertTrue((answers.single { it is ReviewPreview.Refused } as ReviewPreview.Refused).reason.contains("Decide that review first"))
            assertEquals(held, records(b))
            var steps = 0
            while (reviews(b).any { it.kind != "SEMANTIC" }) {
                assertTrue(steps++ < 6)
                val item = b.readReviews().reviews.filter { it.conflict.kind != "SEMANTIC" }.minBy { it.conflict.kind }
                b.sync.selectVersion(item.conflict.id, (item.versions.find { v -> v.rows.any { (t, r) -> t.startsWith("sessions/") && (r.value == null) == delete } } ?: item.versions.first()).group)
            }
            same(a, b)
            assertEquals(delete, a.dao.session("s") == null)
            assertEquals(delete, a.dao.isDeleted("session", "s"))
            assertNotNull(a.feeding.feeding("b-feed")); assertEquals(40_000L, a.dao.remaining(a.dao.allBags().single().id))
        }
    }

    @Test fun iphoneBackupsFollowTheSameRules() = runBlocking {
        val fixture = javaClass.classLoader!!.getResourceAsStream("legacy/synthetic_fixture.pumping")!!.bufferedReader().use { it.readText() }
        val (a, b) = paired(export(phone().also { it.saveSession(pump("own", 9)) }))
        suspend fun iphone(r: Repository) = LegacyBackup(r, stores.settings(r)).let { it.import(it.prepare(fixture, ZoneId.of("America/Chicago")), sharedConfirmed = true) }
        iphone(a); same(a, b)
        val edited = a.dao.allSessions().first { it.id != "own" }; val gone = a.dao.allSessions().last { it.id != "own" && it.id != edited.id }
        assertTrue(a.dao.allSessions().size > 2)
        a.saveSession(edited.copy(notes = "changed here")); a.deleteSession(gone.id, deleteLinkedBags = false); same(a, b)
        val before = records(a)
        iphone(b); same(a, b)
        assertEquals(before, records(a).filterKeys { it in before })
        assertNull(a.dao.session(gone.id))
        assertEquals(before.keys, records(a).keys)
        for (c in reviews(a).filter { it.kind == "STRUCTURAL" }) choose(a, c, true)
        same(a, b)
        assertEquals(edited.notes, b.dao.session(edited.id)!!.notes)
        assertEquals(before.keys, records(b).keys)
    }

    /** What every version up to 1.6.41 wrote: one group for the whole file, unaware of anything else. */
    private suspend fun earlierImport(r: Repository, text: String) {
        val rows = withParsedBackup(stores.settings(r)) { temp -> Backup(temp, stores.settings(r)).importRecords(text); SyncRows.snapshot(temp.db).values.toList() }
        val now = SyncRows.snapshot(r.db); val local = r.sync.localState(); val event = SyncImportEvent(newId(), "native", 7, "x", 1, true)
        val eventRow = SyncRow("sync_imports", SyncRows.key("sync_imports", event.id), stableJson(JSONObject().put("id", event.id).put("format", "native").put("version", 7).put("digest", "x").put("acceptedAt", 1).put("shared", 1)))
        val group = SyncGroup(event.id, local.dataset, "${local.replica}/${local.epoch}/import/${event.id}", 1, "{}",
            stableJson(JSONArray((rows.filter { now[it.token]?.value != it.value } + eventRow).map { it.json() })), "", "import", event.id)
        val digest = syncHash(stableJson(JSONObject().put("id", group.id).put("dataset", group.dataset).put("origin", group.origin).put("sequence", 1L).put("context", JSONObject())
            .put("payload", JSONArray(group.payload)).put("kind", "import").put("importEvent", event.id)))
        r.db.syncDao().group(group.copy(digest = digest)); r.sync.audit()
    }

    @Test fun recordsHiddenByAnEarlierVersionComeBackWithAnyChoice() = runBlocking {
        val other = phone(); for (d in 1..5) other.saveSession(pump("p$d", d)); val text = export(other)
        for (choice in 0..1) {
            val (a, b) = paired(export(phone().also { it.saveSession(pump("p1", 1)); it.saveSession(pump("own", 9)) }))
            a.saveSession(pump("p1", 1, "edited")); stores.exchange(a, b)
            earlierImport(a, text); stores.exchange(a, b)
            assertEquals("hidden as before", setOf("own"), b.dao.allSessions().map { it.id }.toSet())
            import(b, text); stores.exchange(a, b) // Importing again does not help while the review is open, and does no harm.
            val c = reviews(b).single(); b.sync.selectVersion(c.id, c.groups()[choice]); same(a, b)
            assertEquals(6, a.dao.allSessions().size)
        }
    }

    @Test fun recordsLostByAnEarlierResolutionComeBackByImportingAgain() = runBlocking {
        val other = phone(); for (d in 1..5) other.saveSession(pump("p$d", d)); val text = export(other)
        for (compact in listOf(false, true)) {
            val (a, b) = paired(export(phone().also { it.saveSession(pump("p1", 1)); it.saveSession(pump("own", 9)) }))
            a.saveSession(pump("p1", 1, "edited")); stores.exchange(a, b)
            earlierImport(a, text); stores.exchange(a, b)
            // The earlier resolution: every group of the review was set aside.
            val c = reviews(a).single()
            a.sync.change("resolution") { SyncRows.write(a.db, SyncRow("sessions", SyncRows.key("sessions", "p1"), stableJson(JSONObject(JSONArray(a.sync.groups().single { it.payload.contains("edited") }.payload).getJSONObject(0).getJSONObject("value").toString()))))
                a.db.syncDao().decision(SyncDecision(c.id, "selected", JSONArray(c.groups()).toString())) }
            same(a, b)
            assertEquals("lost by the earlier version", setOf("own", "p1"), a.dao.allSessions().map { it.id }.toSet())
            if (compact) { val cut = a.sync.checkpointCandidate(); a.sync.compact(cut.digest); b.sync.compact(cut.digest) }
            import(a, text); stores.exchange(a, b)
            assertEquals(6, b.dao.allSessions().size)
            assertEquals("edited", b.dao.session("p1")!!.notes)
            choose(b, reviews(b).single(), false); same(a, b)
        }
    }

    @Test fun decisionsInABackupDoNotSetAsideRecordsHere() = runBlocking {
        val (a, b) = paired(export(phone().also { it.saveSession(pump("x", 1)) }))
        a.saveSession(pump("x", 1, "A")); b.saveSession(pump("x", 1, "B")); stores.exchange(a, b)
        val open = export(a)
        val c = reviews(a).single(); a.sync.selectVersion(c.id, c.groups()[0]); same(a, b)
        val decided = export(a); val now = records(a)
        import(a, decided); import(b, open); same(a, b)
        assertEquals(now, records(a)); assertTrue(reviews(a).none { it.id == c.id })
    }

    /** Every group must fit one secure message (128 KiB), however large the backup. */
    @Test fun aLargeBackupTravelsInSmallGroups() = runBlocking {
        val other = phone()
        other.mutate { for (d in 1..400) other.saveSession(pump("s$d", d, "note ".repeat(20))) }
        val (a, b) = paired(export(phone().also { it.saveSession(pump("own", 900)) }))
        val started = System.nanoTime(); import(a, export(other))
        val written = a.sync.groups().filter { "/import/" in it.origin }
        assertTrue(written.all { it.payload.length < 100_000 })
        val imported = System.nanoTime()
        written.forEach { b.sync.receive(it) }
        println("PAIRED-SIZE groups=${written.size} import=${(imported - started) / 1_000_000}ms receive=${(System.nanoTime() - imported) / 1_000_000}ms")
        assertEquals(401, b.dao.allSessions().size)
    }

    /** Followup 22 CP2: refusals and failures are different answers; cancellation is neither; diagnostics get no content. */
    @Test fun aFailedChoiceStoresNothingAndIsReported() = runBlocking {
        val events = mutableListOf<app.pumping.observability.ObservationEvent>()
        val store = stores.store(); val a = Repository(store.db, observe = { events += it }); val b = phone()
        a.saveSession(pump("x", 1)); stores.merge(a, b)
        a.saveSession(pump("x", 1, "A")); b.saveSession(pump("x", 1, "B")); stores.exchange(a, b)
        val c = reviews(a).single(); val choice = ReviewAction.Select(c.groups()[0])
        val shown = (a.previewReview(c.id, choice) as ReviewPreview.Ready).outcome
        val sql = a.db.openHelper.writableDatabase; val before = records(a); val journal = a.sync.groups()
        sql.execSQL("CREATE TRIGGER fail BEFORE INSERT ON sync_decisions BEGIN SELECT RAISE(ABORT,'x A'); END")
        events.clear()
        assertTrue(a.previewReview(c.id, choice) is ReviewPreview.Failed)
        assertTrue(runCatching { a.resolveReview(c.id, choice, shown) }.exceptionOrNull() is ReviewFailed)
        assertEquals(2, events.size); assertTrue(events.all { it.operation == app.pumping.observability.Observation.ACTION_ERROR && "x A" !in it.toString() })
        assertEquals(before, records(a)); assertEquals(journal, a.sync.groups()); assertEquals(c.id, reviews(a).single().id)
        sql.execSQL("DROP TRIGGER fail")
        val job = kotlinx.coroutines.Job().apply { cancel() }
        assertTrue(runCatching { kotlinx.coroutines.withContext(job) { a.previewReview(c.id, choice) } }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        a.resolveReview(c.id, choice, shown); same(a, b)
        assertEquals(1, a.dao.allSessions().size); assertTrue(reviews(b).isEmpty())
    }
}
