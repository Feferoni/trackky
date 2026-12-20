package se.trackky.ui.trackers

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.FakeClock
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.main.testTracker
import se.trackky.ui.nav.TrackkyNavHost
import se.trackky.ui.theme.TrackkyTheme
import java.time.Instant
import java.time.ZoneId

/** Settings → Trackers does everything Home's long-press menu does, on the same data. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1000dp")
class TrackersAreaUiTest {
    @get:Rule(order = 0)
    val mainRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val data =
        FakeTrackkyData(
            clock,
            listOf(testTracker("a", "Snus", 0), testTracker("b", "Leaf", 1), testTracker("c", "Tea", 2)),
        )

    private fun show() {
        compose.setContent { TrackkyTheme { TrackkyNavHost(data) } }
        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForIdle()
    }

    private fun activeIds() =
        data.trackerList.value
            .filter { !it.archived }
            .sortedBy { it.sortOrder }
            .map { it.id }

    private fun menu(id: String) {
        compose.onNodeWithTag("tracker_menu_$id").performClick()
        compose.waitForIdle()
    }

    @Test
    fun moveButtons_reorder_andAreDisabledAtTheEnds() {
        show()
        compose.onNodeWithTag("tracker_up_a").assertIsNotEnabled()
        compose.onNodeWithTag("tracker_down_a").assertIsEnabled()
        compose.onNodeWithTag("tracker_down_c").assertIsNotEnabled()
        compose.onNodeWithTag("tracker_up_c").assertIsEnabled()
        compose.onNodeWithTag("tracker_down_a").performClick()
        compose.waitForIdle()
        assertEquals(listOf("b", "a", "c"), activeIds())
        compose.onNodeWithTag("tracker_up_b").assertIsNotEnabled()
        compose.onNodeWithTag("tracker_up_c").performClick()
        compose.waitForIdle()
        assertEquals(listOf("b", "c", "a"), activeIds())
        compose.onNodeWithTag("tracker_down_a").assertIsNotEnabled()
    }

    @Test
    fun iconButtons_nameTheirTracker_forTalkBack() {
        show()
        compose.onNodeWithContentDescription("Move Snus later").assertExists()
        compose.onNodeWithContentDescription("Move Leaf earlier").assertExists()
        compose.onNodeWithContentDescription("Options for Tea").assertExists()
    }

    @Test
    fun hide_movesTheTrackerToHidden_andUnhideMovesItBack() {
        show()
        menu("a")
        compose.onNodeWithTag("menu_hide_a").performClick()
        compose.waitForIdle()
        assertEquals(listOf("b", "c"), activeIds())
        compose.onNodeWithTag("tracker_up_a").assertDoesNotExist()
        compose.onNodeWithTag("restore_a").assertExists()
        compose.onNodeWithTag("restore_a").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("restore_a").assertDoesNotExist()
        assertEquals(listOf("b", "c", "a"), activeIds())
    }

    @Test
    fun delete_cancel_keepsTheTracker() {
        show()
        menu("b")
        compose.onNodeWithTag("menu_delete_b").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("delete_tracker_confirm").assertExists()
        compose.onNodeWithTag("delete_tracker_cancel").performClick()
        compose.waitForIdle()
        assertTrue(data.deleteCalls.isEmpty())
        compose.onNodeWithTag("row_b").assertExists()
        compose.onNodeWithTag("delete_tracker_confirm").assertDoesNotExist()
    }

    @Test
    fun delete_confirm_deletesTheTracker() {
        show()
        menu("b")
        compose.onNodeWithTag("menu_delete_b").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("delete_tracker_confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("b"), data.deleteCalls)
        compose.onNodeWithTag("row_b").assertDoesNotExist()
    }

    @Test
    fun aHiddenTracker_hasEditAndDelete_butNotHide() {
        data.trackerList.value = data.trackerList.value.map { if (it.id == "a") it.copy(archived = true) else it }
        show()
        menu("a")
        compose.onNodeWithTag("menu_edit_a").assertExists()
        compose.onNodeWithTag("menu_delete_a").assertExists()
        compose.onNodeWithTag("menu_hide_a").assertDoesNotExist()
        compose.onNodeWithTag("menu_delete_a").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("delete_tracker_confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("a"), data.deleteCalls)
    }

    @Test
    fun edit_opensTheEditor_fromTheRow_andFromTheMenu() {
        show()
        compose.onNodeWithTag("row_a").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Edit tracker").assertExists()
        compose.onNodeWithTag("name_field").assertExists()
    }

    @Test
    fun edit_fromTheMenu_opensTheEditor() {
        show()
        menu("b")
        compose.onNodeWithTag("menu_edit_b").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Edit tracker").assertExists()
    }

    @Test
    fun newTracker_opensAnEmptyEditor() {
        show()
        compose.onNodeWithTag("add_tracker").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("New tracker", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("name_field").assertExists()
    }

    @Test
    fun noActiveTrackers_showsTheHomeHint_andTheButton() {
        data.trackerList.value = data.trackerList.value.map { it.copy(archived = true) }
        show()
        compose.onNodeWithTag("active_empty").assertExists()
        compose.onNodeWithText("Add your first tracker", substring = true).assertExists()
        compose.onNodeWithTag("add_tracker").assertExists()
        compose.onNodeWithTag("hidden_empty").assertDoesNotExist()
    }

    @Test
    fun aChangeOnHome_showsInTheTrackersArea_andTheOtherWayRound() {
        compose.setContent { TrackkyTheme { TrackkyNavHost(data) } }
        compose.onNodeWithTag("tracker_a").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_hide_a").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("restore_a").assertExists()
        compose.onNodeWithTag("tracker_down_b").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("nav_main").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tracker_a").assertDoesNotExist()
        assertEquals(listOf("c", "b"), activeIds())
    }
}
