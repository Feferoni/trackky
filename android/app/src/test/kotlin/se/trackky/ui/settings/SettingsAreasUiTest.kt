package se.trackky.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.BuildConfig
import se.trackky.FakeClock
import se.trackky.display.DisplayServices
import se.trackky.display.InMemoryTimeFormatStore
import se.trackky.display.SettingsLayout
import se.trackky.sync.ApiTimeouts
import se.trackky.sync.DefaultApiFactory
import se.trackky.sync.SyncHarness
import se.trackky.sync.SyncInterval
import se.trackky.sync.SyncRunner
import se.trackky.sync.SyncScheduler
import se.trackky.sync.SyncServices
import se.trackky.sync.TlsProbe
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.main.testTracker
import se.trackky.ui.nav.TrackkyNavHost
import se.trackky.ui.theme.TrackkyTheme
import timber.log.Timber
import java.time.Instant
import java.time.ZoneId

/** Settings as four areas, reached by tabs or by a list: both modes, deep links, state and the Connection split. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1000dp")
class SettingsAreasUiTest {
    @get:Rule(order = 0)
    val mainRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val data = FakeTrackkyData(clock, listOf(testTracker("a", "Snus", 0), testTracker("b", "Leaf", 1)))
    private val store = InMemoryTimeFormatStore()
    private val display = DisplayServices(store, { false })
    private lateinit var h: SyncHarness
    private lateinit var sync: SyncServices

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        h = SyncHarness(context)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        sync =
            SyncServices(
                h.prefs,
                h.tokens,
                h.pins,
                SyncRunner(h.engine, h.prefs, h.network),
                SyncScheduler(lazyOf(WorkManager.getInstance(context))),
                h.syncLog,
                TlsProbe(2_000),
                DefaultApiFactory(h.clock, "0.1.0", ApiTimeouts(2_000, 2_000, 5_000)),
                h.clock,
                h.network,
            ) { "00000000-0000-4000-8000-0000000000aa" }
    }

    @After
    fun tearDown() = h.close()

    private fun show(
        layout: SettingsLayout = SettingsLayout.TABS,
        openRoute: String? = null,
        withSync: Boolean = true,
    ) {
        store.setLayout(layout)
        compose.setContent {
            TrackkyTheme {
                TrackkyNavHost(
                    data,
                    openRoute = openRoute,
                    sync = if (withSync) sync else null,
                    clock = h.clock,
                    display = display,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun goToSettings() {
        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForIdle()
    }

    private fun tab(key: String) {
        compose.onNodeWithTag("settings_tab_$key").performClick()
        compose.waitForIdle()
    }

    private fun open(key: String) {
        compose.onNodeWithTag("settings_area_$key").performClick()
        compose.waitForIdle()
    }

    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun top(tag: String) =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .positionInRoot.y

    private fun left(tag: String) =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .positionInRoot.x

    private fun assertHeadingsInOrder(vararg sections: String) {
        val ys = sections.map { top("heading_$it") }
        assertEquals("headings out of order: ${sections.toList()} at $ys", ys.sorted(), ys)
        assertEquals(ys.size, ys.toSet().size)
    }

    private fun SemanticsNodeInteraction.inSection(section: String) =
        assert(hasAnyAncestor(hasTestTag("section_$section")))

    // ---- tabs mode (the default) ----

    @Test
    fun theDefaultLayoutIsTabs_withFourTabsInOrder() {
        show()
        goToSettings()
        val xs = listOf("trackers", "display", "connection", "info").map { left("settings_tab_$it") }
        assertEquals(xs.sorted(), xs)
        assertEquals(4, xs.toSet().size)
        compose.onNodeWithTag("settings_area_list").assertDoesNotExist()
        compose.onNodeWithTag("settings_content_trackers").assertExists()
    }

    @Test
    fun eachArea_showsItsSectionHeadingsInOrder() {
        show()
        goToSettings()
        assertHeadingsInOrder("active", "hidden")
        tab("display")
        assertHeadingsInOrder("general", "lockscreen", "tiles")
        tab("connection")
        assertHeadingsInOrder("connection_info", "connection_sync")
        tab("info")
        assertHeadingsInOrder("app_info", "logs")
    }

    @Test
    fun everyControl_isFoundInItsNewArea() {
        show()
        goToSettings()
        compose.onNodeWithTag("add_tracker").inSection("active")
        compose.onNodeWithTag("tracker_up_a").inSection("active")
        compose.onNodeWithTag("tracker_menu_a").inSection("active")
        tab("display")
        compose.onNodeWithTag("time_format_phone").inSection("general")
        compose.onNodeWithTag("layout_list").inSection("general")
        compose.onNodeWithTag("lockscreen_enabled").inSection("lockscreen")
        compose.onNodeWithTag("lockscreen_counts").inSection("lockscreen")
        compose.onNodeWithTag("slot_0").inSection("tiles")
        tab("connection")
        for (tag in listOf("scan_qr", "scheme_https", "host", "port", "remote_host", "remote_port", "allow_plain")) {
            compose.onNodeWithTag(tag).inSection("connection_info")
        }
        for (tag in listOf("token", "save", "test")) compose.onNodeWithTag(tag).inSection("connection_info")
        for (tag in listOf("sync_on", "interval_15m", "interval_manual", "sync_now", "last_success", "last_error")) {
            compose.onNodeWithTag(tag).inSection("connection_sync")
        }
        tab("info")
        compose.onNodeWithTag("app_info").inSection("app_info")
        compose.onNodeWithTag("share_logs").inSection("logs")
        compose.onNodeWithTag("refresh_logs").inSection("logs")
    }

    @Test
    fun saveAndTest_areInConnectionInfo_notInSync() {
        show()
        goToSettings()
        tab("connection")
        compose.onAllNodesWithTag("save").assertCountEquals(1)
        compose.onAllNodesWithTag("test").assertCountEquals(1)
        compose.onNodeWithTag("save").assert(!hasAnyAncestor(hasTestTag("section_connection_sync")))
        compose.onNodeWithTag("test").assert(!hasAnyAncestor(hasTestTag("section_connection_sync")))
    }

    @Test
    fun theSyncSwitchAndInterval_applyAtOnce_withoutSave() {
        show()
        goToSettings()
        tab("connection")
        assertTrue(h.prefs.state.value.settings.enabled)
        compose.onNodeWithTag("sync_on").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(false, h.prefs.state.value.settings.enabled)
        compose.onNodeWithTag("interval_manual").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(SyncInterval.MANUAL, h.prefs.state.value.settings.interval)
    }

    @Test
    fun unsavedAddressEdits_surviveSwitchingAreasAndBack_inTabs() {
        show()
        goToSettings()
        tab("connection")
        compose.onNodeWithTag("host").performScrollTo().performTextReplacement("192.168.7.7")
        compose.waitForIdle()
        tab("info")
        tab("connection")
        compose.onNodeWithTag("host").assert(hasText("192.168.7.7"))
        // Nothing was saved by switching.
        assertTrue("192.168.7.7" !in h.prefs.state.value.settings.address)
    }

    @Test
    fun unsavedAddressEdits_surviveBackToTheListAndIn_inListMode() {
        show(SettingsLayout.LIST)
        goToSettings()
        open("connection")
        compose.onNodeWithTag("host").performScrollTo().performTextReplacement("192.168.7.8")
        compose.waitForIdle()
        back()
        compose.onNodeWithTag("settings_area_list").assertExists()
        open("connection")
        compose.onNodeWithTag("host").assert(hasText("192.168.7.8"))
    }

    // ---- list mode ----

    @Test
    fun listMode_rootShowsFourRowsWithSummaries() {
        show(SettingsLayout.LIST)
        goToSettings()
        compose.onNodeWithTag("settings_area_list").assertExists()
        val ys = listOf("trackers", "display", "connection", "info").map { top("settings_area_$it") }
        assertEquals(ys.sorted(), ys)
        compose.onNodeWithTag("settings_summary_trackers", useUnmergedTree = true).assert(hasText("2 active, 0 hidden"))
        compose
            .onNodeWithTag(
                "settings_summary_display",
                useUnmergedTree = true,
            ).assert(hasText("Time, currency, lock screen, tiles"))
        compose.onNodeWithTag("settings_summary_connection", useUnmergedTree = true).assert(hasText("Not synced yet"))
        compose
            .onNodeWithTag(
                "settings_summary_info",
                useUnmergedTree = true,
            ).assert(hasText("Version ${BuildConfig.VERSION_NAME}"))
        compose.onNodeWithTag("settings_tab_trackers").assertDoesNotExist()
    }

    @Test
    fun listMode_summaries_followTheState() {
        data.trackerList.value = data.trackerList.value.map { if (it.id == "a") it.copy(archived = true) else it }
        h.prefs.setLastSuccess(
            h.clock
                .now()
                .minusSeconds(120)
                .toEpochMilli(),
        )
        show(SettingsLayout.LIST)
        goToSettings()
        compose.onNodeWithTag("settings_summary_trackers", useUnmergedTree = true).assert(hasText("1 active, 1 hidden"))
        compose.onNodeWithTag("settings_summary_connection", useUnmergedTree = true).assert(hasText("Synced 2 min ago"))
    }

    @Test
    fun listMode_withoutSyncServices_saysNotSetUp() {
        show(SettingsLayout.LIST, withSync = false)
        goToSettings()
        compose.onNodeWithTag("settings_summary_connection", useUnmergedTree = true).assert(hasText("Not set up"))
    }

    @Test
    fun listMode_tappingARowOpensItsPage_andBackReturnsToTheList() {
        show(SettingsLayout.LIST)
        goToSettings()
        open("info")
        compose.onNodeWithTag("page_info").assertExists()
        compose.onNodeWithTag("settings_area_list").assertDoesNotExist()
        compose.onNodeWithTag("settings_area_title").assert(hasText("Info"))
        back()
        compose.onNodeWithTag("settings_area_list").assertExists()
        compose.onNodeWithTag("page_info").assertDoesNotExist()
        // Back from the list leaves Settings, as before.
        back()
        compose.onNodeWithTag("tracker_a").assertExists()
    }

    @Test
    fun listMode_theTopBarArrowReturnsToTheList() {
        show(SettingsLayout.LIST)
        goToSettings()
        open("display")
        compose.onNodeWithTag("settings_back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("settings_area_list").assertExists()
    }

    @Test
    fun switchingFromTabsToList_leavesYouOnDisplay_andBackToTabsKeepsDisplay() {
        show()
        goToSettings()
        tab("display")
        compose.onNodeWithTag("layout_list").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(SettingsLayout.LIST, store.layout.value)
        compose.onNodeWithTag("page_display").assertExists()
        compose.onNodeWithTag("settings_area_list").assertDoesNotExist()
        compose.onNodeWithTag("settings_back").assertExists()
        compose.onNodeWithTag("layout_tabs").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("settings_tab_display").assertExists()
        compose.onNodeWithTag("page_display").assertExists()
    }

    // ---- deep links ----

    private fun assertLink(
        layout: SettingsLayout,
        route: String,
        area: String,
        heading: String,
    ) {
        show(layout, openRoute = route)
        compose.onNodeWithTag("settings_content_$area").assertExists()
        compose.onNodeWithTag("page_$area").assertExists()
        compose.onNodeWithTag("heading_$heading").assertIsDisplayed()
        compose.onNodeWithTag("nav_settings").assertIsSelected()
        if (layout == SettingsLayout.LIST) compose.onNodeWithTag("settings_area_list").assertDoesNotExist()
    }

    @Test
    fun deepLink_trackers_tabs() = assertLink(SettingsLayout.TABS, "trackers", "trackers", "active")

    @Test
    fun deepLink_tiles_tabs() = assertLink(SettingsLayout.TABS, "tiles", "display", "tiles")

    @Test
    fun deepLink_lockscreen_tabs() = assertLink(SettingsLayout.TABS, "lockscreen", "display", "lockscreen")

    @Test
    fun deepLink_display_tabs() = assertLink(SettingsLayout.TABS, "display", "display", "general")

    @Test
    fun deepLink_sync_tabs() = assertLink(SettingsLayout.TABS, "sync", "connection", "connection_info")

    @Test
    fun deepLink_diagnostics_tabs() = assertLink(SettingsLayout.TABS, "diagnostics", "info", "app_info")

    @Test
    fun deepLink_connection_info_tabs() =
        assertLink(SettingsLayout.TABS, "connection_info", "connection", "connection_info")

    @Test
    fun deepLink_connection_tabs() = assertLink(SettingsLayout.TABS, "connection", "connection", "connection_info")

    @Test
    fun deepLink_info_tabs() = assertLink(SettingsLayout.TABS, "info", "info", "app_info")

    @Test
    fun deepLink_trackers_list() = assertLink(SettingsLayout.LIST, "trackers", "trackers", "active")

    @Test
    fun deepLink_tiles_list() = assertLink(SettingsLayout.LIST, "tiles", "display", "tiles")

    @Test
    fun deepLink_lockscreen_list() = assertLink(SettingsLayout.LIST, "lockscreen", "display", "lockscreen")

    @Test
    fun deepLink_display_list() = assertLink(SettingsLayout.LIST, "display", "display", "general")

    @Test
    fun deepLink_sync_list() = assertLink(SettingsLayout.LIST, "sync", "connection", "connection_info")

    @Test
    fun deepLink_diagnostics_list() = assertLink(SettingsLayout.LIST, "diagnostics", "info", "app_info")

    @Test
    fun deepLink_connection_info_list() =
        assertLink(SettingsLayout.LIST, "connection_info", "connection", "connection_info")

    @Test
    fun deepLink_connection_list() = assertLink(SettingsLayout.LIST, "connection", "connection", "connection_info")

    @Test
    fun deepLink_info_list() = assertLink(SettingsLayout.LIST, "info", "info", "app_info")

    @Test
    @Config(qualifiers = "w400dp-h400dp")
    fun aSectionLink_scrollsItsHeadingIntoView() {
        show(openRoute = "tiles")
        compose.onNodeWithTag("heading_tiles").assertIsDisplayed()
        compose.onNodeWithTag("slot_0").assertExists()
    }

    @Test
    fun anUnknownKey_opensTheDefaultArea() {
        assertEquals(null, SettingsLinks.resolve("nonsense"))
        var area: SettingsArea? = null
        compose.setContent {
            TrackkyTheme {
                SettingsHost(SettingsLayout.TABS, null, { "" }) {
                    area = it
                    Text(it.key, Modifier.testTag("c"))
                }
            }
        }
        compose.waitForIdle()
        assertEquals(SettingsArea.DEFAULT, area)
    }

    // ---- state ----

    /** Stands in for an area's page: just its key, findable. */
    @Composable
    private fun Marker(area: SettingsArea) = Text(area.key, Modifier.testTag("c_${area.key}"))

    @Test
    fun theChosenTab_survivesRecreation() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            TrackkyTheme {
                SettingsHost(
                    SettingsLayout.TABS,
                    null,
                    { "" },
                ) { Text(it.key, Modifier.testTag("c_${it.key}")) }
            }
        }
        compose.onNodeWithTag("settings_tab_info").performClick()
        compose.onNodeWithTag("c_info").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag("c_info").assertExists()
    }

    @Test
    fun theOpenPage_inListMode_survivesRecreation() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            TrackkyTheme {
                SettingsHost(
                    SettingsLayout.LIST,
                    null,
                    { "s" },
                ) { Text(it.key, Modifier.testTag("c_${it.key}")) }
            }
        }
        compose.onNodeWithTag("settings_area_connection").performClick()
        compose.onNodeWithTag("c_connection").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag("c_connection").assertExists()
        compose.onNodeWithTag("settings_area_list").assertDoesNotExist()
    }

    @Test
    fun theDeepLinkIsAppliedOnce_notAgainAfterRecreation() {
        val restoration = StateRestorationTester(compose)
        val request = SettingsRequest("tiles", SettingsLinks.resolve("tiles")!!)
        restoration.setContent {
            TrackkyTheme {
                SettingsHost(
                    SettingsLayout.TABS,
                    request,
                    { "" },
                ) { Text(it.key, Modifier.testTag("c_${it.key}")) }
            }
        }
        compose.onNodeWithTag("c_display").assertExists()
        compose.onNodeWithTag("settings_tab_info").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag("c_info").assertExists()
    }

    @Test
    fun leavingAndComingBack_keepsTheAreaAsBefore() {
        show()
        goToSettings()
        tab("info")
        compose.onNodeWithTag("nav_main").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("page_info").assertExists()
    }

    @Test
    fun choosingAnArea_isLogged() {
        val lines = mutableListOf<String>()
        val tree =
            object : Timber.Tree() {
                override fun log(
                    priority: Int,
                    tag: String?,
                    message: String,
                    t: Throwable?,
                ) {
                    lines += message
                }
            }
        Timber.plant(tree)
        try {
            show()
            goToSettings()
            tab("info")
        } finally {
            Timber.uproot(tree)
        }
        assertTrue(lines.toString(), "Settings area: info" in lines)
    }
}
