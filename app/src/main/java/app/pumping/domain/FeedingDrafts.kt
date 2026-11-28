package app.pumping.domain

import app.pumping.data.FeedingSource

/** UNKNOWN is exclusive; nursing is independent of the measured bottle classification. */
data class FeedingSelection(val milk:Boolean=false,val nursing:Boolean=false,val formula:Boolean=false) {
    val unspecified get()=!milk && !nursing && !formula
    val nursingOnly get()=nursing && !milk && !formula
    val source get()=when {milk && formula->FeedingSource.MIXED;milk->FeedingSource.BREAST_MILK;formula->FeedingSource.FORMULA;else->FeedingSource.UNKNOWN}
    fun toggle(label:String)=when(label) {
        "Not specified"->FeedingSelection()
        "Breast milk"->copy(milk=!milk)
        "Breastfeeding"->copy(nursing=!nursing)
        "Formula"->copy(formula=!formula)
        else->error("Unknown feeding selection")
    }
}

enum class BottleField { TOTAL, MILK, FORMULA }
/** Text drafts remain independent of canonical calculations; only valid manual edits change authority. */
data class BottleAmounts(val total:String="",val milk:String="",val formula:String="",val history:List<BottleField> = emptyList(),val error:String?=null) {
    fun text(field:BottleField)=when(field){BottleField.TOTAL->total;BottleField.MILK->milk;BottleField.FORMULA->formula}
    private fun put(field:BottleField,text:String)=when(field){BottleField.TOTAL->copy(total=text);BottleField.MILK->copy(milk=text);BottleField.FORMULA->copy(formula=text)}
    fun edit(field:BottleField,text:String,unit:String,mixed:Boolean):BottleAmounts {
        var next=put(field,text).copy(error=null)
        if(runCatching{Volume.parse(text,unit)}.isFailure)return next
        val recent=(history.filterNot{it==field}+field).takeLast(2)
        next=next.copy(history=recent)
        return if(mixed)next.reconcile(unit) else next
    }
    fun reconcile(unit:String):BottleAmounts {
        val next=this
        val recent=history
        if(recent.size<2)return next
        val values=recent.map { runCatching{Volume.parse(next.text(it),unit)}.getOrNull() ?: return next }
        val calculated=BottleField.entries.single{it !in recent}
        val result=if(calculated==BottleField.TOTAL)Math.addExact(values[0],values[1]) else {
            val t=recent.indexOf(BottleField.TOTAL)
            values[t]-values[1-t]
        }
        if(result !in 0..Volume.MAX)return next.copy(error="Component cannot exceed total consumed")
        return next.put(calculated,Volume.format(result,unit,5))
    }
}

/** Unknown End/duration stay unknown until a timestamp or duration is explicitly supplied. */
data class FeedingTiming(val start:Long,val end:Long?=null,val seconds:Long?=end?.let{(it-start)/1000},
    val history:List<TimeField> = if(end==null)listOf(TimeField.START) else listOf(TimeField.END,TimeField.DURATION)) {
    fun edit(field:TimeField,value:Long):FeedingTiming {
        require(field!=TimeField.DURATION || value>0){"Duration must be positive"}
        val recent=(history.filterNot{it==field}+field).takeLast(2)
        var a=if(field==TimeField.START)value else start
        var b=if(field==TimeField.END)value else end
        var d=if(field==TimeField.DURATION)value else seconds
        val millis=d?.let { seconds ->
            if(field!=TimeField.DURATION && end!=null && end>=start && (end-start)/1000==seconds)end-start
            else Math.multiplyExact(seconds,1000)
        }
        if(recent.size==2)when(TimeField.entries.single{it !in recent}) {
            TimeField.START->if(b!=null && millis!=null)a=Math.subtractExact(b,millis)
            TimeField.END->if(millis!=null)b=Math.addExact(a,millis)
            TimeField.DURATION->d=b?.let{if(it>=a)(it-a)/1000 else null}
        }
        require(a in 0..253402300799999L && (b==null || b in 0..253402300799999L)){"Invalid feeding time"}
        return FeedingTiming(a,b,d,recent)
    }
}
