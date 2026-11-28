package app.pumping

import androidx.compose.foundation.layout.*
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
        for(i in 1..3)compose.onNodeWithTag("daily-header-feeding-$day-separator-$i").assertTextEquals("·")
    }
    @Test fun missingPartialAndZeroNeverRemoveSlotsOrUnits() {
        var metric by mutableStateOf(DailyMetric(null,false))
        compose.setContent{PumpingTheme(false){DailyHistoryHeader(day,DailyHistoryTotals(6,metric,metric),true,Settings(displayUnit="mL"))}}
        compose.onNodeWithText("— min").assertExists();compose.onNodeWithText("— mL").assertExists()
        compose.runOnIdle{metric=DailyMetric(0)};compose.onNodeWithText("0 min").assertExists();compose.onNodeWithText("0 mL").assertExists()
        compose.runOnIdle{metric=DailyMetric(540000,false)};compose.onNodeWithText("9000+ min").assertExists();compose.onNodeWithText("540+ mL").assertExists()
    }
    @Test fun equalColumnsWrapLargeValuesInBothThemesAndLargeFonts() {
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
            bounds.forEach{assertEquals(bounds.first().width,it.width,1f)}
            bounds.zipWithNext().forEach{(a,b)->assertTrue(a.right<b.left)}
            for(field in fields) {
                field.assertIsDisplayed()
                val layouts=mutableListOf<TextLayoutResult>();field.performSemanticsAction(SemanticsActions.GetTextLayoutResult){it(layouts)}
                assertTrue(layouts.isNotEmpty());assertFalse(layouts.single().hasVisualOverflow)
            }
            for(i in 1..3)compose.onNodeWithTag("daily-header-feeding-$day-separator-$i").assertIsDisplayed()
        }
    }
}
