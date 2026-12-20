package se.trackky.ui.nav

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.FakeClock
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.main.testTracker
import se.trackky.ui.theme.TrackkyTheme
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1000dp")
class NavigationTest {
    @get:Rule(order = 0)
    val mainRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val data = FakeTrackkyData(clock, listOf(testTracker("a", "Snus", 0), testTracker("b", "Leaf", 1)))

    private fun show(
        openRoute: String? = null,
        onHandled: () -> Unit = {},
    ) {
        compose.setContent { TrackkyTheme { TrackkyNavHost(data, openRoute = openRoute, onRouteHandled = onHandled) } }
        compose.waitForIdle()
    }

    private fun goTo(route: String) {
        compose.onNodeWithTag("nav_$route").performClick()
        compose.waitForIdle()
    }

    private fun tab(key: String) {
        compose.onNodeWithTag("settings_tab_$key").performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test
    fun startsOnHome_withTheBottomBarAndHomeSelected() {
        show()
        compose.onNodeWithTag("tracker_a").assertExists()
        compose.onNodeWithTag("nav_main").assertIsSelected()
        compose.onNodeWithText("Home").assertExists()
        compose.onNodeWithText("History").assertExists()
        compose.onNodeWithText("Settings").assertExists()
    }

    @Test
    fun bottomBar_switchesScreens_andHighlightsTheSelectedItem() {
        show()
        goTo("history")
        compose.onNodeWithTag("history_list").assertExists()
        compose.onNodeWithTag("tracker_a").assertDoesNotExist()
        compose.onNodeWithTag("nav_history").assertIsSelected()
        goTo("settings")
        compose.onNodeWithTag("settings_tab_trackers").assertExists()
        compose.onNodeWithTag("nav_settings").assertIsSelected()
        goTo("main")
        compose.onNodeWithTag("tracker_a").assertExists()
    }

    @Test
    fun history_listsTodaysEvents() {
        show()
        compose.onNodeWithTag("tracker_a").performClick()
        goTo("history")
        compose.onNodeWithTag("event_e0").assertExists()
    }

    @Test
    fun backFromHistoryAndSettings_returnsToHome() {
        show()
        goTo("history")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("tracker_a").assertExists()
        goTo("settings")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("tracker_a").assertExists()
    }

    @Test
    fun settingsTabs_showTheirContent() {
        show()
        goTo("settings")
        compose.onNodeWithTag("settings_content_trackers").assertExists()
        compose.onNodeWithTag("tracker_list").assertExists()
        tab("tiles")
        compose.onNodeWithTag("slot_0").assertExists()
        tab("sync")
        compose.onNodeWithText("Sync is not available.").assertExists() // no sync services in this test
        tab("diagnostics")
        compose.onNodeWithTag("diagnostics_list").assertExists()
    }

    @Test
    fun settings_keepsItsTab_whenSwitchingAwayAndBack() {
        show()
        goTo("settings")
        tab("diagnostics")
        goTo("main")
        goTo("settings")
        compose.onNodeWithTag("diagnostics_list").assertExists()
    }

    @Test
    fun unhide_movesTheTrackerBackToHome() {
        show()
        compose.runOnUiThread {
            data.trackerList.value =
                data.trackerList.value.map { if (it.id == "a") it.copy(archived = true) else it }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("tracker_a").assertDoesNotExist()
        goTo("settings")
        compose.onNodeWithText("Unhide").assertExists()
        compose.onNodeWithTag("restore_a").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Unhide").assertDoesNotExist()
        goTo("main")
        compose.onNodeWithTag("tracker_a").assertExists()
    }

    @Test
    fun noHiddenTrackers_showsNoUnhideButtons() {
        show()
        goTo("settings")
        compose.onNodeWithText("Unhide").assertDoesNotExist()
    }

    @Test
    fun trackerEditor_fromTheHomeNewBox_opensFullScreen_withoutTheBottomBar() {
        show()
        compose.onNodeWithTag("add_tracker").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("name_field").assertExists()
        compose.onNodeWithTag("nav_main").assertDoesNotExist()
    }

    @Test
    fun tileDeepLink_landsOnSettingsTiles() {
        var handled = 0
        show(openRoute = Routes.TILES) { handled++ }
        compose.onNodeWithTag("settings_content_tiles").assertExists()
        compose.onNodeWithTag("nav_settings").assertIsSelected()
        assertEquals(1, handled)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("tracker_a").assertExists()
    }

    @Test
    fun unknownRoute_isIgnored() {
        var handled = 0
        show(openRoute = "diagnostics-evil") { handled++ }
        compose.onNodeWithTag("tracker_a").assertExists()
        compose.onNodeWithTag("settings_tab_tiles").assertDoesNotExist()
        assertEquals(1, handled)
    }

    @Test
    fun onlyTheTileRouteIsAllowListed() {
        assertEquals(setOf(Routes.TILES), knownRoutes.keys)
    }
}
