package app.pumping

import app.pumping.data.*
import app.pumping.domain.*
import org.junit.Test
import org.junit.Assert.*

class DailyHistoryTest {
    private fun feed(amount:Long=100000,end:Long?=601000)=Feeding(start=1000,end=end,total=amount)
    @Test fun completeFeedingTotalsUseParentAmountsAndSavedTime() {
        val a=feed().copy(source=FeedingSource.MIXED,breastMilk=40000,formula=60000)
        val t=feedingDailyHistory(listOf(a,feed(50000)))
        assertEquals(2,t.count);assertEquals(DailyMetric(1200),t.seconds);assertEquals(DailyMetric(150000),t.volume)
        assertEquals("20 min",dailyDurationText(t.seconds));assertEquals("150 mL",dailyVolumeText(t.volume,"mL"))
    }
    @Test fun partialTimingKeepsKnownSubtotalAndUnknownIsNotZero() {
        val t=feedingDailyHistory(listOf(feed(),feed(end=null)))
        assertEquals("10+ min",dailyDurationText(t.seconds));assertEquals("200 mL",dailyVolumeText(t.volume,"mL"))
        assertEquals("— min",dailyDurationText(feedingDailyHistory(listOf(feed(end=null))).seconds))
    }
    @Test fun unmeasuredNursingAloneHasUnknownVolume() {
        val t=feedingDailyHistory(listOf(feed(0,null).copy(breastfeeding=true)))
        assertEquals(1,t.count);assertEquals(DailyMetric(null,false),t.volume)
        assertEquals("— oz",dailyVolumeText(t.volume,"oz"));assertEquals("— min",dailyDurationText(t.seconds))
    }
    @Test fun knownBottleWithUnknownNursingIsPartialWithinOneRecord() {
        val f=feed(50000).copy(source=FeedingSource.FORMULA,breastfeeding=true)
        assertEquals("50+ mL",dailyVolumeText(feedingDailyHistory(listOf(f)).volume,"mL"))
    }
    @Test fun knownAndUnknownRecordsUsePlusIncludingKnownZero() {
        val unknown=feed(0).copy(breastfeeding=true)
        assertEquals("100+ mL",dailyVolumeText(feedingDailyHistory(listOf(feed(),unknown)).volume,"mL"))
        assertEquals("0+ oz",dailyVolumeText(feedingDailyHistory(listOf(feed(0),unknown)).volume,"oz"))
    }
    @Test fun measuredNursingZeroAndZeroSavedIntervalAreKnown() {
        val f=feed(0,1000).copy(breastfeeding=true,breastfeedingVolume=0)
        val t=feedingDailyHistory(listOf(f));assertEquals(DailyMetric(0),t.volume);assertEquals(DailyMetric(0),t.seconds)
        assertEquals("0 min",dailyDurationText(t.seconds));assertEquals("0 mL",dailyVolumeText(t.volume,"mL"))
    }
    @Test fun measuredNursingAddsToBottleOnceWithoutSummingComponentsAgain() {
        val f=feed().copy(source=FeedingSource.MIXED,breastMilk=40000,formula=60000,breastfeeding=true,breastfeedingVolume=20000)
        assertEquals(DailyMetric(120000),feedingDailyHistory(listOf(f)).volume)
    }
    @Test fun unspecifiedMeasuredSourceRemainsKnownAndStoredBottleZeroIsKnown() {
        assertEquals(DailyMetric(100000),feedingDailyHistory(listOf(feed())).volume)
        assertEquals(DailyMetric(0),feedingDailyHistory(listOf(feed(0))).volume)
    }
    @Test fun pumpUsesActiveSecondsRatherThanElapsedOrPhases() {
        val f=Session(start=1000,end=3601000,activeSeconds=2400,volume=90000,powerStatus=PowerPumpStatus.POWER)
        val t=pumpDailyHistory(listOf(f));assertEquals(1,t.count);assertEquals("40 min",dailyDurationText(t.seconds));assertEquals(DailyMetric(90000),t.volume)
    }
    @Test fun secondsAreSummedBeforeWholeMinuteFormatting() {
        val a=Session(start=1000,end=21000,activeSeconds=20,volume=0)
        assertEquals("1 min",dailyDurationText(pumpDailyHistory(listOf(a,a.copy(activeSeconds=40))).seconds))
        assertEquals("1 min",dailyDurationText(feedingDailyHistory(listOf(feed(end=21000),feed(end=41000))).seconds))
    }
    @Test fun storedPumpZeroHasNoMissingValueSentinel() {
        val t=pumpDailyHistory(listOf(Session(start=1000,end=2000,activeSeconds=0,volume=0)))
        assertEquals(DailyMetric(0),t.seconds);assertEquals("0 oz",dailyVolumeText(t.volume,"oz"))
    }
    @Test fun microlitersAreSummedBeforeConversionAndFormatting() {
        val t=feedingDailyHistory(listOf(feed(1),feed(1),feed(8)))
        assertEquals("0.01 mL",dailyVolumeText(t.volume,"mL"))
        val oz=Volume.parse("24","oz");assertEquals("24 oz",dailyVolumeText(DailyMetric(oz),"oz"))
        // 24oz rounds to709765µL in canonical storage before existing two-decimal display.
        assertEquals("709.77 mL",dailyVolumeText(DailyMetric(oz),"mL"))
    }
    @Test fun midnightAndDstIntervalsUseStoredInstants() {
        val zone=java.time.ZoneId.of("America/Chicago")
        val a=java.time.ZonedDateTime.of(2026,11,1,0,30,0,0,zone).toInstant().toEpochMilli()
        val b=java.time.ZonedDateTime.of(2026,11,1,2,30,0,0,zone).toInstant().toEpochMilli()
        assertEquals("180 min",dailyDurationText(feedingDailyHistory(listOf(Feeding(start=a,end=b,total=1000))).seconds))
        assertEquals("20 min",dailyDurationText(feedingDailyHistory(listOf(Feeding(start=86340000,end=87540000,total=1000))).seconds))
    }
    @Test fun emptyContributionsAndInvalidFeedingIntervalAreUnavailable() {
        assertEquals("— min",dailyDurationText(feedingDailyHistory(emptyList()).seconds))
        assertEquals("— min",dailyDurationText(feedingDailyHistory(listOf(feed(end=0))).seconds))
    }
}
