package se.trackky.widget

import androidx.compose.runtime.CompositionLocalProvider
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
import se.trackky.display.LocalTimeFormatter
import se.trackky.display.TimeFormat
import se.trackky.display.TimeFormatter
import java.time.OffsetDateTime
import java.util.Locale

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
            provideComposable {
                CompositionLocalProvider(LocalTimeFormatter provides TimeFormatter({ TimeFormat.H24 }, { false })) {
                    WidgetContent(model)
                }
            }
            onNode(hasText("Coffee")).assertExists()
            onNode(hasText("7")).assertExists()
            onNode(hasText("12:34")).assertExists()
        }

    @Test
    fun lastTime_followsTheTimeFormat_fromTheSameEvent() {
        val at = model.copy(lastAt = OffsetDateTime.parse("2026-06-01T14:32:00+02:00"))
        for ((setting, expected) in listOf(TimeFormat.H24 to "14:32", TimeFormat.H12 to "2:32 PM")) {
            runGlanceAppWidgetUnitTest {
                setContext(ApplicationProvider.getApplicationContext())
                setAppWidgetSize(DpSize(130.dp, 57.dp))
                val formatter = TimeFormatter({ setting }, { false }, locale = { Locale.US })
                provideComposable {
                    CompositionLocalProvider(LocalTimeFormatter provides formatter) { WidgetContent(at) }
                }
                onNode(hasText(expected)).assertExists()
            }
        }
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
