package app.pumping

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.*
import app.pumping.data.*
import app.pumping.ui.*
import org.junit.*
import org.junit.Assert.*

class FeedingHistoryLayoutTest {
    @get:Rule val compose=createComposeRule()
    @Test fun narrowLargeFontHistoryAndActionsStayInsideScreen() {
        val now=System.currentTimeMillis();val f=Feeding(start=now-60000,total=90000,breastfeeding=true,notes="Synthetic accessibility record")
        compose.setContent {
            val density=LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,1.6f)) {
                PumpingTheme(false){Box(Modifier.width(280.dp)){FeedingScreen(listOf(f),Settings(),now,{},{},{})}}
            }
        }
        for(tag in listOf("set-feeding-reminder","log-feeding","feeding-${f.id}")) {
            compose.onNodeWithTag("feeding-history").performScrollToNode(hasTestTag(tag))
            val bounds=compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue(bounds.width<=280.dp);compose.onNodeWithTag(tag).assertIsDisplayed()
        }
        compose.onNodeWithText("Synthetic accessibility record").assertExists()
    }
}
