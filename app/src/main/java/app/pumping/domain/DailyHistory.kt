package app.pumping.domain

import app.pumping.data.Feeding
import app.pumping.data.Session

/** A known subtotal may be incomplete, including within one combined bottle/nursing record. */
data class DailyMetric(val value:Long?,val complete:Boolean=value!=null)
data class DailyHistoryTotals(val count:Int,val seconds:DailyMetric,val volume:DailyMetric)

private fun combineDailyMetrics(values:List<DailyMetric>):DailyMetric {
    val known=values.mapNotNull{it.value}
    return DailyMetric(if(known.isEmpty())null else known.fold(0L,Math::addExact),values.isNotEmpty() && values.all{it.value!=null && it.complete})
}
fun pumpDailyHistory(rows:List<Session>)=DailyHistoryTotals(rows.size,
    combineDailyMetrics(rows.map{DailyMetric(it.activeSeconds)}),combineDailyMetrics(rows.map{DailyMetric(it.volume)}))
fun feedingDailyHistory(rows:List<Feeding>)=DailyHistoryTotals(rows.size,
    combineDailyMetrics(rows.map{f->DailyMetric(f.end?.takeIf{it>=f.start}?.let{(it-f.start)/1000})}),
    combineDailyMetrics(rows.map{f->
        val unknownNursing=f.breastfeeding && f.breastfeedingVolume==null
        DailyMetric(if(unknownNursing && f.total==0L)null else feedingMeasured(f),!unknownNursing)
    }))

fun dailyDurationText(metric:DailyMetric)=dailyMetricText(metric,metric.value?.let{(it/60).toString()},"min")
fun dailyVolumeText(metric:DailyMetric,unit:String)=dailyMetricText(metric,metric.value?.let{Volume.format(it,unit)},unit)
private fun dailyMetricText(metric:DailyMetric,number:String?,unit:String)=
    "${number ?: "—"}${if(number!=null && !metric.complete)"+" else ""} $unit"
