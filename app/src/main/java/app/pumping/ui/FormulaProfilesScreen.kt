package app.pumping.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pumping.PumpViewModel
import app.pumping.data.*

@Composable
fun FormulaSelector(profiles: List<FormulaProfile>, selected: String?, original: String?, change: (String?) -> Unit) {
    var menu by remember {mutableStateOf(false)}
    val profile=profiles.find{it.id==selected}
    Box {
        OutlinedButton({menu=true},Modifier.fillMaxWidth().testTag("formula-selector"),enabled=LocalEditorInteraction.current) {
            Text(profile?.let{it.name+if(it.archived)" (archived)" else ""} ?: "Unspecified formula")
        }
        DropdownMenu(menu,{menu=false}) {
            DropdownMenuItem(text={Text("Unspecified formula")},onClick={change(null);menu=false},modifier=Modifier.testTag("formula-none"))
            profiles.filter{!it.archived || it.id==original}.forEach { p ->
                DropdownMenuItem(text={Text(p.name+if(p.archived)" (archived)" else "")},onClick={change(p.id);menu=false},modifier=Modifier.testTag("formula-option-${p.id}"))
            }
        }
    }
}

@Composable
fun FormulaManager(vm: PumpViewModel, close: () -> Unit, choose: ((String) -> Unit)? = null) {
    val profiles by vm.formulas.collectAsStateWithLifecycle()
    var adding by rememberSaveable{mutableStateOf(false)}
    var editing by rememberSaveable{mutableStateOf<String?>(null)}
    if(adding || editing!=null) {
        val p=profiles.find{it.id==editing}
        if(adding || p!=null) FormulaProfileEditor(vm,p){adding=false;editing=null}
        else Text("Loading formula…")
        return
    }
    BackHandler(onBack=close)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){TextButton(close){Text("Back")};TextButton({adding=true}){Text("Add formula")}}
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Heading("My Formulas")
            Text("Names recorded on feedings stay unchanged when profiles are renamed or archived.")
            if(profiles.isEmpty())Text("No formulas yet. Only a name is required.")
            for(archived in listOf(false,true)) {
                val list=profiles.filter{it.archived==archived}
                if(list.isNotEmpty())Text(if(archived)"Archived formulas" else "Active formulas")
                list.forEach { p -> CardBlock {
                    Text(p.name,style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("formula-profile-${p.id}"))
                    if(p.brand.isNotBlank() || p.variant.isNotBlank())Text(listOf(p.brand,p.variant).filter{it.isNotBlank()}.joinToString(" · "))
                    Row {
                        TextButton({editing=p.id}){Text("Edit")}
                        TextButton({vm.launch{vm.repo.archiveFormula(p.id,!p.archived)}},Modifier.testTag("formula-archive-${p.id}")){Text(if(p.archived)"Restore" else "Archive")}
                        if(choose!=null && !p.archived)TextButton({choose(p.id)}){Text("Use")}
                    }
                } }
            }
        }
    }
}

@Composable
private fun FormulaProfileEditor(vm: PumpViewModel, existing: FormulaProfile?, close: () -> Unit) {
    val id=rememberSaveable{existing?.id ?: newId()}
    var name by rememberSaveable{mutableStateOf(existing?.name ?: "")}
    var brand by rememberSaveable{mutableStateOf(existing?.brand ?: "")}
    var variant by rememberSaveable{mutableStateOf(existing?.variant ?: "")}
    var notes by rememberSaveable{mutableStateOf(existing?.notes ?: "")}
    var details by rememberSaveable{mutableStateOf(existing?.let{it.brand.isNotBlank() || it.variant.isNotBlank() || it.notes.isNotBlank()} ?: false)}
    var discard by remember{mutableStateOf(false)};var deleting by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)}
    val initial=remember{listOf(existing?.name ?: "",existing?.brand ?: "",existing?.variant ?: "",existing?.notes ?: "")}
    fun closeDraft(){if(listOf(name,brand,variant,notes)==initial)close() else discard=true}
    BackHandler{closeDraft()}
    EditorLayout(if(existing==null)"Add Formula" else "Edit Formula",{closeDraft()},{
        busy=true;vm.launch{try{vm.repo.saveFormula((existing ?: FormulaProfile(id=id,name=name.trim())).copy(name=name.trim(),brand=brand.trim(),variant=variant.trim(),notes=notes));close()}finally{busy=false}}
    },!busy && name.isNotBlank()) {
        Field("Formula name",name,{name=it})
        TextButton({details=!details}){Text(if(details)"Hide optional details" else "Optional formula details")}
        if(details)CardBlock {Field("Formula brand (optional)",brand,{brand=it});Field("Variant (optional)",variant,{variant=it});Field("Formula notes (optional)",notes,{notes=it},lines=3)}
        if(existing!=null)TextButton({deleting=true}){Text("Delete formula profile",color=MaterialTheme.colorScheme.error)}
    }
    if(discard)Confirm("Discard formula changes?","Unsaved formula details will be lost.",{discard=false},close)
    if(deleting)Confirm("Delete formula profile?","Historical feedings keep their recorded formula names and consumed amounts. The profile will not be offered for new feedings.",{deleting=false},{vm.launch{vm.repo.deleteFormula(id);close()}})
}
