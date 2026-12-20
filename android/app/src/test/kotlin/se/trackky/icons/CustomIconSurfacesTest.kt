package se.trackky.icons

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import se.trackky.tile.InMemoryTileSlotStore
import se.trackky.tile.TileActionHandler
import se.trackky.tile.TileModel
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.main.testTracker
import se.trackky.ui.theme.TrackkyTheme
import se.trackky.widget.WidgetModel
import se.trackky.widget.widgetModelFlow
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CustomIconSurfacesTest {
    @get:Rule(order = 0)
    val mainRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val key = "custom_" + "ef".repeat(16)
    private val data = FakeTrackkyData(clock, listOf(testTracker("a").copy(icon = key)))

    @Test
    fun widgetModel_carriesTheKey_andKeepsABundledFallback() =
        runTest(mainRule.dispatcher) {
            val m = widgetModelFlow(data, "a").first() as WidgetModel.Tracker
            assertEquals(key, m.iconKey)
            assertEquals(TrackerIcons.FALLBACK_DRAWABLE, m.iconRes)
        }

    @Test
    fun tileModel_carriesTheKey_andKeepsABundledFallback() =
        runTest(mainRule.dispatcher) {
            val handler = TileActionHandler(data, InMemoryTileSlotStore(mapOf(0 to "a")), clock)
            val m = handler.model(0) as TileModel.Active
            assertEquals(key, m.iconKey)
            assertEquals(TrackerIcons.FALLBACK_DRAWABLE, m.iconRes)
        }

    @Test
    fun trackerIcon_withMissingFile_showsTheFallbackInsteadOfCrashing() {
        // The key has no file in this app's icons folder, as after a sync from another device.
        check(!IconFiles.forContext(ApplicationProvider.getApplicationContext()).exists(key))
        compose.setContent { TrackkyTheme { TrackerIcon(key, contentDescription = "mine") } }
        compose.onNodeWithContentDescription("mine").assertIsDisplayed()
    }
}
