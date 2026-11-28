package app.pumping.domain

import app.pumping.data.*
import java.time.LocalDate
import java.time.ZoneId

fun latestFeeding(records: List<Feeding>, now: Long) = records.filter { it.start <= now }.maxWithOrNull(compareBy<Feeding>{it.start}.thenBy{it.id})
fun feedingReferenceTime(f: Feeding, reference: PumpReference) = if(reference==PumpReference.END) f.end ?: f.start else f.start
fun feedingNotificationText(records: List<Feeding>, reference: PumpReference, now: Long): String {
    val last=latestFeeding(records,now) ?: return "No previous feeding recorded."
    val at=feedingReferenceTime(last,reference)
    if(at>now)return "Last feeding has a future recorded end."
    return "Last feeding ${pumpElapsedText(now-at)} ago"
}
data class FeedingTotals(val count:Int,val consumed:Long,val breastMilk:Long,val formula:Long,val unspecified:Long,
    val bottle:Long,val nursing:Long,val unknownNursing:Int,val measuredCount:Int) {
    val average: java.math.BigDecimal? get()=if(measuredCount==0)null else java.math.BigDecimal(consumed).divide(java.math.BigDecimal(measuredCount),6,java.math.RoundingMode.HALF_UP)
}
fun feedingMeasured(f:Feeding)=f.total+(f.breastfeedingVolume ?: 0L)
fun feedingMethod(f:Feeding)=listOfNotNull(
    if(f.source in listOf(FeedingSource.BREAST_MILK,FeedingSource.MIXED))"Breast milk" else null,
    if(f.breastfeeding)"Breastfeeding" else null,
    if(f.source in listOf(FeedingSource.FORMULA,FeedingSource.MIXED))"Formula" else null
).joinToString(" + ").ifEmpty{"Not specified"}
fun feedingTotals(records:List<Feeding>,day:LocalDate,zone:ZoneId=ZoneId.systemDefault()):FeedingTotals {
    val rows=records.distinctBy{it.id}.filter{dayOf(it.start,zone)==day}
    return FeedingTotals(rows.size,rows.sumOf(::feedingMeasured),rows.sumOf{when(it.source){FeedingSource.BREAST_MILK->it.total;FeedingSource.MIXED->it.breastMilk ?: 0;else->0}},
        rows.sumOf{when(it.source){FeedingSource.FORMULA->it.total;FeedingSource.MIXED->it.formula ?: 0;else->0}},rows.filter{it.source==FeedingSource.UNKNOWN && !it.breastfeeding}.sumOf{it.total},
        rows.sumOf{it.total},rows.sumOf{it.breastfeedingVolume ?: 0},rows.count{it.breastfeeding && it.breastfeedingVolume==null},rows.count{!it.breastfeeding || it.breastfeedingVolume!=null || it.total>0})
}
