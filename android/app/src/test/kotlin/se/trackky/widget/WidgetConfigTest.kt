package se.trackky.widget

import androidx.compose.ui.test.junit4.v2.createComposeRule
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
class WidgetConfigTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun tappingATracker_reportsItsId() {
        var chosen: String? = null
        rule.setContent {
            TrackkyTheme {
                ConfigScreen(listOf(testTracker("a", "Coffee"), testTracker("b", "Tea", 1)), "a") {
                    chosen =
                        it
                }
            }
        }
        rule.onNodeWithText("Tea").performClick()
        assertEquals("b", chosen)
    }
}
