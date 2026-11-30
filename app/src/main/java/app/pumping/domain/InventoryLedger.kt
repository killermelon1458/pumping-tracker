package app.pumping.domain

import app.pumping.data.*

/** Same-millisecond operations are one indistinguishable timestamp group; order cannot invent stock. */
fun validateInventoryLedger(bag:Bag,moves:List<Movement>,allowReturns:Boolean=true,allowCorrections:Boolean=true) {
    require(moves.all{it.bagId==bag.id}) { "Inventory bag mismatch" }
    require(moves.count{it.kind=="ADD"}==1 && moves.single{it.kind=="ADD"}.delta==bag.initial) { "Invalid addition ledger" }
    moves.forEach { m -> require(m.time>=bag.stored && when(m.kind) {
        "ADD" -> m.delta>0
        "TRANSFER" -> m.delta==0L
        "RETURN" -> allowReturns && m.delta>0
        "CORRECTION" -> allowCorrections && m.delta>0
        "Feeding","Donation","Other","Discard" -> m.delta<0
        else -> false
    }) { "Invalid inventory transaction" } }
    var balance=0L
    for(group in moves.groupBy{it.time}.toSortedMap().values) {
        group.forEach { balance=Math.addExact(balance,it.delta) }
        require(balance in 0..bag.initial) { "Inventory timeline would exceed available stock" }
    }
}

data class InventorySummary(val added:Long,val withdrawn:Long,val corrections:Long) {
    val net get()=added-withdrawn+corrections
}
fun inventorySummary(moves:List<Movement>)=InventorySummary(moves.filter{it.kind=="ADD"}.sumOf{it.delta},-moves.filter{it.delta<0}.sumOf{it.delta},moves.filter{it.kind in listOf("RETURN","CORRECTION")}.sumOf{it.delta})
fun inventoryKindLabel(kind:String)=if(kind in listOf("RETURN","CORRECTION"))"Withdrawal correction" else kind
