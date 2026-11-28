package app.pumping.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pumping.PumpViewModel
import app.pumping.data.*
import app.pumping.domain.*
import kotlinx.coroutines.flow.first
import org.json.*

private data class WithdrawalDraft(val id:String,val bag:String,val text:String)
private fun decodeWithdrawals(text:String):List<WithdrawalDraft> {
    val array=JSONArray(text)
    return (0 until array.length()).map { val j=array.getJSONObject(it);WithdrawalDraft(j.getString("id"),j.getString("bag"),j.getString("text")) }
}
private fun encodeWithdrawals(rows:List<WithdrawalDraft>)=JSONArray().apply{rows.forEach{put(JSONObject().put("id",it.id).put("bag",it.bag).put("text",it.text))}}.toString()

@Composable
fun FeedingEditor(vm:PumpViewModel,s:Settings,existing:Feeding?,permission:()->Unit,close:()->Unit) {
    val layout=rememberEditorLayout(EditorKind.FEEDING,vm.store)
    val profiles by vm.formulas.collectAsStateWithLifecycle()
    val bags by vm.bags.collectAsStateWithLifecycle()
    val allLinks by vm.feedingWithdrawals.collectAsStateWithLifecycle()
    val id=rememberSaveable{existing?.id ?: newId()}
    var start by rememberSaveable{mutableLongStateOf(existing?.start ?: System.currentTimeMillis())}
    var end by rememberSaveable{mutableStateOf(existing?.end)}
    var endDateDraft by rememberSaveable{mutableStateOf<Long?>(null)}
    var duration by rememberSaveable{mutableStateOf(existing?.end?.let{durationMinutes((it-start)/1000)} ?: "")}
    var timeHistory by rememberSaveable{mutableStateOf(if(existing?.end==null)"START" else "END,DURATION")}
    var hasEnd by rememberSaveable{mutableStateOf(existing?.end!=null || (existing==null && s.feedingRecordEnd))}
    var unit by rememberSaveable{mutableStateOf(s.inputUnit)}
    var total by rememberSaveable{mutableStateOf(existing?.let{Volume.format(it.total,unit,5)} ?: "")}
    var breast by rememberSaveable{mutableStateOf(existing?.let{it.breastMilk ?: if(it.source==FeedingSource.BREAST_MILK)it.total else null}?.let{Volume.format(it,unit,5)} ?: "")}
    var formula by rememberSaveable{mutableStateOf(existing?.let{it.formula ?: if(it.source==FeedingSource.FORMULA)it.total else null}?.let{Volume.format(it,unit,5)} ?: "")}
    var sourceName by rememberSaveable{mutableStateOf((existing?.source ?: FeedingSource.UNKNOWN).name)}
    var nursing by rememberSaveable{mutableStateOf(existing?.breastfeeding ?: false)}
    var nursingAmount by rememberSaveable{mutableStateOf(existing?.breastfeedingVolume?.let{Volume.format(it,unit,5)} ?: "")}
    var bottleHistory by rememberSaveable{mutableStateOf(if(existing?.source==FeedingSource.MIXED)"MILK,FORMULA" else "")}
    var pendingSource by remember{mutableStateOf<FeedingSelection?>(null)}
    val source=FeedingSource.valueOf(sourceName)
    val selection=FeedingSelection(source in listOf(FeedingSource.BREAST_MILK,FeedingSource.MIXED),nursing,source in listOf(FeedingSource.FORMULA,FeedingSource.MIXED))
    val involvesFormula=source==FeedingSource.FORMULA || source==FeedingSource.MIXED
    var profileId by rememberSaveable{mutableStateOf(existing?.formulaProfileId)}
    var recordedLabel by rememberSaveable{mutableStateOf(existing?.formulaName ?: "")}
    var notes by rememberSaveable{mutableStateOf(existing?.notes ?: "")}
    var requestsText by rememberSaveable{mutableStateOf("[]")}
    val requests=decodeWithdrawals(requestsText)
    var autoReminder by rememberSaveable{mutableStateOf(s.feedingAutomatic)}
    var minutes by rememberSaveable{mutableStateOf(s.feedingMinutes.toString())}
    var referenceName by rememberSaveable{mutableStateOf(s.feedingReference.name)}
    var manualReminder by rememberSaveable{mutableStateOf(false)}
    var reminderTime by rememberSaveable{mutableLongStateOf(nextReminder(start,s.feedingMinutes))}
    var expanded by rememberSaveable{mutableStateOf<String?>(null)}
    var initialized by rememberSaveable{mutableStateOf(false)}
    var initial by rememberSaveable{mutableStateOf<EditorSnapshot?>(null)}
    var managing by rememberSaveable{mutableStateOf(false)}
    var discard by remember{mutableStateOf(false)};var deleting by remember{mutableStateOf(false)}
    var future by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)}
    var bagMenu by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    var correction by remember{mutableStateOf<Pair<FeedingWithdrawal,Boolean>?>(null)}
    val links=allLinks.filter{it.feedingId==id}
    fun snapshot()=EditorSnapshot(listOf(start.toString(),if(hasEnd && end!=null)end.toString() else "no-end",endDateDraft?.toString().orEmpty(),if(duration.isNotBlank() && (hasEnd || runCatching{durationSeconds(duration)}.isFailure))normalizedSeconds(duration) else "",if(source in listOf(FeedingSource.UNKNOWN,FeedingSource.MIXED) && !selection.nursingOnly)normalizedVolume(total,unit) else "",sourceName,nursing.toString(),if(nursing)normalizedVolume(nursingAmount,unit) else "",
        if(selection.milk)normalizedVolume(breast,unit) else "",if(selection.formula)normalizedVolume(formula,unit) else "",
        if(involvesFormula)profileId.orEmpty() else "",if(involvesFormula)recordedLabel else "",notes,
        requests.joinToString("|"){"${it.id}:${it.bag}:${normalizedVolume(it.text,unit)}"},autoReminder.toString(),minutes.toIntOrNull()?.toString() ?: "draft:$minutes",referenceName,
        if(manualReminder)reminderTime.toString() else "no-manual"))
    fun convert(next:String) {
        val a=Volume.convertInput(total,unit,next);val b=Volume.convertInput(breast,unit,next);val c=Volume.convertInput(formula,unit,next)
        val nursingText=Volume.convertInput(nursingAmount,unit,next)
        val withdrawals=requests.map{it.copy(text=Volume.convertInput(it.text,unit,next))}
        total=a;breast=b;formula=c;nursingAmount=nursingText;requestsText=encodeWithdrawals(withdrawals);unit=next
    }
    LaunchedEffect(id) {
        if(!initialized) {
            val real=vm.store.settings.first()
            if(unit!=real.inputUnit)convert(real.inputUnit)
            if(existing==null){profileId=vm.repo.defaultFormula();hasEnd=real.feedingRecordEnd}
            autoReminder=real.feedingAutomatic;minutes=real.feedingMinutes.toString();referenceName=real.feedingReference.name
            reminderTime=nextReminder(start,real.feedingMinutes)
            vm.repo.feeding.allWithdrawals() // Complete initial associated-data loading before baseline.
            initialized=true
            if(initial==null)initial=snapshot()
        }
    }
    LaunchedEffect(s.inputUnit) {if(initialized && s.inputUnit!=unit)runCatching{convert(s.inputUnit)}.onFailure{error="Finish or clear incomplete quantities before changing input units."}}
    fun requestClose(){if(layout.editing)layout.cancel() else if(initial==null || initial==snapshot())close() else discard=true}
    BackHandler {if(expanded!=null)expanded=null else requestClose()}
    fun editTime(field:TimeField,value:Long,preserveText:Boolean=false) {
        try {
            val old=FeedingTiming(start,end,end?.let{(it-start)/1000},timeHistory.split(',').filter{it.isNotEmpty()}.map(TimeField::valueOf))
            val next=old.edit(field,value)
            start=next.start;end=next.end;if(next.end!=null)endDateDraft=null;timeHistory=next.history.joinToString(","){it.name}
            if(!preserveText)duration=next.seconds?.let(::durationMinutes).orEmpty()
            error=null
        }catch(e:Exception){error=e.message ?: "Check feeding times"}
    }
    fun amountInput(field:BottleField,text:String) {
        val next=BottleAmounts(total,breast,formula,bottleHistory.split(',').filter{it.isNotEmpty()}.map(BottleField::valueOf))
            .edit(field,text,unit,source==FeedingSource.MIXED)
        total=next.total;breast=next.milk;formula=next.formula
        bottleHistory=next.history.joinToString(","){it.name};error=next.error
    }
    fun applySource(next:FeedingSelection) {
        if(next.source==FeedingSource.UNKNOWN)when(source) {
            FeedingSource.BREAST_MILK->total=breast
            FeedingSource.FORMULA->total=formula
            else->Unit
        }
        val transferable=source==FeedingSource.UNKNOWN && !(selection.nursingOnly && runCatching{Volume.parse(total,unit)}.getOrNull()==0L)
        if(next.milk && !selection.milk && breast.isBlank() && transferable)breast=total
        if(next.formula && !selection.formula && formula.isBlank() && transferable)formula=total
        sourceName=next.source.name;nursing=next.nursing;error=null
        if(next.source==FeedingSource.MIXED) {
            val amounts=BottleAmounts(total,breast,formula,bottleHistory.split(',').filter{it.isNotEmpty()}.map(BottleField::valueOf)).reconcile(unit)
            total=amounts.total;breast=amounts.milk;formula=amounts.formula;error=amounts.error
        }
    }
    fun chooseSource(label:String) {
        val next=selection.toggle(label)
        if(selection.formula && !next.formula && (profileId!=null || recordedLabel.isNotBlank() || formula.isNotBlank()))pendingSource=next
        else applySource(next)
    }
    fun value():Feeding {
        val volume=when {
            selection.nursingOnly->0L
            source==FeedingSource.BREAST_MILK->Volume.parse(breast,unit)
            source==FeedingSource.FORMULA->Volume.parse(formula,unit)
            else->Volume.parse(total,unit)
        }
        require(selection.nursingOnly || volume>0 || (existing?.total==0L && existing.source==source && !existing.breastfeeding && !nursing)) { "Enter a positive consumed amount" }
        require(!hasEnd || end!=null || endDateDraft==null){"Choose an End time or enter Duration"}
        if(hasEnd && duration.isNotBlank()) {
            val seconds=if(duration.toBigDecimalOrNull()?.signum()==0 && end==start)0L else durationSeconds(duration)
            require(end!=null && (end!!-start)/1000==seconds){"Check Start, End and Duration"}
        }
        return (existing ?: Feeding(id=id,start=start,total=volume)).copy(start=start,end=if(hasEnd)end else null,total=volume,source=source,
            breastMilk=if(existing!=null && existing.source==source && existing.total==volume && source!=FeedingSource.MIXED)existing.breastMilk else when(source){FeedingSource.BREAST_MILK->volume;FeedingSource.FORMULA->0;FeedingSource.MIXED->Volume.parse(breast,unit);else->null},
            formula=if(existing!=null && existing.source==source && existing.total==volume && source!=FeedingSource.MIXED)existing.formula else when(source){FeedingSource.FORMULA->volume;FeedingSource.BREAST_MILK->0;FeedingSource.MIXED->Volume.parse(formula,unit);else->null},
            formulaProfileId=if(involvesFormula)profileId else null,formulaName=if(involvesFormula)recordedLabel else "",notes=notes,
            breastfeeding=nursing,breastfeedingVolume=if(nursing && nursingAmount.isNotBlank())Volume.parse(nursingAmount,unit) else null)
    }
    fun save() {
        val record:Feeding;val withdrawals:List<FeedingWithdrawalRequest>;val interval:Int
        try {
            record=value().also(::validateFeeding);interval=minutes.toIntOrNull()?.takeIf{it in 1..10080} ?: error("Choose a feeding reminder interval of 1–10080 minutes")
            withdrawals=requests.map{FeedingWithdrawalRequest(it.id,it.bag,Volume.parse(it.text,unit).also{v->require(v>0){"Every withdrawal needs a positive quantity"}})}
            require(!selection.nursingOnly || withdrawals.isEmpty()){ "Remove planned Stash withdrawals or select a bottle source" }
            if(manualReminder)require(reminderTime>System.currentTimeMillis()){ "Choose a future feeding reminder time" }
        } catch(e:Exception){error=e.message ?: "Check feeding values";return}
        busy=true
        vm.launch { try {
            vm.repo.saveFeeding(record,withdrawals)
            val current=vm.store.settings.first()
            if(current.feedingMinutes!=interval || current.feedingReference.name!=referenceName || current.feedingAutomatic!=autoReminder)
                vm.app.feedingReminders.options(vm.app,interval,PumpReference.valueOf(referenceName),autoReminder)
            else vm.app.feedingReminders.restore(vm.app)
            if(manualReminder)vm.app.feedingReminders.manual(vm.app,reminderTime)
            if(autoReminder || manualReminder)permission()
            close()
        }finally{busy=false} }
    }
    fun requestSave(){error=null;if(start>System.currentTimeMillis() || (hasEnd && end!=null && end!!>System.currentTimeMillis()))future=true else save()}
    EditorLayout(if(existing==null)"Log Feeding" else "Edit Feeding",{requestClose()},{requestSave()},!busy && initialized && expanded==null,
        inputUnit=unit,onUnitToggle={vm.launch{try{val next=if(unit=="oz")"mL" else "oz";convert(next);vm.store.string("inputUnit",next)}catch(_:IllegalArgumentException){error="Finish or clear incomplete quantities before switching units."}}},unitEnabled=initialized && !busy,layout=layout) {
        if(!initialized){Text("Loading feeding…");return@EditorLayout}
        val force=buildSet {
            if(existing?.formulaProfileId!=null || (existing?.formulaName?.isNotEmpty()==true) || (involvesFormula && (profileId!=null || recordedLabel.isNotEmpty())))add("formula")
            if(links.isNotEmpty() || requests.isNotEmpty())add("stash")
            if(notes.isNotEmpty() || existing?.notes?.isNotEmpty()==true)add("notes")
            if(autoReminder || manualReminder)add("reminder")
        }
        EditorSections(layout,force,forcedLabel="Contains feeding information",unavailable=buildSet {
            if(!involvesFormula && existing?.formulaName.isNullOrBlank() && existing?.formulaProfileId==null)add("formula")
            if(selection.nursingOnly && links.isEmpty() && requests.isEmpty())add("stash")
        }) { section ->
            when(section) {
                "details" -> CardBlock {
                    Text("Time",style=MaterialTheme.typography.titleMedium)
                    if(hasEnd) {
                        Field("Duration (minutes)",duration,{ text ->
                            duration=text
                            runCatching{durationSeconds(text)}.getOrNull()?.let{editTime(TimeField.DURATION,it,true)}
                        },true)
                    }
                    SessionTimestamp("Start",start,s,expanded=="start",!busy,{expanded=null},{expanded=if(expanded=="start")null else "start"},{expanded=null}){editTime(TimeField.START,it)}
                    if(hasEnd) {
                        SessionTimestamp("End",end ?: endDateDraft ?: start,s,expanded=="end",!busy,{expanded=null},{expanded=if(expanded=="end")null else "end"},{expanded=null},unset=end==null,dateChange=if(end==null)({ v:Long ->endDateDraft=v}) else null){editTime(TimeField.END,it)}
                    }
                    Toggle("Record end time",hasEnd,{ enabled ->hasEnd=enabled;vm.launch{vm.store.bool("feedingRecordEnd",enabled)} })
                }
                "source" -> CardBlock {
                    Text("Consumed",style=MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        listOf("Not specified","Breast milk","Breastfeeding","Formula").forEach { label ->
                            val selected=when(label){"Not specified"->selection.unspecified;"Breast milk"->selection.milk;"Formula"->selection.formula;else->selection.nursing}
                            FilterChip(selected,{chooseSource(label)},label={Text(label)},enabled=LocalEditorInteraction.current,modifier=Modifier.testTag("feeding-source-$label"))
                        }
                    }
                    val totalLabel=if(nursing)"Total bottle consumed ($unit)" else "Total consumed ($unit)"
                    when(source) {
                        FeedingSource.MIXED->{
                            Field(totalLabel,total,{amountInput(BottleField.TOTAL,it)},true)
                            Field("Breast milk consumed ($unit)",breast,{amountInput(BottleField.MILK,it)},true)
                            Field("Formula consumed ($unit)",formula,{amountInput(BottleField.FORMULA,it)},true)
                        }
                        FeedingSource.BREAST_MILK->Field(totalLabel,breast,{amountInput(BottleField.MILK,it)},true)
                        FeedingSource.FORMULA->Field(totalLabel,formula,{amountInput(BottleField.FORMULA,it)},true)
                        FeedingSource.UNKNOWN->if(!selection.nursingOnly)Field("Total consumed ($unit)",total,{amountInput(BottleField.TOTAL,it)},true)
                    }
                    if(nursing)Field("Measured breastfeeding ($unit, optional)",nursingAmount,{nursingAmount=it;error=null},true)
                }
                "formula" -> CardBlock {
                    if(involvesFormula) {
                        FormulaSelector(profiles,profileId,existing?.formulaProfileId){ chosen ->profileId=chosen;recordedLabel=if(chosen==existing?.formulaProfileId)existing?.formulaName.orEmpty() else profiles.find{it.id==chosen}?.name.orEmpty()}
                        if(recordedLabel.isNotEmpty())Text("Recorded formula: $recordedLabel")
                        if(profileId==null && recordedLabel.isNotEmpty())TextButton({recordedLabel=""},enabled=LocalEditorInteraction.current){Text("Clear recorded formula label")}
                    } else if(layout.editing)Text("Shown when Formula is selected") else { Text("Recorded formula: ${existing?.formulaName.orEmpty()}");Text("Formula removed on Save") }
                    if(involvesFormula || layout.editing)TextButton({managing=true},enabled=LocalEditorInteraction.current){Text("Manage formulas")}
                }
                "stash" -> CardBlock {
                    Text("Stash removal",style=MaterialTheme.typography.titleMedium)
                    Text("Withdrawn and consumed amounts can differ. Milk removed from Stash is not automatically returned if it was not consumed.",style=MaterialTheme.typography.bodySmall)
                    links.forEach { w ->
                        Text("Bag #${w.bagNumber} · ${quantity(w.amount,s)} withdrawn${if(w.reversedAt!=null)" · reversed" else if(w.bagId==null)" · bag deleted" else ""}")
                        Text("${dateTime(w.time,s)}",style=MaterialTheme.typography.bodySmall)
                        Row {
                            TextButton({correction=w to false},enabled=LocalEditorInteraction.current){Text("Unlink")}
                            if(w.bagId!=null && w.reversedAt==null)TextButton({correction=w to true},enabled=LocalEditorInteraction.current){Text("Reverse withdrawal")}
                        }
                    }
                    requests.forEach { row ->
                        val bag=bags.find{it.bag.id==row.bag}
                        Field("Withdraw bag #${bag?.bag?.number ?: "deleted"} ($unit)",row.text,{ v -> requestsText=encodeWithdrawals(requests.map{if(it.id==row.id)it.copy(text=v) else it}) },true)
                        TextButton({requestsText=encodeWithdrawals(requests.filterNot{it.id==row.id})},enabled=LocalEditorInteraction.current){Text("Remove planned withdrawal")}
                    }
                    Box {
                        TextButton({bagMenu=true},enabled=LocalEditorInteraction.current && !selection.nursingOnly){Text("Add bag withdrawal")}
                        DropdownMenu(bagMenu,{bagMenu=false}) {
                            val available=bags.filter{it.remaining>0 && requests.none{r->r.bag==it.bag.id}}
                            if(available.isEmpty())DropdownMenuItem(text={Text("No available bags; feeding can be saved without Stash")},onClick={bagMenu=false})
                            available.forEach { b ->DropdownMenuItem(text={Text("Bag #${b.bag.number} · ${quantity(b.remaining,s)} available")},onClick={requestsText=encodeWithdrawals(requests+WithdrawalDraft(newId(),b.bag.id,""));bagMenu=false},modifier=Modifier.testTag("feeding-bag-${b.bag.id}"))}
                        }
                    }
                }
                "notes" -> Field("Feeding notes",notes,{notes=it},lines=3)
                "reminder" -> CardBlock {
                    Text("Your next feeding reminder")
                    Toggle("Automatic feeding reminders",autoReminder,{autoReminder=it})
                    Field("Feeding interval (minutes)",minutes,{minutes=it},true)
                    Choices(listOf("Start","End when recorded"),if(referenceName=="START")"Start" else "End when recorded"){referenceName=if(it=="Start")"START" else "END"}
                    Text("Without a recorded end, End uses Start. Choose your own interval; this is not a feeding recommendation.",style=MaterialTheme.typography.bodySmall)
                    Toggle("Set next feeding time",manualReminder,{manualReminder=it})
                    if(manualReminder)SessionTimestamp("Next feeding",reminderTime,s,expanded=="reminder",!busy,{expanded=null},{expanded=if(expanded=="reminder")null else "reminder"},{expanded=null}){reminderTime=it}
                    if(!vm.app.reminders.canScheduleExact())Text("Approximate reminder timing: Android can delay delivery. Precise-alarm access is available in Feeding reminder settings.")
                }
            }
        }
        error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("feeding-validation"))}
        if(existing!=null)TextButton({deleting=true},enabled=!busy){Text("Delete feeding",color=MaterialTheme.colorScheme.error)}
    }
    if(discard)Confirm("Discard feeding changes?","Unsaved feeding details will be lost. Saved stock corrections, if explicitly performed, remain.",{discard=false},close)
    if(future)AlertDialog(onDismissRequest={future=false},title={Text("Feeding time is in the future")},text={Text("This feeding starts or ends in the future. Did you mean to save it this way?")},dismissButton={TextButton({future=false}){Text("Review")}},confirmButton={TextButton({future=false;save()}){Text("Save anyway")}})
    if(deleting)Confirm("Delete feeding permanently?","${dateTime(start,s)} · ${existing?.let{quantity(it.total,s)}}. This removes the intake record. ${links.size} stock withdrawal audits and actual stock deductions are kept; no milk is automatically returned.",{deleting=false},{vm.launch{vm.repo.deleteFeeding(id);vm.app.feedingReminders.restore(vm.app);close()}})
    correction?.let { (w,reverse) ->Confirm(if(reverse)"Reverse stock withdrawal?" else "Unlink stock withdrawal?",
        if(reverse)"Immediately credit ${quantity(w.amount,s)} to bag #${w.bagNumber}, with an auditable correction. Use only to correct milk that was not actually removed; never automatically return leftovers. Feeding consumption will not change. This saved correction remains even if you cancel other draft changes."
        else "Remove the feeding association for bag #${w.bagNumber}. Its stock deduction and audit remain. No milk is returned. This saved action remains even if you cancel other draft changes.",
        {correction=null},{correction=null;vm.launch{if(reverse)vm.repo.reverseFeedingWithdrawal(w.id,true) else vm.repo.unlinkFeedingWithdrawal(w.id,true)}}) }
    pendingSource?.let { next -> Confirm("Remove formula from feeding?","The Formula assignment and profile will be removed on Save. Measured intake and draft values are retained where applicable.",{pendingSource=null},{applySource(next);pendingSource=null}) }
    if(managing)Dialog(onDismissRequest={},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize().systemBarsPadding().testTag("formula-manager")){FormulaManager(vm,{managing=false}){chosen->profileId=chosen;recordedLabel=profiles.find{it.id==chosen}?.name.orEmpty();managing=false}}
    }
}
