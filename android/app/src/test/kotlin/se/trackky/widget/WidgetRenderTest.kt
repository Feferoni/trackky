package se.trackky.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.flowOf
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@RunWith(RobolectricTestRunner::class)
class WidgetRenderTest {
    private val model =
        WidgetModel.Tracker(
            "a",
            "Coffee",
            0,
            0xFF1E88E5.toInt(),
            7,
            OffsetDateTime.parse("2026-06-01T12:34:00+02:00"),
        )

    @Test
    fun oneByOne_showsCountAndDescription_butNotName() =
        runGlanceAppWidgetUnitTest {
            setContext(ApplicationProvider.getApplicationContext())
            setAppWidgetSize(DpSize(57.dp, 57.dp))
            provideComposable { WidgetContent(model) }
            onNode(hasText("7")).assertExists()
            onNode(hasText("Coffee")).assertDoesNotExist()
            onNode(hasContentDescription("Coffee, 7 entries today. Tap to log one.")).assertExists()
        }

    @Test
    fun wide_showsNameCountAndLastTime() =
        runGlanceAppWidgetUnitTest {
            setContext(ApplicationProvider.getApplicationContext())
            setAppWidgetSize(DpSize(130.dp, 57.dp))
            provideComposable { WidgetContent(model) }
            onNode(hasText("Coffee")).assertExists()
            onNode(hasText("7")).assertExists()
            onNode(hasText(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(model.lastAt))).assertExists()
        }

    @Test
    fun removed_showsGreyedStateWithoutCount() =
        runGlanceAppWidgetUnitTest {
            setContext(ApplicationProvider.getApplicationContext())
            setAppWidgetSize(DpSize(130.dp, 57.dp))
            provideComposable { WidgetContent(WidgetModel.Removed) }
            onNode(hasText("Tracker removed")).assertExists()
        }

    @Test
    fun live_rendersTheCollectedModel() =
        runGlanceAppWidgetUnitTest {
            setContext(ApplicationProvider.getApplicationContext())
            setAppWidgetSize(DpSize(57.dp, 57.dp))
            provideComposable { LiveWidget(flowOf(model.copy(count = 5))) }
            onNode(hasText("5")).assertExists()
        }
}
