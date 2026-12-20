package se.trackky.ui.settings

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.display.DisplayServices
import se.trackky.display.InMemoryTimeFormatStore
import se.trackky.display.SettingsLayout
import se.trackky.display.TimeFormat
import se.trackky.ui.theme.TrackkyTheme
import timber.log.Timber

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DisplaySettingsTest {
    @get:Rule
    val compose = createComposeRule()

    private val store = InMemoryTimeFormatStore()
    private var phoneIs24 = true
    private var changes = 0
    private val services = DisplayServices(store, { phoneIs24 }) { changes++ }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun default_isPhoneSetting_andTheLabelShowsThePhonesMode() =
        runTest(UnconfinedTestDispatcher()) {
            val vm = DisplaySettingsViewModel(services)
            backgroundScope.launch { vm.state.collect {} }
            assertEquals(TimeFormat.PHONE, vm.state.value.timeFormat)
            assertEquals(true, vm.state.value.phoneIs24)
            phoneIs24 = false
            vm.onResume()
            assertEquals(false, vm.state.value.phoneIs24)
        }

    @Test
    fun choice_persistsInTheStore_andRedrawsSurfacesOnce() =
        runTest(UnconfinedTestDispatcher()) {
            val vm = DisplaySettingsViewModel(services)
            backgroundScope.launch { vm.state.collect {} }
            vm.onTimeFormat(TimeFormat.H12)
            vm.onTimeFormat(TimeFormat.H12)
            assertEquals(TimeFormat.H12, store.format.value)
            assertEquals(TimeFormat.H12, vm.state.value.timeFormat)
            assertEquals(1, changes)
        }

    @Test
    fun screen_listsThreeChoices_withTheCurrentPhoneMode_andClicksChoose() {
        var chosen: TimeFormat? = null
        compose.setContent {
            TrackkyTheme { DisplayGeneral(DisplayState(phoneIs24 = true), { chosen = it }, {}) }
        }
        compose.onNodeWithText("Time format").assertExists()
        compose.onNodeWithText("Phone setting (now 24-hour)").assertExists()
        compose.onNodeWithText("24-hour (14:32)").assertExists()
        compose.onNodeWithText("12-hour (2:32 PM)").performClick()
        assertEquals(TimeFormat.H12, chosen)
    }

    @Test
    fun screen_saysTwelveHourWhenThePhoneIs() {
        compose.setContent { TrackkyTheme { DisplayGeneral(DisplayState(phoneIs24 = false), {}, {}) } }
        compose.onNodeWithText("Phone setting (now 12-hour)").assertExists()
    }

    @Test
    fun layout_defaultsToTabs_persistsInTheStore_andNeedsNoRedraw() =
        runTest(UnconfinedTestDispatcher()) {
            val vm = DisplaySettingsViewModel(services)
            backgroundScope.launch { vm.state.collect {} }
            assertEquals(SettingsLayout.TABS, vm.state.value.layout)
            vm.onLayout(SettingsLayout.LIST)
            vm.onLayout(SettingsLayout.LIST)
            assertEquals(SettingsLayout.LIST, store.layout.value)
            assertEquals(SettingsLayout.LIST, vm.state.value.layout)
            assertEquals(0, changes)
            vm.onLayout(SettingsLayout.TABS)
            assertEquals(SettingsLayout.TABS, store.layout.value)
        }

    @Test
    fun screen_offersTabsAndList_andClicksChoose() {
        var chosen: SettingsLayout? = null
        compose.setContent {
            TrackkyTheme { DisplayGeneral(DisplayState(layout = SettingsLayout.TABS), {}, { chosen = it }) }
        }
        compose.onNodeWithText("Settings layout").assertExists()
        compose.onNodeWithTag("layout_tabs").assertIsSelected()
        compose.onNodeWithTag("layout_list").performClick()
        assertEquals(SettingsLayout.LIST, chosen)
    }

    @Test
    fun layoutChange_isLogged() {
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
            DisplaySettingsViewModel(services).onLayout(SettingsLayout.LIST)
        } finally {
            Timber.uproot(tree)
        }
        assertEquals(listOf("Settings layout: list"), lines)
    }

    @Test
    fun currency_isStored_andChangesNothingElse() =
        runTest(UnconfinedTestDispatcher()) {
            val vm = DisplaySettingsViewModel(services)
            backgroundScope.launch { vm.state.collect {} }
            assertEquals("SEK", vm.state.value.currency)
            vm.onCurrency("EUR")
            vm.onCurrency("not-a-code")
            vm.onCurrency("XXQ")
            assertEquals("EUR", store.currency.value)
            assertEquals("EUR", vm.state.value.currency)
            assertEquals(0, changes) // only new taps are affected: no redraw
        }

    @Test
    fun currencyList_isSearchable_andPicksACode() {
        val picked = mutableListOf<String>()
        compose.setContent {
            TrackkyTheme { DisplayGeneral(DisplayState(currency = "SEK"), {}, {}, { picked += it }) }
        }
        compose.onNodeWithTag("currency_current").assertExists()
        compose.onNodeWithTag("currency_change").performClick()
        compose.onNodeWithTag("currency_search").performTextInput("kuwait")
        compose.onNodeWithTag("currency_KWD").performClick()
        assertEquals(listOf("KWD"), picked)
    }
}
