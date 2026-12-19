package app.pumping.scenario

import app.pumping.data.*

/** Record content independent of the repository's random bag and movement IDs (bags by number). */
internal suspend fun recordProjection(repo: Repository): List<String> {
    val bags = repo.dao.allBags()
    val number = bags.associate { it.id to it.number }
    return buildList {
        repo.dao.allSessions().sortedBy { it.id }.forEach { add(it.toString()) }
        repo.dao.allPhases().sortedBy { it.id }.forEach { add(it.toString()) }
        repo.dao.allPumpProfiles().sortedBy { it.id }.forEach { add(it.toString()) }
        repo.feeding.allFormulas().sortedBy { it.id }.forEach { add(it.copy(updated = 0).toString()) } // archiving stamps the clock
        repo.feeding.allFeedings().sortedBy { it.id }.forEach { add(it.copy(created = 0, updated = 0).toString()) }
        bags.forEach { add(it.copy(id = "#${it.number}", originId = "").toString()) }
        repo.dao.allMovements().map { "move #${number[it.bagId]} ${it.time} ${it.kind} ${it.delta} ${it.notes} ${it.oldLocation} ${it.newLocation}" }
            .sorted().forEach(::add)
        repo.feeding.allWithdrawals().map { "withdrawal ${it.id} ${it.feedingId} #${it.bagNumber} ${it.amount} ${it.time}" }
            .sorted().forEach(::add)
        repo.dao.deletions().filter { it.kind in listOf("session", "feeding") }.map { "deleted ${it.kind} ${it.id}" }.sorted().forEach(::add)
        add(repo.db.syncDao().currentJourney().toString())
    }
}

/** Same content, reporting the first differences rather than two long lists. */
internal fun assertSameRecords(expected: List<String>, actual: List<String>) {
    val missing = expected - actual.toSet()
    val extra = actual - expected.toSet()
    org.junit.Assert.assertTrue("missing: ${missing.take(3)}\nextra: ${extra.take(3)}", missing.isEmpty() && extra.isEmpty())
    org.junit.Assert.assertEquals(expected.size, actual.size)
}
