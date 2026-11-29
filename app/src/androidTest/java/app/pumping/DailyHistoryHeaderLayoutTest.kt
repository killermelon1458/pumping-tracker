package app.pumping

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.*
import app.pumping.data.Settings
import app.pumping.domain.*
import app.pumping.ui.*
import org.junit.*
import org.junit.Assert.*
import java.time.LocalDate

class DailyHistoryHeaderLayoutTest {
    @get:Rule val compose=createComposeRule()
    private val day=LocalDate.of(2026,11,28)
    @Test fun singularPluralAndAllFourFieldsStayVisible() {
        var count by mutableIntStateOf(1);var feeding by mutableStateOf(false)
        compose.setContent{PumpingTheme(true){DailyHistoryHeader(day,DailyHistoryTotals(count,DailyMetric(6900),DailyMetric(Volume.parse("25.4","oz"))),feeding,Settings())}}
        compose.onNodeWithText("Sat 28 Nov").assertExists();compose.onNodeWithText("1 pump").assertExists();compose.onNodeWithText("115 min").assertExists();compose.onNodeWithText("25.4 oz").assertExists()
        compose.runOnIdle{count=5};compose.onNodeWithText("5 pumps").assertExists()
        compose.runOnIdle{feeding=true;count=1};compose.onNodeWithText("1 feed").assertExists()
        compose.runOnIdle{count=6};compose.onNodeWithText("6 feeds").assertExists()
        compose.onNodeWithText("·",substring=false).assertDoesNotExist()
    }
    @Test fun missingPartialAndZeroNeverRemoveSlotsOrUnits() {
        var metric by mutableStateOf(DailyMetric(null,false))
        compose.setContent{PumpingTheme(false){DailyHistoryHeader(day,DailyHistoryTotals(6,metric,metric),true,Settings(displayUnit="mL"))}}
        compose.onNodeWithText("— min").assertExists();compose.onNodeWithText("— mL").assertExists()
        compose.runOnIdle{metric=DailyMetric(0)};compose.onNodeWithText("0 min").assertExists();compose.onNodeWithText("0 mL").assertExists()
        compose.runOnIdle{metric=DailyMetric(540000,false)};compose.onNodeWithText("9000+ min").assertExists();compose.onNodeWithText("540+ mL").assertExists()
    }
    @Test fun naturalFieldsFallbackWithoutOverflowInBothThemesAndLargeFonts() {
        var dark by mutableStateOf(true);var scale by mutableFloatStateOf(1f)
        compose.setContent {
            val density=LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,scale)) {
                PumpingTheme(dark){Box(Modifier.width(248.dp)){DailyHistoryHeader(day,DailyHistoryTotals(1234567890,DailyMetric(123456789000000,false),DailyMetric(123456789000000,false)),true,Settings(displayUnit="mL"))}}
            }
        }
        for(theme in listOf(true,false))for(font in listOf(1f,1.6f,2f)) {
            compose.runOnIdle{dark=theme;scale=font}
            val fields=listOf("date","count","duration","volume").map {name->compose.onNodeWithTag("daily-header-feeding-$day-$name")}
            val bounds=fields.map{it.fetchSemanticsNode().boundsInRoot}
            bounds.forEach{assertTrue(it.width>0)}
            bounds.zipWithNext().forEach{(a,b)->assertTrue(b.top>a.top || a.right<=b.left)}
            for(field in fields) {
                field.assertIsDisplayed()
                val layouts=mutableListOf<TextLayoutResult>();field.performSemanticsAction(SemanticsActions.GetTextLayoutResult){it(layouts)}
                assertTrue(layouts.isNotEmpty());assertFalse("${layouts.single().layoutInput.text.text}: size=${layouts.single().size}, constraints=${layouts.single().layoutInput.constraints}, widthOverflow=${layouts.single().didOverflowWidth}, heightOverflow=${layouts.single().didOverflowHeight}",layouts.single().hasVisualOverflow)
            }
            compose.onNodeWithText("·",substring=false).assertDoesNotExist()
            val dateLayouts=mutableListOf<TextLayoutResult>()
            fields.first().performSemanticsAction(SemanticsActions.GetTextLayoutResult){it(dateLayouts)}
            assertEquals(1,dateLayouts.single().lineCount)
        }
    }
    @Test fun normalWidthsUseOneCompactLineAndDistributeSpareSpace() {
        var width by mutableStateOf(328.dp);var dark by mutableStateOf(true);var feeding by mutableStateOf(false)
        compose.setContent{PumpingTheme(dark){Box(Modifier.width(width)){DailyHistoryHeader(day,DailyHistoryTotals(5,DailyMetric(6900),DailyMetric(Volume.parse("25.4","oz"))),feeding,Settings())}}}
        for(w in listOf(288.dp,328.dp,379.dp))for(theme in listOf(true,false))for(kind in listOf(false,true)) {
            compose.runOnIdle{width=w;dark=theme;feeding=kind}
            val id="daily-header-${if(kind)"feeding" else "pump"}-$day"
            val fields=listOf("date","count","duration","volume").map{compose.onNodeWithTag("$id-$it")}
            val bounds=fields.map{it.fetchSemanticsNode().boundsInRoot}
            bounds.forEach{assertEquals(bounds.first().top,it.top,1f)}
            val gaps=bounds.zipWithNext().map{(a,b)->b.left-a.right}
            gaps.forEach{assertTrue(it>0);assertEquals(gaps.first(),it,1f)}
            for(field in fields){val layouts=mutableListOf<TextLayoutResult>();field.performSemanticsAction(SemanticsActions.GetTextLayoutResult){it(layouts)};assertEquals(1,layouts.single().lineCount);assertFalse("${layouts.single().layoutInput.text.text}: size=${layouts.single().size}, constraints=${layouts.single().layoutInput.constraints}, widthOverflow=${layouts.single().didOverflowWidth}, heightOverflow=${layouts.single().didOverflowHeight}",layouts.single().hasVisualOverflow)}
            assertTrue(compose.onNodeWithTag(id).getUnclippedBoundsInRoot().height<=24.dp)
            assertNotEquals(bounds.first().width,bounds.last().width)
        }
    }

    @Test fun accessibilityFallbackKeepsDateOnOneLineWithoutShrinkingText() {
        var dark by mutableStateOf(true)
        compose.setContent {
            val density=LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,2f)) {
                PumpingTheme(dark){Surface(color=MaterialTheme.colorScheme.background){Column(Modifier.fillMaxSize().padding(16.dp)) {
                    Box(Modifier.width(248.dp)){DailyHistoryHeader(day,DailyHistoryTotals(6,DailyMetric(5100),DailyMetric(Volume.parse("24","oz"))),true,Settings())}
                }}}
            }
        }
        for(theme in listOf(true,false)) {
            compose.runOnIdle{dark=theme}
            val fields=listOf("date","count","duration","volume").map{compose.onNodeWithTag("daily-header-feeding-$day-$it")}
            val bounds=fields.map{it.fetchSemanticsNode().boundsInRoot}
            assertTrue(bounds.map{it.top}.distinct().size>1)
            fields.forEach{field->val layouts=mutableListOf<TextLayoutResult>();field.performSemanticsAction(SemanticsActions.GetTextLayoutResult){it(layouts)};assertEquals(1,layouts.single().lineCount);assertFalse("${layouts.single().layoutInput.text.text}: size=${layouts.single().size}, constraints=${layouts.single().layoutInput.constraints}, widthOverflow=${layouts.single().didOverflowWidth}, heightOverflow=${layouts.single().didOverflowHeight}",layouts.single().hasVisualOverflow);field.assertIsDisplayed()}
            compose.onNodeWithText("24 oz").assertExists();compose.onNodeWithText("85 min").assertExists()
            compose.waitForIdle();Thread.sleep(250)
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/Download/pumping155-accessibility-${if(theme)"dark" else "light"}.png").use{android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()}
        }
    }

}
