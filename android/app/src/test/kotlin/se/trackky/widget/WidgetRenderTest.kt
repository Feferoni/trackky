package se.trackky.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WidgetRenderTest {
    private val items =
        listOf(
            WidgetItem("a", "Coffee", 0, 0xFF1E88E5.toInt(), 3),
            WidgetItem("b", "Tea", 0, 0xFFFFEB3B.toInt(), 0),
        )

    @Test
    fun rendersNameCountAndAccessibleDescription() =
        runGlanceAppWidgetUnitTest {
            setContext(ApplicationProvider.getApplicationContext())
            setAppWidgetSize(DpSize(250.dp, 120.dp))
            provideComposable { WidgetContent(items) }
            onNode(hasText("Coffee")).assertExists()
            onNode(hasText("3")).assertExists()
            onNode(hasContentDescription("Tea, 0 entries today. Tap to log one.")).assertExists()
        }

    @Test
    fun emptyShowsMessage() =
        runGlanceAppWidgetUnitTest {
            setContext(ApplicationProvider.getApplicationContext())
            setAppWidgetSize(DpSize(250.dp, 120.dp))
            provideComposable { WidgetContent(emptyList()) }
            onNode(hasText("No trackers selected")).assertExists()
        }

    @Test
    fun columnsFollowWidth() {
        assertEquals(1, columnsFor(60.dp))
        assertEquals(2, columnsFor(180.dp))
        assertEquals(4, columnsFor(360.dp))
    }
}
