package se.trackky.tile

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.ui.main.testTracker
import se.trackky.ui.theme.TrackkyTheme

@RunWith(RobolectricTestRunner::class)
class TileSettingsUiTest {
    @get:Rule val compose = createComposeRule()

    private val coffee = testTracker("a", "Coffee")
    private val state =
        TileSettingsState(
            loaded = true,
            rows = listOf(TileSlotRow(0, coffee), TileSlotRow(1, null), TileSlotRow(2, null)),
            choices = listOf(coffee, testTracker("b", "Tea", 1)),
        )

    @Test
    fun showsExplanation_andAddButtonsOnlyWhenOffered() {
        compose.setContent { TrackkyTheme { TileSettingsScreen(state, { _, _ -> }, null) } }
        compose.onNodeWithText("Pick a tracker for each tile", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("add_tile_0").assertDoesNotExist()
    }

    @Test
    fun addButtonAppearsPerSlotAndReportsSlot() {
        var added = -1
        compose.setContent { TrackkyTheme { TileSettingsScreen(state, { _, _ -> }, { added = it }) } }
        compose.onNodeWithTag("add_tile_2").performClick()
        assertEquals(2, added)
    }

    @Test
    fun choosingTracker_assignsSlot() {
        var assigned: Pair<Int, String?>? = null
        compose.setContent { TrackkyTheme { TileSettingsScreen(state, { s, t -> assigned = s to t }, null) } }
        compose.onNodeWithTag("slot_1").performClick()
        compose.onNodeWithText("Tea").performClick()
        assertEquals(1 to "b", assigned)
    }
}
