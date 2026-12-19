package se.trackky.ui.main

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.FakeClock
import se.trackky.R
import se.trackky.ui.nav.OverflowEntry
import se.trackky.ui.theme.TrackkyTheme
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1000dp") // tall enough that the event list below the buttons is composed
class MainScreenTest {
    @get:Rule(order = 0)
    val mainRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("Europe/Stockholm"))
    private val data = FakeTrackkyData(clock, listOf(testTracker("a", "Snus", 0), testTracker("b", "Leaf", 1)))
    private lateinit var vm: MainViewModel
    private val navigated = mutableListOf<String>()

    @Before
    fun setUp() {
        vm = MainViewModel(data)
    }

    private fun show(entries: List<OverflowEntry> = emptyList()) {
        compose.setContent {
            TrackkyTheme { MainRoute(vm, entries) { navigated += it } }
        }
    }

    @Test
    fun showsTrackerButtonsWithCounts_andContentDescriptions() {
        show()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("0")
        compose.onNodeWithContentDescription("Snus, 0 entries today. Tap to log one.").assertExists()
        compose.onNodeWithContentDescription("Leaf, 0 entries today. Tap to log one.").assertExists()
        compose.onNodeWithText("Nothing logged today").assertExists()
    }

    @Test
    fun tap_incrementsCountImmediately_andListsEvent_withSourceApp() {
        show()
        compose.onNodeWithTag("tracker_a").performClick()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("1")
        compose.onNodeWithTag("count_b", useUnmergedTree = true).assertTextEquals("0")
        compose.onNodeWithTag("event_e0").assertExists()
        assertEquals(
            "app",
            data.events.value
                .single()
                .source,
        )
    }

    @Test
    fun tap_showsSnackbar_andUndoRestoresCount() {
        show()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("tracker_a").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Logged Snus").assertExists()
        compose.onNodeWithText("Undo").performClick()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("0")
        assertEquals(
            true,
            data.events.value
                .single()
                .deleted,
        )
    }

    @Test
    fun longPressEvent_confirmDeletes() {
        show()
        compose.onNodeWithTag("tracker_a").performClick()
        compose.onNodeWithTag("event_e0").performTouchInput { longClick() }
        compose.onNodeWithText("Delete entry?").assertExists()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("0")
        compose.onNodeWithTag("event_e0").assertDoesNotExist()
    }

    @Test
    fun longPressEvent_cancelKeepsIt() {
        show()
        compose.onNodeWithTag("tracker_a").performClick()
        compose.onNodeWithTag("event_e0").performTouchInput { longClick() }
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("1")
        compose.onNodeWithTag("event_e0").assertExists()
    }

    @Test
    fun midnightRollover_resetsCountAndList() {
        clock.set(Instant.parse("2026-06-01T21:59:00Z")) // 23:59 local
        show()
        compose.onNodeWithTag("tracker_a").performClick()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("1")
        clock.set(Instant.parse("2026-06-01T22:00:01Z"))
        mainRule.dispatcher.scheduler.advanceTimeBy(61_000)
        compose.waitForIdle()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("0")
        compose.onNodeWithTag("event_e0").assertDoesNotExist()
    }

    @Test
    fun overflowMenu_isHiddenWhenThereAreNoDestinations() {
        show()
        compose.onNodeWithContentDescription("More options").assertDoesNotExist()
    }

    @Test
    fun overflowMenu_navigatesToEntry() {
        show(listOf(OverflowEntry("settings", R.string.main_no_trackers)))
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("No trackers yet").performClick()
        assertEquals(listOf("settings"), navigated)
    }
}
