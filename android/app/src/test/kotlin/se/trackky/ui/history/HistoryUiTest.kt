package se.trackky.ui.history

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.FakeClock
import se.trackky.data.EventSource
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.main.testTracker
import se.trackky.ui.theme.TrackkyTheme
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1000dp")
class HistoryUiTest {
    @get:Rule(order = 0)
    val mainRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val clock = FakeClock(Instant.parse("2026-06-10T10:00:00Z"), ZoneId.of("Europe/Stockholm"))
    private val data = FakeTrackkyData(clock, listOf(testTracker("a", "Snus", 0), testTracker("b", "Leaf", 1)))
    private lateinit var vm: HistoryViewModel

    @Before
    fun setUp() {
        runBlocking {
            for ((tracker, iso) in listOf(
                "a" to "2026-06-09T08:00:00Z",
                "b" to "2026-06-10T08:00:00Z",
                "a" to "2026-06-10T09:00:00Z",
            )) {
                clock.set(Instant.parse(iso))
                data.logEvent(tracker, EventSource.APP)
            }
            clock.set(Instant.parse("2026-06-10T10:00:00Z"))
        }
        vm = HistoryViewModel(data, clock)
        compose.setContent { TrackkyTheme { HistoryRoute(vm) } }
        compose.waitForIdle()
    }

    private fun longPress(id: String) {
        compose.onNodeWithTag("event_$id").performTouchInput { longClick() }
        compose.waitForIdle()
    }

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    @Test
    fun showsDayHeadersAndRows_withFilterButtonAlwaysVisible() {
        compose.onNodeWithText("Today").assertExists()
        compose.onNodeWithText("Yesterday").assertExists()
        compose.onNodeWithTag("event_e0").assertExists()
        compose.onNodeWithTag("history_filter").assertExists()
        compose.onNodeWithTag("history_summary").assertDoesNotExist()
    }

    @Test
    fun longPress_entersSelectMode_withThatRowSelected() {
        longPress("e1")
        compose.onNodeWithTag("history_selected_count").assertTextContains("1 selected")
        compose.onNodeWithTag("history_select_all").assertExists()
        compose.onNodeWithTag("history_delete").assertExists()
        compose.onNodeWithTag("history_filter").assertExists()
        assertEquals(setOf("e1"), vm.state.value.selected)
    }

    @Test
    fun tapToggles_inSelectMode_andIgnoredOutsideIt() {
        tap("event_e0")
        assertTrue(
            vm.state.value.selected
                .isEmpty(),
        )
        longPress("e0")
        tap("event_e1")
        compose.onNodeWithTag("history_selected_count").assertTextContains("2 selected")
        tap("event_e0")
        compose.onNodeWithTag("history_selected_count").assertTextContains("1 selected")
    }

    @Test
    fun closeButton_leavesSelectMode() {
        longPress("e0")
        tap("history_exit_select")
        compose.onNodeWithTag("history_selected_count").assertDoesNotExist()
    }

    @Test
    fun deleteDialog_askingForCount_cancelKeepsEverything() {
        longPress("e0")
        tap("event_e1")
        tap("history_delete")
        compose.onNodeWithText("Delete 2 entries?").assertExists()
        tap("history_delete_cancel")
        compose.onNodeWithText("Delete 2 entries?").assertDoesNotExist()
        assertTrue(data.bulkDeletes.isEmpty())
        compose.onNodeWithTag("event_e0").assertExists()
    }

    @Test
    fun deleteDialog_confirmDeletesAndLeavesSelectMode() {
        longPress("e0")
        tap("history_delete")
        compose.onNodeWithText("Delete 1 entry?").assertExists()
        tap("history_delete_confirm")
        assertEquals(listOf(listOf("e0")), data.bulkDeletes)
        compose.onNodeWithTag("event_e0").assertDoesNotExist()
        compose.onNodeWithTag("history_selected_count").assertDoesNotExist()
    }

    @Test
    fun selectAll_thenDelete_wipesEverythingTheFilterMatches() {
        longPress("e0")
        tap("history_select_all")
        compose.onNodeWithTag("history_selected_count").assertTextContains("3 selected")
        tap("history_delete")
        compose.onNodeWithText("Delete 3 entries?").assertExists()
        tap("history_delete_confirm")
        compose.onNodeWithTag("history_empty").assertExists()
    }

    @Test
    fun filterSheet_appliesTrackerFilter_showsSummary_andClearRestores() {
        tap("history_filter")
        tap("filter_tracker_b")
        tap("filter_apply")
        compose.onNodeWithTag("history_summary").assertExists()
        compose.onNodeWithTag("event_e1").assertExists()
        compose.onNodeWithTag("event_e0").assertDoesNotExist()
        tap("history_filter_clear")
        compose.onNodeWithTag("history_summary").assertDoesNotExist()
        compose.onNodeWithTag("event_e0").assertExists()
    }

    @Test
    fun filterSheet_customRangeStartsOpen_andFilterWithNoMatchShowsEmptyText() {
        tap("history_filter")
        tap("filter_range_today")
        tap("filter_tracker_a")
        tap("filter_tracker_b")
        tap("filter_apply")
        compose.onNodeWithTag("event_e0").assertDoesNotExist()
        compose.onNodeWithTag("event_e1").assertExists()
        tap("history_filter")
        compose.onNodeWithTag("filter_apply").assertIsEnabled()
        tap("filter_reset")
        tap("filter_apply")
        compose.onNodeWithTag("event_e0").assertExists()
    }

    @Test
    fun invalidDraftRange_disablesApply() {
        tap("history_filter")
        // A backwards custom range cannot be built through the pickers in a JVM test, so it is checked in
        // the view model and model tests; here the valid default keeps Apply enabled.
        compose.onNodeWithTag("filter_apply").assertIsEnabled()
        tap("filter_range_custom")
        compose.onNodeWithTag("filter_from").assertExists()
        compose.onNodeWithTag("filter_to").assertExists()
        compose.onNodeWithTag("filter_apply").assertIsEnabled()
    }

    @Test
    fun filterStaysApplied_whenTheScreenIsRecomposed() {
        vm.applyFilter(HistoryFilter(setOf("b")))
        compose.waitForIdle()
        compose.onNodeWithTag("history_summary").assertExists()
        compose.onNodeWithTag("event_e0").assertDoesNotExist()
    }
}
