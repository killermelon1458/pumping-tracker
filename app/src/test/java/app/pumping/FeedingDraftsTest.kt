package app.pumping

import app.pumping.data.*
import app.pumping.domain.*
import org.junit.Test
import org.junit.Assert.*
import java.time.*

class FeedingDraftsTest {
    @Test fun allSourceCombinationsAndExclusiveUnspecified(){
        for(mask in 0..7){val s=FeedingSelection(mask and 1!=0,mask and 2!=0,mask and 4!=0)
            assertEquals(mask==0,s.unspecified);assertEquals(FeedingSelection(),s.toggle("Not specified"))
            assertEquals(s,s.toggle("Breastfeeding").toggle("Breastfeeding"))
            assertEquals(mask==2,s.nursingOnly)
        }
    }
    @Test fun totalFirstThenMilkCalculatesFormula(){val a=BottleAmounts().edit(BottleField.TOTAL,"30","mL",true).edit(BottleField.MILK,"15","mL",true);assertEquals("15",a.formula);assertEquals(listOf(BottleField.TOTAL,BottleField.MILK),a.history)}
    @Test fun componentsFirstCalculateTotalAndAggregateUsesIntegers(){val a=BottleAmounts().edit(BottleField.MILK,"15.001","mL",true).edit(BottleField.FORMULA,"14.999","mL",true);assertEquals("30",a.total)}
    @Test fun allSixDistinctAuthorityPairs(){
        for(a in BottleField.entries)for(b in BottleField.entries.filter{it!=a}) {
            val amounts=BottleAmounts("30","10","20").edit(a,if(a==BottleField.TOTAL)"30" else "10","mL",true).edit(b,if(b==BottleField.TOTAL)"30" else "10","mL",true)
            assertEquals(listOf(a,b),amounts.history);assertEquals(Volume.parse(amounts.total,"mL"),Volume.parse(amounts.milk,"mL")+Volume.parse(amounts.formula,"mL"))
        }
    }
    @Test fun editingTotalPreservesMostRecentComponent(){
        val a=BottleAmounts().edit(BottleField.MILK,"10","mL",true).edit(BottleField.FORMULA,"20","mL",true).edit(BottleField.TOTAL,"40","mL",true)
        assertEquals("20",a.formula);assertEquals("20",a.milk)
        val b=a.edit(BottleField.TOTAL,"50","mL",true);assertEquals("20",b.formula);assertEquals("30",b.milk)
    }
    @Test fun impossibleRemainderDoesNotOverwriteAuthority(){val a=BottleAmounts().edit(BottleField.TOTAL,"10","mL",true).edit(BottleField.MILK,"15","mL",true);assertEquals("10",a.total);assertEquals("15",a.milk);assertNotNull(a.error);assertEquals("",a.formula)}
    @Test fun incompleteTextKeepsDraftAndHistory(){val a=BottleAmounts().edit(BottleField.TOTAL,"30","mL",true);for(text in listOf("",".","-","not a number")){val b=a.edit(BottleField.MILK,text,"mL",true);assertEquals(text,b.milk);assertEquals(a.history,b.history);assertEquals("",b.formula)}}
    @Test fun ounceArithmeticAndRepeatedConversionsRoundTripMicroliters(){
        var a=BottleAmounts().edit(BottleField.TOTAL,"3","oz",true).edit(BottleField.MILK,"1","oz",true)
        val total=Volume.parse(a.total,"oz");val milk=Volume.parse(a.milk,"oz");val formula=Volume.parse(a.formula,"oz")
        repeat(20){a=a.copy(total=Volume.convertInput(a.total,"oz","mL"),milk=Volume.convertInput(a.milk,"oz","mL"),formula=Volume.convertInput(a.formula,"oz","mL"));a=a.copy(total=Volume.convertInput(a.total,"mL","oz"),milk=Volume.convertInput(a.milk,"mL","oz"),formula=Volume.convertInput(a.formula,"mL","oz"))}
        assertEquals(total,Volume.parse(a.total,"oz"));assertEquals(milk,Volume.parse(a.milk,"oz"));assertEquals(formula,Volume.parse(a.formula,"oz"));assertEquals(total,milk+formula)
    }
    @Test fun startOnlyDoesNotInventEnd(){val t=FeedingTiming(100000);assertNull(t.end);assertNull(t.seconds);assertNull(t.edit(TimeField.START,200000).end)}
    @Test fun durationFirstUsesStartAndEndFirstCanThenUseDuration(){
        assertEquals(1300000L,FeedingTiming(100000).edit(TimeField.DURATION,1200).end)
        val endFirst=FeedingTiming(2000000).edit(TimeField.END,1000000);assertNull(endFirst.seconds)
        val done=endFirst.edit(TimeField.DURATION,600);assertEquals(400000L,done.start);assertEquals(1000000L,done.end)
    }
    @Test fun completeTimingFollowsOrdinaryAuthority(){
        val initial=FeedingTiming(1000000,2200000)
        for(a in TimeField.entries)for(b in TimeField.entries.filter{it!=a}){
            var f=initial;var q=QuickLogTiming(initial.start,initial.end!!,initial.seconds!!)
            for(field in listOf(a,b,a,b)){val value=when(field){TimeField.START->900000L;TimeField.END->2400000L;TimeField.DURATION->900L};f=f.edit(field,value);q=q.edit(field,value);assertEquals(q.start,f.start);assertEquals(q.end,f.end);assertEquals(q.seconds,f.seconds);assertEquals(q.history,f.history)}
        }
    }
    @Test fun existingMillisecondTimesNotChangedByInitialization(){val t=FeedingTiming(1000001,1200999);assertEquals(1000001L,t.start);assertEquals(1200999L,t.end);assertEquals(listOf(TimeField.END,TimeField.DURATION),t.history)}
    @Test fun midnightAndDstUseActualElapsedTime(){
        val zone=ZoneId.of("America/Chicago");val start=ZonedDateTime.of(2026,3,8,1,30,0,0,zone).toInstant().toEpochMilli()
        val t=FeedingTiming(start).edit(TimeField.DURATION,3600);assertEquals(3,Instant.ofEpochMilli(t.end!!).atZone(zone).hour)
        val midnight=LocalDate.of(2026,11,25).atStartOfDay(zone).toInstant().toEpochMilli();val m=FeedingTiming(midnight-600000).edit(TimeField.DURATION,1200);assertEquals(LocalDate.of(2026,11,25),dayOf(m.end!!,zone))
    }
    @Test fun knownAndUnknownNursingTotalsAreDistinct(){
        val day=LocalDate.now();val time=day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val rows=listOf(Feeding(start=time,total=0,breastfeeding=true),Feeding(start=time,total=20000,source=FeedingSource.FORMULA,breastfeeding=true),Feeding(start=time,total=0,breastfeeding=true,breastfeedingVolume=0),Feeding(start=time,total=0,breastfeeding=true,breastfeedingVolume=30000),Feeding(start=time,total=10000))
        val t=feedingTotals(rows,day);assertEquals(5,t.count);assertEquals(60000L,t.consumed);assertEquals(30000L,t.bottle);assertEquals(30000L,t.nursing);assertEquals(2,t.unknownNursing);assertEquals(10000L,t.unspecified);assertEquals(4,t.measuredCount)
    }
    @Test fun timestampEditsAndRevertsPreserveMillisecondSpan() {
        val original=FeedingTiming(1000001,1200999)
        val moved=original.edit(TimeField.START,original.start+86400000)
        assertEquals(original.end!!-original.start,moved.end!!-moved.start)
        val reverted=moved.edit(TimeField.START,original.start);assertEquals(original.start,reverted.start);assertEquals(original.end,reverted.end)
        val endEdit=original.edit(TimeField.END,original.end+86400000).edit(TimeField.END,original.end);assertEquals(original.start,endEdit.start);assertEquals(original.end,endEdit.end)
    }

}
