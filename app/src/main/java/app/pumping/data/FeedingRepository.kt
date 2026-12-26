package app.pumping.data

import androidx.room.withTransaction
import app.pumping.sync.*
import app.pumping.domain.Volume
import app.pumping.domain.validateInventoryLedger

val Repository.feeding: FeedingDao get() = db.feedingDao()

suspend fun Repository.saveFormula(profile: FormulaProfile) = mutate {
    require(!dao.isDeleted("formula", profile.id)) { "This formula was deleted; create a new profile" }
    sync.requireEditable("formula_profiles",profile.id)
    validateFormulaProfile(profile)
    require(feeding.allFormulas().none { it.id != profile.id && it.name.equals(profile.name, true) }) { "That formula name is already used. Add a distinguishing name." }
    val old = feeding.formula(profile.id)
    if (old == null) feeding.insertFormula(profile)
    else if (profile.copy(created=old.created,updated=old.updated,revision=old.revision) != old) feeding.updateFormula(profile.copy(created = old.created, updated = maxOf(System.currentTimeMillis(), Math.addExact(old.updated, 1)), revision = Math.addExact(old.revision, 1)))
}

suspend fun Repository.archiveFormula(id: String, archived: Boolean) {
    saveFormula(requireNotNull(feeding.formula(id)) { "Formula no longer exists" }.copy(archived = archived))
}

suspend fun Repository.deleteFormula(id: String) = mutate {
    sync.requireEditable("formula_profiles", id)
    requireNotNull(feeding.formula(id)) { "Formula already deleted" }
    // ON DELETE SET NULL retains each recorded name snapshot.
    feeding.deleteFormula(id); dao.markDeleted(DeletionMarker("formula", id))
}

suspend fun Repository.defaultFormula(): String? = mutate {
    feeding.allFeedings().filter { it.source in listOf(FeedingSource.FORMULA, FeedingSource.MIXED) }
        .maxWithOrNull(compareBy<Feeding> { it.updated }.thenBy { it.id })?.formulaProfileId
        ?.let { feeding.formula(it)?.takeUnless { p -> p.archived }?.id }
}

/** An intake edit never rewrites previously committed stock operations. New request IDs are retry-safe. */
suspend fun Repository.saveFeeding(value: Feeding, requests: List<FeedingWithdrawalRequest> = emptyList()) = mutate {
    require(!dao.isDeleted("feeding", value.id)) { "This feeding was deleted. Create a new log." }
    sync.requireEditable("feedings",value.id)
    val old = feeding.feeding(value.id)
    val profile = value.formulaProfileId?.let { requireNotNull(feeding.formula(it)) { "Formula no longer exists" } }
    require(profile?.archived != true || old?.formulaProfileId == profile.id) { "Choose an active formula or Unspecified" }
    val label = when {
        old != null && profile != null && old.formulaProfileId == value.formulaProfileId -> old.formulaName
        profile != null -> profile.name
        else -> value.formulaName
    }
    val desired = value.copy(formulaName = label)
    validateFeeding(desired)
    require(desired.total > 0 || (desired.breastfeeding && desired.source == FeedingSource.UNKNOWN) ||
        (old != null && old.total == 0L && old.source == desired.source && !old.breastfeeding && !desired.breastfeeding)) { "Enter a positive consumed amount" }
    val semantic = old?.let { desired.copy(created = it.created, updated = it.updated, revision = it.revision) }
    val saved = if (old == null) desired else if (semantic == old) old else desired.copy(created = old.created,
        updated = maxOf(System.currentTimeMillis(), Math.addExact(old.updated, 1)), revision = Math.addExact(old.revision, 1))
    if (old == null) feeding.insertFeeding(saved) else feeding.updateFeeding(saved)
    require(requests.map { it.id }.distinct().size == requests.size) { "Duplicate withdrawal operation IDs" }
    require(!saved.breastfeeding || saved.source != FeedingSource.UNKNOWN || requests.all { feeding.withdrawal(it.id) != null }) { "Breastfeeding-only records cannot create Stash withdrawals" }
    for (request in requests) {
        require(request.id.isNotBlank() && request.id.length <= 512 && request.amount in 1..Volume.MAX) { "Invalid withdrawal" }
        val prior = feeding.withdrawal(request.id)
        if (prior != null) {
            require(prior.feedingRecordId == saved.id && prior.bagRecordId == request.bagId && prior.amount == request.amount) { "Withdrawal ID conflicts with an existing operation" }
            continue
        }
        sync.requireAvailable(request.bagId)
        val bag = requireNotNull(dao.bag(request.bagId)) { "Selected bag was deleted" }
        require(saved.start >= bag.stored) { "Withdrawal cannot precede bag storage" }
        require(request.amount <= dao.remaining(bag.id)) { "Withdrawal exceeds available milk in bag #${bag.number}" }
        val movement = Movement(bagId = bag.id, time = saved.start, kind = "Feeding", delta = -request.amount)
        dao.insertMovement(movement)
        feeding.insertWithdrawal(FeedingWithdrawal(id = request.id, feedingId = saved.id, feedingRecordId = saved.id,
            feedingStart = saved.start, bagId = bag.id, bagRecordId = bag.id, bagNumber = bag.number, amount = request.amount,
            time = saved.start, movementId = movement.id, movementRecordId = movement.id))
        validateInventoryLedger(bag,dao.allMovements().filter{it.bagId==bag.id})
    }
    saved
}

