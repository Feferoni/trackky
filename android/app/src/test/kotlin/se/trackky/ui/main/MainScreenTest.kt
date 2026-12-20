package se.trackky.ui.main

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.FakeClock
import se.trackky.display.LocalTimeFormatter
import se.trackky.display.TimeFormat
import se.trackky.display.TimeFormatter
import se.trackky.ui.nav.Routes
import se.trackky.ui.theme.TrackkyTheme
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1000dp")
class MainScreenTest {
    @get:Rule(order = 0)
    val mainRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("Europe/Stockholm"))
    private val data = FakeTrackkyData(clock, listOf(testTracker("a", "Snus", 0), testTracker("b", "Leaf", 1)))
    private lateinit var vm: MainViewModel
    private val navigated = mutableListOf<String>()
    private var format = TimeFormat.H24

    @Before
    fun setUp() {
        vm = MainViewModel(data)
    }

    private fun show() {
        compose.setContent {
            CompositionLocalProvider(
                LocalTimeFormatter provides TimeFormatter({ format }, { false }, clock, { Locale.US }),
            ) {
                TrackkyTheme { MainRoute(vm) { navigated += it } }
            }
        }
    }

    private fun order() =
        data.trackerList.value
            .filter { !it.archived }
            .sortedBy { it.sortOrder }
            .map { it.id }

    private fun centerOf(tag: String): Offset {
        val b = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        return Offset((b.left + b.right) / 2f, (b.top + b.bottom) / 2f)
    }

    /** Presses [from] past the long-press timeout, drags it by each of [moves] (laying out between) and lifts. */
    private fun longPressDrag(
        from: String,
        moves: List<Offset>,
    ) {
        compose.onNodeWithTag(from).performTouchInput {
            down(center)
            // Event time only reaches the long-press timer when the next event is sent.
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_MARGIN_MS)
            moveBy(Offset(1f, 0f))
        }
        compose.waitForIdle()
        moves.forEach { by ->
            compose.onNodeWithTag(from).performTouchInput { moveBy(by) }
            compose.waitForIdle()
        }
        compose.onNodeWithTag(from).performTouchInput { up() }
        compose.waitForIdle()
    }

    private fun customActions(tag: String) =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]

    @Test
    fun showsBoxesWithCounts_contentDescriptions_andTheNewTrackerBox_butNoEventsList() {
        show()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("0 today")
        compose.onNodeWithTag("last_a", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Snus, 0 entries today. Tap to log one.").assertExists()
        compose.onNodeWithContentDescription("Leaf, 0 entries today. Tap to log one.").assertExists()
        compose.onNodeWithTag("add_tracker").assertExists()
        compose.onNodeWithText("New tracker").assertExists()
        compose.onNodeWithText("Nothing logged today").assertDoesNotExist()
    }

    @Test
    fun noTrackers_showsTheEmptyState_withAnAddButtonThatOpensTheEditor_andASyncHint() {
        data.trackerList.value = emptyList()
        show()
        compose.onNodeWithTag("main_empty").assertExists()
        compose.onNodeWithText("No trackers yet").assertExists()
        compose.onNodeWithText("sync", substring = true, ignoreCase = true).assertExists()
        compose.onNodeWithText("New tracker").assertDoesNotExist()
        compose.onNodeWithTag("add_tracker").performClick()
        assertEquals(listOf(Routes.editTracker()), navigated)
    }

    @Test
    fun withTrackers_noEmptyState() {
        show()
        compose.onNodeWithTag("main_empty").assertDoesNotExist()
    }

    @Test
    fun lastTime_inTwelveHourMode_isShownWithAmPm() {
        format = TimeFormat.H12
        show()
        compose.onNodeWithTag("tracker_a").performClick()
        compose
            .onNodeWithTag("last_a", useUnmergedTree = true)
            .assertTextEquals("last 12:00 PM")
    }

    @Test
    fun tap_incrementsCountAndShowsLastTime_withSourceApp() {
        show()
        compose.onNodeWithTag("tracker_a").performClick()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("1 today")
        compose.onNodeWithTag("count_b", useUnmergedTree = true).assertTextEquals("0 today")
        compose
            .onNodeWithTag("last_a", useUnmergedTree = true)
            .assertTextEquals("last 12:00")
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
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("0 today")
        assertEquals(
            true,
            data.events.value
                .single()
                .deleted,
        )
    }

    @Test
    fun midnightRollover_resetsCountAndLastTime() {
        clock.set(Instant.parse("2026-06-01T21:59:00Z")) // 23:59 local
        show()
        compose.onNodeWithTag("tracker_a").performClick()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("1 today")
        clock.set(Instant.parse("2026-06-01T22:00:01Z"))
        mainRule.dispatcher.scheduler.advanceTimeBy(61_000)
        compose.waitForIdle()
        compose.onNodeWithTag("count_a", useUnmergedTree = true).assertTextEquals("0 today")
        compose.onNodeWithTag("last_a", useUnmergedTree = true).assertDoesNotExist()
    }

    // ---- new tracker box ----

    @Test
    fun newTrackerBox_opensTheEditorForANewTracker() {
        show()
        compose.onNodeWithTag("add_tracker").performClick()
        assertEquals(listOf(Routes.editTracker()), navigated)
    }

    // ---- long press and release: the menu ----

    @Test
    fun longPressAndRelease_opensTheMenu_withoutLoggingOrReordering() {
        show()
        compose.onNodeWithTag("tracker_a").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("menu_edit_a").assertExists()
        compose.onNodeWithTag("menu_hide_a").assertExists()
        compose.onNodeWithTag("menu_delete_a").assertExists()
        assertEquals(0, data.events.value.size)
        assertEquals(listOf("a", "b"), order())
    }

    @Test
    fun menuEdit_opensTheEditorForThatTracker() {
        show()
        compose.onNodeWithTag("tracker_b").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_edit_b").performClick()
        assertEquals(listOf(Routes.editTracker("b")), navigated)
    }

    @Test
    fun menuHide_archivesTheTracker_andRemovesItFromHome() {
        show()
        compose.onNodeWithTag("tracker_a").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_hide_a").performClick()
        compose.waitForIdle()
        assertTrue(
            data.trackerList.value
                .single { it.id == "a" }
                .archived,
        )
        compose.onNodeWithTag("tracker_a").assertDoesNotExist()
        compose.onNodeWithTag("tracker_b").assertExists()
    }

    @Test
    fun menuDelete_confirm_namesTrackerAndEntryCount_andDeletesOnce() {
        show()
        compose.onNodeWithTag("tracker_a").performClick()
        compose.onNodeWithTag("tracker_a").performClick()
        compose.onNodeWithTag("tracker_a").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_delete_a").performClick()
        compose.waitForIdle()
        compose
            .onNodeWithText(
                "Delete \"Snus\"? This also deletes its 2 entries, here and on the server. This cannot be undone.",
            ).assertExists()
        assertEquals(emptyList<String>(), data.deleteCalls)
        compose.onNodeWithTag("delete_tracker_confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("a"), data.deleteCalls)
        compose.onNodeWithTag("tracker_a").assertDoesNotExist()
    }

    @Test
    fun menuDelete_cancel_deletesNothing() {
        show()
        compose.onNodeWithTag("tracker_a").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_delete_a").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Delete \"Snus\"?", substring = true).assertExists()
        compose.onNodeWithTag("delete_tracker_cancel").performClick()
        compose.waitForIdle()
        assertEquals(emptyList<String>(), data.deleteCalls)
        compose.onNodeWithText("Delete \"Snus\"?", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("tracker_a").assertExists()
    }

    // ---- long press and drag: reorder ----

    @Test
    fun longPressAndDrag_ontoAnotherBox_reordersAndPersists() {
        show()
        val by = centerOf("tracker_b") - centerOf("tracker_a")
        longPressDrag("tracker_a", listOf(by))
        assertEquals(listOf("b", "a"), order())
        assertEquals(0, data.events.value.size) // a drag never logs an entry
        compose.onNodeWithTag("menu_edit_a").assertDoesNotExist() // and never opens the menu
    }

    @Test
    fun longPressAndDrag_andBackToTheStart_changesNothing() {
        show()
        val by = centerOf("tracker_b") - centerOf("tracker_a")
        longPressDrag("tracker_a", listOf(by, Offset.Zero - by))
        assertEquals(listOf("a", "b"), order())
        compose.onNodeWithTag("menu_edit_a").assertDoesNotExist()
    }

    @Test
    fun longPressWithATinyWiggle_isStillAMenuNotAReorder() {
        show()
        longPressDrag("tracker_a", listOf(Offset(2f, 1f)))
        assertEquals(listOf("a", "b"), order())
        compose.onNodeWithTag("menu_edit_a").assertExists()
    }

    // ---- TalkBack ----

    @Test
    fun talkBackActions_moveEarlierAndLater_reorder() {
        show()
        assertEquals(listOf("Move later"), customActions("tracker_a").map { it.label })
        assertEquals(listOf("Move earlier"), customActions("tracker_b").map { it.label })
        compose.runOnUiThread { customActions("tracker_b").single().action() }
        compose.waitForIdle()
        assertEquals(listOf("b", "a"), order())
        compose.runOnUiThread { customActions("tracker_b").single { it.label == "Move later" }.action() }
        compose.waitForIdle()
        assertEquals(listOf("a", "b"), order())
    }

    @Test
    fun talkBack_longClickAction_opensTheMenu() {
        show()
        compose.runOnUiThread {
            compose
                .onNodeWithTag("tracker_a")
                .fetchSemanticsNode()
                .config[SemanticsActions.OnLongClick]
                .action
                ?.invoke()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("menu_hide_a").assertExists()
    }

    private companion object {
        const val LONG_PRESS_MARGIN_MS = 100L
    }
}
