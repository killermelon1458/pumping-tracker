package app.pumping

import app.pumping.data.*
import app.pumping.domain.*
import java.time.*
import org.junit.Test
import org.junit.Assert.*

class FeedingCalculationsTest {
    private val zone=ZoneId.of("America/Chicago")
    private val day=LocalDate.of(2026,11,1)
    private fun f(total:Long,source:FeedingSource=FeedingSource.UNKNOWN,bm:Long?=null,fm:Long?=null)=Feeding(start=day.atStartOfDay(zone).toInstant().toEpochMilli(),total=total,source=source,breastMilk=bm,formula=fm)
    @Test fun totalsUseConsumedParentsNotWithdrawalsAndKeepUnknownSeparate(){
        val rows=listOf(f(100000),f(50000,FeedingSource.BREAST_MILK),f(60000,FeedingSource.FORMULA),f(40000,FeedingSource.MIXED,10000,30000))
        val t=feedingTotals(rows+rows[0],day,zone);assertEquals(4,t.count);assertEquals(250000,t.consumed);assertEquals(60000,t.breastMilk);assertEquals(90000,t.formula);assertEquals(100000,t.unspecified);assertEquals(62500L,t.average!!.toLong())
    }
    @Test fun emptyZeroAndLocalDateBoundariesStayDefined(){
        assertNull(feedingTotals(emptyList(),day,zone).average)
        val midnight=day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val rows=listOf(f(0),f(1000).copy(start=midnight-1),f(5000).copy(start=midnight))
        assertEquals(2,feedingTotals(rows,day,zone).count);assertEquals(1000,feedingTotals(rows,day,zone).consumed)
        assertEquals(5000,feedingTotals(rows,day.plusDays(1),zone).consumed)
    }
    @Test fun startEndFallbackAndNotificationUseActualDeliveryTime(){
        val f=Feeding(start=1000,end=1201000,total=10000)
        assertEquals(1000,feedingReferenceTime(f,PumpReference.START));assertEquals(1201000,feedingReferenceTime(f,PumpReference.END))
        assertEquals(1000,feedingReferenceTime(f.copy(end=null),PumpReference.END))
        assertEquals("Last feeding 3h 20m ago",feedingNotificationText(listOf(f),PumpReference.START,12001000))
        assertEquals("Last feeding 3h ago",feedingNotificationText(listOf(f),PumpReference.END,12001000))
        assertEquals("No previous feeding recorded.",feedingNotificationText(listOf(f.copy(start=99999999)),PumpReference.START,1000))
    }
}