suspend fun Repository.deleteFeeding(id: String) = mutate {
    sync.requireEditable("feedings",id)
    requireNotNull(feeding.feeding(id)) { "Feeding already deleted" }
    dao.markDeleted(DeletionMarker("feeding", id))
    // Preserve actual stock removal and audit snapshots. No automatic milk credit.
    feeding.deleteFeeding(id)
}

suspend fun Repository.unlinkFeedingWithdrawal(id: String, confirmed: Boolean) = mutate {
    require(confirmed) { "Confirm unlinking; inventory will remain unchanged" }
    val w = requireNotNull(feeding.withdrawal(id)) { "Withdrawal no longer exists" }
    if (w.feedingId != null) feeding.updateWithdrawal(w.copy(feedingId = null, updated = maxOf(System.currentTimeMillis(),Math.addExact(w.updated,1)), revision = Math.addExact(w.revision,1)))
}

/** Correct a recorded stock mistake explicitly; never automatically return unconsumed milk. */
suspend fun Repository.reverseFeedingWithdrawal(id: String, confirmed: Boolean, now: Long = System.currentTimeMillis()) = mutate {
    require(confirmed) { "Confirm reversing this stock withdrawal" }
    val w = requireNotNull(feeding.withdrawal(id)) { "Withdrawal no longer exists" }
    if (w.reversedAt != null) return@mutate // Idempotent retry after successful confirmation.
    val bag = requireNotNull(w.bagId?.let { dao.bag(it) }) { "This bag was deleted; its stock cannot be restored" }
    require(w.movementId != null && dao.allMovements().any { it.id == w.movementId && it.bagId == bag.id && it.delta == -w.amount }) { "Original stock operation is unavailable" }
    require(now >= w.time && dao.remaining(bag.id) + w.amount <= bag.initial) { "Reversal would create an invalid inventory balance" }
    val move = Movement(bagId = bag.id, time = now, kind = "RETURN", delta = w.amount, notes = "Explicit feeding-withdrawal correction")
    dao.insertMovement(move)
    validateInventoryLedger(bag,dao.allMovements().filter{it.bagId==bag.id})
    feeding.updateWithdrawal(w.copy(reversedAt = now, reversalMovementId = move.id, reversalRecordId = move.id,
        updated = maxOf(now, Math.addExact(w.updated,1)), revision = Math.addExact(w.revision,1)))
}
