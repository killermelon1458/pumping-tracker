package app.pumping

import app.pumping.data.*
import app.pumping.sync.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Two app versions taking turns on the same databases. Copy this file into a checkout of the other version and run the steps
 * with PUMPING_MIX (folder=phone pairs, for example /tmp/one=a,/tmp/two=b) and PUMPING_MIX_STEP. Skipped otherwise. Followup 24.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PumpingApp::class)
class MixedVersionStepTest {
    private val stores = PairedStores()
    @After fun close() = stores.close()
    private lateinit var folder: String
    private lateinit var phone: String
    private val day = 86_400_000L
    private fun pump(id: String, d: Int, notes: String = "") = Session(id, d * day, d * day + 1_200_000, 1200, 100_000, notes = notes, created = 1, updated = 1, pumpProfileId = "p")
    private fun feed(id: String, d: Int) = Feeding(id, d * day + 7_200_000, null, 60_000, FeedingSource.FORMULA, null, 60_000, "f", created = 1, updated = 1)

    private suspend fun send(r: Repository, dir: File) = File(dir, "from-$phone.json").writeText(JSONArray(r.sync.groups().filter { it.kind != "checkpoint" }.map { g ->
        JSONObject().put("id", g.id).put("dataset", g.dataset).put("origin", g.origin).put("sequence", g.sequence).put("context", g.context)
            .put("payload", g.payload).put("digest", g.digest).put("kind", g.kind).put("importEvent", g.importEvent ?: JSONObject.NULL) }).toString())
    private suspend fun take(r: Repository, dir: File) {
        val a = JSONArray(File(dir, "from-${if (phone == "a") "b" else "a"}.json").readText()); val own = r.sync.localState().replica
        for (i in 0 until a.length()) a.getJSONObject(i).let { j -> if (!j.getString("origin").startsWith(own)) r.sync.receive(SyncGroup(j.getString("id"), j.getString("dataset"), j.getString("origin"), j.getLong("sequence"),
            j.getString("context"), j.getString("payload"), j.getString("digest"), j.getString("kind"), if (j.isNull("importEvent")) null else j.getString("importEvent"))) }
    }
    private suspend fun report(r: Repository, dir: File, step: String) {
        val now = records(r)
        File(dir, "state-$phone.json").writeText(stableJson(JSONObject(now)))
        File(folder, "log.txt").appendText("$step ${dir.name} phone $phone: pumps ${r.dao.allSessions().size}, feeds ${r.feeding.allFeedings().size}, bags ${r.dao.allBags().size}, saved ${r.dao.allPumpProfiles().size}+${r.feeding.allFormulas().size}, reviews ${reviews(r).size}, decisions ${r.db.syncDao().decisions().size}\n")
    }

    @Test fun step() = runBlocking {
        val runs = System.getenv("PUMPING_MIX"); assumeTrue(runs != null)
        for (run in runs!!.split(',')) { folder = run.substringBefore('='); phone = run.substringAfter('='); turn() }
    }

    private suspend fun turn() {
        for (variant in listOf("a-decides", "b-decides", "update-first")) {
            val dir = File(folder, variant).apply { mkdirs() }; val r = stores.store(File(dir, "$phone.db"))
            r.sync.audit()
            when (val step = System.getenv("PUMPING_MIX_STEP")) {
                "start" -> {
                    r.savePumpProfile(PumpProfile("p", nickname = "Hand", notes = phone)); r.saveFormula(FormulaProfile("f", "Formula", notes = phone, created = 1, updated = if (phone == "a") 5 else 9))
                    for (d in 1..4) { val n = if (phone == "a") d else d + 10; r.saveSession(pump("$phone$d", n), listOf(Allocation(40_000, "Fridge", 4))); r.saveFeeding(feed("f$phone$d", n)) }
                    r.sync.adoptReviewedMerge("00000000-0000-4000-8000-000000000024", r.sync.joinManifest().stamp); send(r, dir); report(r, dir, step)
                }
                "take" -> { take(r, dir); send(r, dir); report(r, dir, step) }
                // Whatever this version shows can be used; then the phone of this variant decides.
                "use" -> {
                    take(r, dir)
                    r.dao.allSessions().filter { it.id.startsWith("a") || it.id.startsWith("b") }.minByOrNull { it.id }?.let { r.saveSession(it.copy(notes = "edited by $phone")) }
                    r.saveSession(pump("new-$phone", if (phone == "a") 30 else 40).let { if (r.dao.pumpProfile("p") == null) it.copy(pumpProfileId = null) else it }); send(r, dir); report(r, dir, step)
                }
                "decide" -> {
                    take(r, dir)
                    if (variant.startsWith(phone)) for (c in reviews(r).filter { it.kind != "SEMANTIC" }) r.sync.selectVersion(c.id, c.groups().sorted().first())
                    send(r, dir); report(r, dir, step)
                }
                // Both phones after everything arrived, whichever version runs it.
                "compare" -> { val states = listOf("a", "b").map { File(dir, "state-$it.json").readText() }
                    File(folder, "log.txt").appendText("compare ${dir.name}: ${if (states[0] == states[1]) "identical, ${JSONObject(states[0]).length()} records" else "DIFFERENT ${states.map { JSONObject(it).length() }}"}\n") }
                else -> fail("unknown step $step")
            }
        }
    }
}
