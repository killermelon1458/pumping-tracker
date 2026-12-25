package app.pumping.scenario

import app.pumping.data.*
import app.pumping.ui.ImportFlow
import app.pumping.ui.ImportStep
import kotlinx.coroutines.*

/** Import situations with invented records: what the import page is tested and captured with. */
class ImportScenes : AutoCloseable {
    private val stores = ReviewStores()
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val day = 86_400_000L; private val base = 1_798_000_000_000L
    private var n = 0

    private fun pump(id: String, at: Int, ml: Int) = Session(id, base + at * day / 4, base + at * day / 4 + 1_200_000, 1_200, ml * 1000L, created = base, updated = base)
    private suspend fun fill(r: Repository, prefix: String, pumps: Int, feeds: Int, shift: Int) {
        r.savePumpProfile(PumpProfile(id = "$prefix-p", nickname = if (prefix == "a") "Wearable" else "Hospital pump"))
        r.saveFormula(FormulaProfile(id = "$prefix-f", name = if (prefix == "a") "Gentle" else "Night formula"))
        repeat(pumps) { r.saveSession(pump("$prefix-$it", it * 2 + shift, 90 + it * 5)) }
        repeat(feeds) { r.saveFeeding(Feeding(id = "$prefix-feed-$it", start = base + (it * 2 + shift) * day / 4 + 7_200_000, total = 80_000L + it * 5_000, created = base, updated = base)) }
    }
    private fun flow(r: Repository, text: String): ImportFlow = ImportFlow(r, stores.settings(r), scope).also { f ->
        f.open { text }; runBlocking { withTimeout(20_000) { while (f.step is ImportStep.Busy) delay(5) } }
    }
    private suspend fun export(r: Repository) = Backup(r, stores.settings(r)).export()

    fun unpaired(): Pair<Repository, ImportFlow> = runBlocking {
        val a = stores.store("a${n++}"); fill(a, "a", 6, 4, 0); val b = stores.store("b${n++}"); fill(b, "b", 9, 5, 1)
        a to flow(a, export(b))
    }
    /** An older backup with new, unchanged, edited and deleted records. */
    fun paired(): Pair<Repository, ImportFlow> = runBlocking {
        val a = stores.store("a${n++}"); val b = stores.store("b${n++}"); ConflictScenarios.pair(a, b); fill(a, "a", 6, 4, 0)
        val old = stores.store("old${n++}"); Backup(old, stores.settings(old)).import(export(a)); old.saveSession(pump("late", 41, 95)); val text = export(old)
        a.saveSession(a.dao.session("a-1")!!.copy(volume = 140_000)); a.deleteSession("a-3"); ConflictScenarios.exchange(a, b)
        a to flow(a, text)
    }
    fun refused(): Pair<Repository, ImportFlow> = runBlocking {
        val a = stores.store("a${n++}"); fill(a, "a", 6, 4, 0)
        val other = stores.store("o${n++}"); Backup(other, stores.settings(other)).import(export(a)); other.saveSession(other.dao.session("a-1")!!.copy(volume = 140_000))
        a to flow(a, export(other))
    }
    fun broken(): ImportFlow = runBlocking { flow(stores.store("a${n++}"), "not a backup") }
    override fun close() { scope.cancel(); stores.close() }
}
