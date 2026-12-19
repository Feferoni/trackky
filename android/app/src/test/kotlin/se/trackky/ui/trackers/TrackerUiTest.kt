package se.trackky.ui.trackers

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.FakeClock
import se.trackky.data.TrackerColors
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.main.testTracker
import se.trackky.ui.nav.TrackkyNavHost
import se.trackky.ui.theme.TrackkyTheme
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1000dp")
class TrackerUiTest {
    @get:Rule(order = 0)
    val mainRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val data = FakeTrackkyData(clock, listOf(testTracker("a", "Snus", 0), testTracker("b", "Leaf", 1)))

    private fun show() {
        compose.setContent { TrackkyTheme { TrackkyNavHost(data) } }
    }

    private fun openTrackers() {
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Trackers").performClick()
    }

    @Test
    fun createTracker_appearsOnTheMainScreen_withChosenIconAndColor() {
        show()
        openTrackers()
        compose.onNodeWithTag("add_tracker").performClick()
        compose.onNodeWithTag("name_field").performTextInput("Coffee")
        compose.onNodeWithTag("color_${TrackerColors.palette[3]}").performClick()
        compose.onNodeWithTag("icon_search").performTextInput("coffee")
        compose.onNodeWithTag("icon_coffee").performClick()
        compose.onNodeWithTag("save").performClick()
        compose.waitForIdle()

        // Back on the list, then the main screen.
        compose.onNodeWithText("Coffee").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        val created = data.trackerList.value.single { it.name == "Coffee" }
        assertEquals(listOf("coffee", TrackerColors.palette[3]), listOf(created.icon, created.color))
        compose.onNodeWithTag("tracker_${created.id}").assertExists()
        compose.onNodeWithTag("count_${created.id}", useUnmergedTree = true).assertTextEquals("0")
        compose.onNodeWithContentDescription("Coffee, 0 entries today. Tap to log one.").assertExists()
    }

    @Test
    fun duplicateName_showsErrorAndBlocksSave() {
        show()
        openTrackers()
        compose.onNodeWithTag("add_tracker").performClick()
        compose.onNodeWithTag("name_field").performTextInput("snus")
        compose.onNodeWithText("Another active tracker already has this name").assertExists()
        assertEquals(
            true,
            compose
                .onNodeWithTag("save")
                .fetchSemanticsNode()
                .config
                .contains(SemanticsProperties.Disabled),
        )
        assertEquals(2, data.trackerList.value.size)
    }

    @Test
    fun iconSearch_filtersAndShowsEmptyState() {
        show()
        openTrackers()
        compose.onNodeWithTag("add_tracker").performClick()
        compose.onNodeWithTag("icon_search").performTextInput("wine")
        compose.onNodeWithTag("icon_wine_bar").assertExists()
        compose.onNodeWithTag("icon_coffee").assertDoesNotExist()
        compose.onNodeWithTag("icon_search").performTextInput("zzz")
        compose.onNodeWithText("No icons match").assertExists()
    }

    @Test
    fun longPressTrackerButton_opensTheEditor_andSavingRenames() {
        show()
        compose.onNodeWithTag("tracker_a").performTouchInput { longClick() }
        compose.onNodeWithText("Edit tracker").assertExists()
        compose.onNodeWithTag("name_field").performTextReplacement("Snus 2")
        compose.onNodeWithTag("save").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Snus 2, 0 entries today. Tap to log one.").assertExists()
        assertEquals(0, data.events.value.size) // a long press never logs an entry
    }

    @Test
    fun archiveAndRestore_fromTheList() {
        show()
        openTrackers()
        compose.onNodeWithTag("archive_a").performClick()
        compose.onNodeWithText("Archived").assertExists()
        compose.onNodeWithTag("restore_a").performClick()
        compose.onNodeWithText("Archived").assertDoesNotExist()
        assertEquals(
            listOf("b", "a"),
            data.trackerList.value
                .filter { !it.archived }
                .sortedBy { it.sortOrder }
                .map { it.id },
        )
    }

    @Test
    fun restoreWithNameClash_showsMessage() {
        show()
        openTrackers()
        compose.onNodeWithTag("archive_a").performClick()
        compose.onNodeWithTag("add_tracker").performClick()
        compose.onNodeWithTag("name_field").performTextInput("Other")
        compose.onNodeWithTag("save").performClick()
        compose.waitForIdle()
        // Rename "Other" to "Snus" is blocked by the archived-name rule only for active ones; restoring clashes.
        data.trackerList.value =
            data.trackerList.value.map { if (it.name == "Other") it.copy(name = "Snus") else it }
        compose.onNodeWithTag("restore_a").performClick()
        compose.onNodeWithText("Cannot restore", substring = true).assertExists()
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("Cannot restore", substring = true).assertDoesNotExist()
    }

    @Test
    fun moveAction_reordersRows() {
        show()
        openTrackers()
        val actions =
            compose
                .onNodeWithTag("row_a")
                .fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]
        compose.runOnUiThread { actions.first { it.label == "Move down" }.action() }
        compose.waitForIdle()
        assertEquals(
            listOf("b", "a"),
            data.trackerList.value
                .sortedBy { it.sortOrder }
                .map { it.id },
        )
    }

    @Test
    fun dragHandle_reordersRowsAndPersists() {
        show()
        openTrackers()
        compose.onNodeWithTag("handle_a").performTouchInput {
            down(center)
            moveBy(
                androidx.compose.ui.geometry
                    .Offset(0f, 40f),
            )
            moveBy(
                androidx.compose.ui.geometry
                    .Offset(0f, 200f),
            )
            up()
        }
        compose.waitForIdle()
        assertEquals(
            listOf("b", "a"),
            data.trackerList.value
                .sortedBy { it.sortOrder }
                .map { it.id },
        )
    }
}
