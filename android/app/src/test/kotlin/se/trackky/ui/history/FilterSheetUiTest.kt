package se.trackky.ui.history

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.ui.main.testTracker
import se.trackky.ui.theme.TrackkyTheme
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1000dp")
class FilterSheetUiTest {
    @get:Rule val compose = createComposeRule()

    private val applied = mutableListOf<HistoryFilter>()
    private val open = mutableStateOf(true)

    private fun show(filter: HistoryFilter) {
        compose.setContent {
            TrackkyTheme {
                if (open.value) {
                    FilterSheet(filter, listOf(testTracker("a", "Snus")), { applied += it }, { open.value = false })
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun backwardsRange_showsErrorAndDisablesApply() {
        val from = LocalDateTime.parse("2026-06-10T12:00")
        val to = LocalDateTime.parse("2026-06-10T11:00")
        show(HistoryFilter(range = HistoryRange.Custom(from, to)))
        compose.onNodeWithTag("filter_invalid").assertExists()
        compose.onNodeWithTag("filter_apply").assertIsNotEnabled()
        compose.onNodeWithTag("filter_apply").performClick()
        assertTrue(applied.isEmpty())
    }

    @Test
    fun validRange_applies_withTheDraftFilter() {
        val from = LocalDateTime.parse("2026-06-10T11:00")
        val to = LocalDateTime.parse("2026-06-10T12:00")
        show(HistoryFilter(range = HistoryRange.Custom(from, to)))
        compose.onNodeWithTag("filter_invalid").assertDoesNotExist()
        compose.onNodeWithTag("filter_apply").assertIsEnabled()
        compose.onNodeWithTag("filter_tracker_a").performClick()
        compose.onNodeWithTag("filter_apply").performClick()
        assertEquals(listOf(HistoryFilter(setOf("a"), HistoryRange.Custom(from, to))), applied)
    }
}
