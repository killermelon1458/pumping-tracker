package app.pumping.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pumping.*
import app.pumping.data.*
import app.pumping.domain.*
import java.time.*

@Composable
fun StashScreen(
    bags: List<BagBalance>,
    moves: List<Movement>,
    s: Settings,
    now: Long,
    add: () -> Unit,
    use: () -> Unit,
    detail: (String) -> Unit,
    conflicts: Map<String, String> = emptyMap(),
    review: (String) -> Unit = {},
    headerControls: (@Composable () -> Unit)? = null,
    headerTrailing: (@Composable () -> Unit)? = null,
) {
    var period by rememberSaveable { mutableStateOf("Week") }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    val today = dayOf(now)
    val from =
        if (period == "Week") today.minusDays(6).plusWeeks(offset.toLong())
        else today.withDayOfMonth(1).plusMonths(offset.toLong())
    val until = if (period == "Week") from.plusDays(7) else from.plusMonths(1)
    val heldIds=bags.filter{it.held}.map{it.bag.id}.toSet()
    val ledger = moves.filter {it.bagId !in heldIds && it.time >= dayStart(from) && it.time < dayStart(until) }
    val added = inventorySummary(ledger).added
    val corrections = inventorySummary(ledger).corrections
    val used = -ledger.filter { it.delta < 0 }.sumOf { it.delta }
    val active = bags.filter { it.available > 0 }
    var showAll by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (headerControls != null) item {
            Box(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) { headerControls() }
        }
        item {
            Heading("Stash") {
                TextButton(use) {
                    Text(
                        "−",
                        color = MaterialTheme.colorScheme.secondary,
                        style = MaterialTheme.typography.headlineMedium,
                    )
                }
                TextButton(add) {
                    Text(
                        "+",
                        color = MaterialTheme.colorScheme.secondary,
                        style = MaterialTheme.typography.headlineMedium,
                    )
                }
                headerTrailing?.invoke()
            }
        }
        item {
            Text("My Stash (${s.displayUnit})", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            CardBlock {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val locations =
                        listOf("Total", "Fridge", "Freezer") +
                            if (s.deep || active.any { it.bag.location == "Deep Freezer" })
                                listOf("Deep Freezer")
                            else emptyList()
                    locations.forEach { location ->
                        val selected =
                            if (location == "Total") active
                            else active.filter { it.bag.location == location }
                        Column(Modifier.weight(1f)) {
                            Text(location, style = MaterialTheme.typography.labelSmall)
                            Text(
                                Volume.format(selected.sumOf { it.available }, s.displayUnit),
                                color = MaterialTheme.colorScheme.secondary,
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                "${selected.size} bags",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
        if(heldIds.isNotEmpty()) item {CardBlock {Text("Inventory on hold");Text("Held bags are excluded from available milk and confirmed ledger summaries. Review the conflict banner before using them.");bags.filter{it.held}.forEach {b->Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Bag ${bagLabel(b.bag,bags.map{it.bag})} · ${if(b.remaining<0)"Recorded shortage: ${quantity(-b.remaining,s)}" else "Allocation needs review"}", Modifier.weight(1f))
            conflicts["bags/${b.bag.id}"]?.let { id -> RecordConflictWarning { review(id) } }
        }}}}
        if (active.isEmpty())
            item {
                CardBlock {
                    TextButton(add) {
                        Text(
                            if (bags.isEmpty()) "Tap here to add your first bag"
                            else "No milk remaining. Add a bag",
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }
            }
        else {
            item { Text("Use soon", style = MaterialTheme.typography.titleLarge) }
            items(active, key = { it.bag.id }) { b ->
                CardBlock(Modifier.clickable { detail(b.bag.id) }) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text(dayOf(b.bag.expires).toString())
                            Text(
                                if (b.bag.expires < now) "Past estimated expiry"
                                else "${(b.bag.expires-now)/86400000} days left",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Text(bagLabel(b.bag,bags.map{it.bag}), color = MaterialTheme.colorScheme.secondary)
                        Text(quantity(b.remaining, s), fontWeight = FontWeight.Bold)
                    }
                    Text(b.bag.location, style = MaterialTheme.typography.labelMedium)
                    conflicts["bags/${b.bag.id}"]?.let { id -> RecordConflictWarning { review(id) } }
                }
            }
        }
        if (bags.isNotEmpty())
            item {
                TextButton({ showAll = !showAll }) {
                    Text(if (showAll) "Hide all bag records" else "Show all bag records")
                }
            }
        if (showAll)
            items(bags.sortedBy { it.bag.number }, key = { "record:${it.bag.id}" }) { b ->
                CardBlock(
                    Modifier.testTag("bag-record-${b.bag.id}").clickable { detail(b.bag.id) }
                ) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("Bag ${bagLabel(b.bag,bags.map{it.bag})}", Modifier.weight(1f))
                        conflicts["bags/${b.bag.id}"]?.let { id -> RecordConflictWarning { review(id) } }
                    }
                    Text(
                        "${dateTime(b.bag.stored,s)} · ${if(b.held)"On hold" else "${quantity(b.remaining,s)} remaining"} · ${b.bag.location}"
                    )
                }
            }
        item {
            Choices(listOf("Week", "Month"), period) {
                period = it
                offset = 0
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ offset-- }) { Text("‹ Previous") }
                TextButton({ offset++ }, enabled = offset < 0) { Text("Next ›") }
            }
            Text("$from – ${until.minusDays(1)}")
        }
        item {
            CardBlock {
                Text("Added − Used = Result")
                Text(
                    "${quantity(added,s)} − ${quantity(used,s)}${if(corrections>0)" + ${quantity(corrections,s)} corrected" else ""} = ${quantity(added-used+corrections,s)}",
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
        }
        items(ledger, key = { it.id }) { m ->
            CardBlock(Modifier.clickable { detail(m.bagId) }) {
                val b = bags.find { it.bag.id == m.bagId }
                Text("${dateTime(m.time,s)} · #${b?.bag?.number ?: "?"}")
                Text(
                    "${inventoryKindLabel(m.kind)}  ${if(m.delta>0) "+" else ""}${quantity(m.delta,s)}",
                    color = MaterialTheme.colorScheme.secondary,
                )
                if (m.notes.isNotEmpty()) Text(m.notes)
            }
        }
        item {
            Text(
                "Storage dates are user-configured estimates, not a safety guarantee.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
fun BagEditor(vm: PumpViewModel, s: Settings, close: () -> Unit) {
    val layout = rememberEditorLayout(EditorKind.BAG, vm.store)
    var inputUnit by rememberSaveable { mutableStateOf(s.stashInputUnit) }
    var amount by rememberSaveable { mutableStateOf("") }
    var location by rememberSaveable { mutableStateOf("Fridge") }
    var time by rememberSaveable { mutableLongStateOf(System.currentTimeMillis()) }
    var notes by rememberSaveable { mutableStateOf("") }
    var number by rememberSaveable { mutableIntStateOf(1) }
    var ready by rememberSaveable { mutableStateOf(false) }
    var initialSnapshot by rememberSaveable { mutableStateOf<EditorSnapshot?>(null) }
    var expandedTime by rememberSaveable { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun snapshot() = EditorSnapshot(listOf(normalizedVolume(amount,inputUnit),location,time.toString(),notes))
    LaunchedEffect(Unit) {
        if (!ready) { number = vm.repo.dao.nextNumber(); ready = true }
        if (initialSnapshot == null) initialSnapshot = snapshot()
    }
    LaunchedEffect(s.stashInputUnit) {
        if (!busy && s.stashInputUnit != inputUnit) runCatching {
            val converted = Volume.convertInput(amount, inputUnit, s.stashInputUnit)
            amount = converted; inputUnit = s.stashInputUnit
        }.onFailure { vm.error.value = "Finish or clear incomplete quantities before changing input units." }
    }
    fun requestClose() { if (layout.editing) layout.cancel() else if (initialSnapshot == null || initialSnapshot == snapshot()) close() else discard = true }
    BackHandler { if (expandedTime) expandedTime = false else requestClose() }
    EditorLayout(
        "New Bag",
        { requestClose() },
        {
            vm.launch {
                busy = true
                try {
                    vm.repo.addBag(
                        Allocation(
                            Volume.parse(amount, inputUnit),
                            location,
                            s.days(location),
                            notes,
                        ),
                        time,
                    )
                    vm.app.reminders.restore(vm.app)
                    close()
                } finally {
                    busy = false
                }
            }
        },
        !busy && ready && !expandedTime && (runCatching { Volume.parse(amount, inputUnit) }.getOrDefault(0) > 0),
        inputUnit = inputUnit,
        layout = layout,
        unitEnabled = !busy && ready,
        onUnitToggle = {
            busy = true
            vm.launch {
                try {
                    val next = if (inputUnit == "oz") "mL" else "oz"
                    val converted = Volume.convertInput(amount, inputUnit, next)
                    vm.store.string("stashInputUnit", next)
                    amount = converted
                    inputUnit = next
                } finally {
                    busy = false
                }
            }
        },
    ) {
        if (!ready) { Text("Loading bag…"); return@EditorLayout }
        EditorSections(layout) { section ->
            when (section) {
                "identity" -> CardBlock {
                    Text("Bag Number", fontWeight = FontWeight.Bold)
                    Text(
                        "#$number",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    Text(
                        "Write this number on your bag. Assigned atomically when saved.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                "timestamp" -> SessionTimestamp("Date", time, s, expandedTime, !busy,
                    { expandedTime = false }, { expandedTime = !expandedTime }, { expandedTime = false }) { time = it }
                "volume" -> QuantityField("Volume (${inputUnit})", amount, { amount = it })
                "storage" -> CardBlock {
                    Text("Location")
                    Choices(
                        if (s.deep) listOf("Fridge", "Freezer", "Deep Freezer")
                        else listOf("Fridge", "Freezer"),
                        location,
                    ) {
                        location = it
                    }
                    Text("Estimated expiry: ${dayOf(expiry(time,s.days(location)))}")
                }
                "notes" -> Field("Notes (optional)", notes, { notes = it }, lines = 3)
            }
        }
    }
    if (discard)
        Confirm(
            "Discard bag draft?",
            "No inventory has been added yet.",
            { discard = false },
            close,
        )
}

@Composable
fun UsageEditor(
    vm: PumpViewModel,
    s: Settings,
    bags: List<BagBalance>,
    initial: String?,
    close: () -> Unit,
) {
    val layout = rememberEditorLayout(EditorKind.USAGE, vm.store)
    var inputUnit by rememberSaveable { mutableStateOf(s.stashInputUnit) }
    var initialSnapshot by rememberSaveable { mutableStateOf<EditorSnapshot?>(null) }
    var quantityFor by rememberSaveable { mutableStateOf<String?>(null) }
    var defaultQuantity by rememberSaveable { mutableLongStateOf(0) }
    var expandedTime by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(initial ?: "") }
    var amount by rememberSaveable { mutableStateOf("") }
    var reason by rememberSaveable { mutableStateOf("Feeding") }
    var notes by rememberSaveable { mutableStateOf("") }
    var time by rememberSaveable { mutableLongStateOf(System.currentTimeMillis()) }
    var discard by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val bag = bags.find { it.bag.id == selected }
    fun snapshot(): EditorSnapshot {
        val quantity = if ((selected.isEmpty() && amount.isEmpty()) ||
            runCatching { Volume.parse(amount,inputUnit) == defaultQuantity }.getOrDefault(false)) "default-quantity"
            else normalizedVolume(amount,inputUnit)
        return EditorSnapshot(listOf(selected,quantity,reason,notes,time.toString()))
    }
    LaunchedEffect(selected, bag?.bag?.id) {
        if (quantityFor != selected && (selected.isEmpty() || bag != null)) {
            defaultQuantity = bag?.available ?: 0
            amount = bag?.let { Volume.format(it.available,inputUnit,5) } ?: ""
            quantityFor = selected
        }
        if (initialSnapshot == null && quantityFor == selected) initialSnapshot = snapshot()
    }
    LaunchedEffect(s.stashInputUnit) {
        if (s.stashInputUnit != inputUnit) runCatching { Volume.convertInput(amount,inputUnit,s.stashInputUnit) }.onSuccess {
            amount = it; inputUnit = s.stashInputUnit
        }
    }
    fun requestClose() { if (layout.editing) layout.cancel() else if (initialSnapshot == null || snapshot() == initialSnapshot) close() else discard = true }
    BackHandler { if (expandedTime) expandedTime = false else requestClose() }
    EditorLayout(
        "Use Milk",
        { requestClose() },
        {
            vm.launch {
                busy = true
                try {
                    vm.repo.useBag(selected, Volume.parse(amount, inputUnit), reason, time, notes)
                    vm.app.reminders.restore(vm.app)
                    close()
                } finally {
                    busy = false
                }
            }
        },
        !busy && initialSnapshot != null && !expandedTime &&
            bag != null &&
            runCatching { Volume.parse(amount, inputUnit) }.getOrDefault(0) > 0,
        inputUnit = inputUnit,
        unitEnabled = !busy && initialSnapshot != null,
        onUnitToggle = {
            busy = true
            vm.launch {
                try {
                    val next = if (inputUnit == "oz") "mL" else "oz"
                    val converted = Volume.convertInput(amount, inputUnit, next)
                    amount = converted; inputUnit = next
                    vm.store.string("stashInputUnit", next)
                } finally { busy = false }
            }
        },
        layout = layout,
    ) {
        if (initialSnapshot == null) { Text("Loading bag…"); return@EditorLayout }
        EditorSections(layout) { section ->
            when (section) {
                "bag" -> CardBlock {
                    Text("Bag Number")
                    if (bags.none { it.available > 0 }) Text("No milk available. Add a bag first.")
                    bags
                        .filter { it.available > 0 }
                        .forEach { b ->
                            FilterChip(
                                selected == b.bag.id,
                                { selected = b.bag.id; defaultQuantity = b.remaining; amount = Volume.format(b.remaining,inputUnit,5); quantityFor = selected },
                                label = {
                                    Text(
                                        "${bagLabel(b.bag,bags.map{it.bag})} · ${quantity(b.available,s)} · ${b.bag.location}"
                                    )
                                },
                            )
                        }
                }
                "quantity" -> Column {
                if (bag != null) {
                    QuantityField("Use quantity (${inputUnit})", amount, { amount = it })
                    Text("Partial withdrawals are supported. Remaining: ${quantity(bag.remaining,s)}.")
                }
                    if (bag == null) Text("Select a bag to enter a quantity.")
                }
                "reason" -> Choices(listOf("Feeding", "Donation", "Other", "Discard"), reason) { reason = it }
                "timestamp" -> SessionTimestamp("Date", time, s, expandedTime, !busy,
                    { expandedTime = false }, { expandedTime = !expandedTime }, { expandedTime = false }) { time = it }
                "notes" -> Field("Notes (optional)", notes, { notes = it }, lines = 3)
            }
        }
    }
    if (discard)
        Confirm("Discard usage draft?", "No milk has been removed yet.", { discard = false }, close)
}

@Composable
fun BagDetail(
    vm: PumpViewModel,
    s: Settings,
    b: BagBalance?,
    moves: List<Movement>,
    close: () -> Unit,
    use: () -> Unit,
) {
    val feedingLinks by vm.feedingWithdrawals.collectAsStateWithLifecycle()
    var reversing by remember { mutableStateOf<FeedingWithdrawal?>(null) }
    var location by rememberSaveable { mutableStateOf(b?.bag?.location ?: "Fridge") }
    var transfer by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        TextButton(close) { Text("Close") }
        if (b == null) Text("Bag not found")
        else
            LazyColumn(
                modifier = Modifier.testTag("bag-detail-list"),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item {
                    Heading("Bag #${b.bag.number}")
                    Text("${if(b.held)"On hold" else "${quantity(b.remaining,s)} remaining"} · ${b.bag.location}")
                    Text("Stored: ${dateTime(b.bag.stored,s)}")
                    Text("Estimated expiry: ${dateTime(b.bag.expires,s)}")
                    if (b.bag.notes.isNotEmpty()) Text(b.bag.notes)
                }
                if (b.available > 0)
                    item {
                        Button(use) { Text("Use milk") }
                        Choices(
                            if (s.deep) listOf("Fridge", "Freezer", "Deep Freezer")
                            else listOf("Fridge", "Freezer"),
                            location,
                        ) {
                            location = it
                        }
                        TextButton({ transfer = true }, enabled = location != b.bag.location) {
                            Text("Move bag")
                        }
                        Text(
                            "Moving preserves the earlier expiry estimate.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                item {
                    TextButton({ deleting = true }) {
                        Text("Delete bag", color = MaterialTheme.colorScheme.error)
                    }
                }
                item { Text("Inventory history", style = MaterialTheme.typography.titleLarge) }
                items(moves.filter { it.bagId == b.bag.id }, key = { it.id }) { m ->
                    CardBlock {
                        Text(dateTime(m.time, s))
                        Text("${inventoryKindLabel(m.kind)} · ${quantity(m.delta,s)}")
                        feedingLinks.find{it.movementRecordId==m.id}?.let { w ->
                            Text("Feeding stock withdrawal · ${dateTime(w.feedingStart,s)}. Intake is recorded separately.")
                            if(w.feedingId==null)Text("Feeding association removed; stock/audit retained.")
                            if(w.reversedAt!=null)Text("Explicitly corrected at ${dateTime(w.reversedAt,s)}")
                            else TextButton({reversing=w}){Text("Reverse feeding withdrawal")}
                        }
                        if (m.kind == "TRANSFER") Text("${m.oldLocation} → ${m.newLocation}")
                        if (m.notes.isNotEmpty()) Text(m.notes)
                    }
                }
            }
    }
    reversing?.let { w ->Confirm("Reverse stock withdrawal?","Credit ${quantity(w.amount,s)} to bag #${w.bagNumber} only to correct milk that was not actually removed. This creates an auditable correction; it does not change feeding intake or automatically return leftovers.",{reversing=null},{reversing=null;vm.launch{vm.repo.reverseFeedingWithdrawal(w.id,true)}}) }
    if (deleting && b != null)
        DeleteRecordsDialog(vm, s, DeleteTarget.BAG, b.bag.id, { deleting = false }, close)
    if (transfer && b != null)
        Confirm(
            "Move bag?",
            "Move to $location. This will not extend the existing expiry estimate.",
            { transfer = false },
            {
                vm.launch {
                    vm.repo.transfer(
                        b.bag.id,
                        location,
                        s.days(location),
                        System.currentTimeMillis(),
                    )
                    vm.app.reminders.restore(vm.app)
                    transfer = false
                }
            },
        )
}
