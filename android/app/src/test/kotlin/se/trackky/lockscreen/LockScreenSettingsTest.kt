package se.trackky.lockscreen

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.testTracker
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class LockScreenSettingsViewModelTest {
    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val trackers = (1..8).map { testTracker("t$it", sortOrder = it) }
    private val data = FakeTrackkyData(clock, trackers)
    private val store = InMemoryLockScreenStore()
    private val permission = FakeNotificationPermission(granted = true)
    private var changes = 0
    private lateinit var vm: LockScreenSettingsViewModel
    private lateinit var collector: Job

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        vm = LockScreenSettingsViewModel(data, store, permission) { changes++ }
        collector = CoroutineScope(UnconfinedTestDispatcher()).launch { vm.state.collect { } }
    }

    @After
    fun tearDown() {
        collector.cancel()
        Dispatchers.resetMain()
    }

    private fun state(): LockScreenState = vm.state.value

    @Test
    fun picks_keepOrder_andStopAtSix() {
        for (i in listOf(3, 1, 2, 5, 4, 6, 7)) vm.add("t$i")
        val s = state()
        assertEquals(listOf("t3", "t1", "t2", "t5", "t4", "t6"), s.chosen.map { it.id })
        assertTrue(s.maxReached)
        assertEquals(listOf("t7", "t8"), s.available.map { it.id })
    }

    @Test
    fun moveAndRemove_changeTheOrder() {
        vm.add("t1")
        vm.add("t2")
        vm.add("t3")
        vm.moveUp("t3")
        vm.moveDown("t1")
        assertEquals(listOf("t3", "t1", "t2"), store.settings.value.trackerIds)
        vm.moveUp("t2")
        vm.remove("t3")
        assertEquals(listOf("t2", "t1"), store.settings.value.trackerIds)
        assertTrue(changes > 0)
    }

    @Test
    fun archivedTracker_cannotBePicked_andDeletedOneDropsOut() {
        data.trackerList.value = data.trackerList.value.map { if (it.id == "t1") it.copy(archived = true) else it }
        assertFalse("t1" in state().available.map { it.id })
        vm.add("t2")
        data.trackerList.value = data.trackerList.value.filter { it.id != "t2" }
        val s = state()
        assertTrue(s.chosen.isEmpty())
    }

    @Test
    fun turningOn_withPermission_enables() {
        vm.onEnabled(true)
        assertTrue(store.settings.value.enabled)
        assertFalse(state().permissionDenied)
        vm.onEnabled(false)
        assertFalse(store.settings.value.enabled)
    }

    @Test
    fun turningOn_withoutPermission_asksFirst_thenEnablesOnGrant() {
        permission.granted = false
        vm.onEnabled(true)
        assertFalse(store.settings.value.enabled)
        assertTrue(state().permissionRequest)
        vm.onPermissionRequestLaunched()
        permission.granted = true
        vm.onPermissionResult(true)
        assertTrue(store.settings.value.enabled)
        assertFalse(state().permissionDenied)
    }

    @Test
    fun permissionDenied_staysOff_andSaysSo_andRecoversOnResume() {
        permission.granted = false
        vm.onEnabled(true)
        vm.onPermissionResult(false)
        assertFalse(store.settings.value.enabled)
        assertTrue(state().permissionDenied)
        permission.granted = true
        vm.onResume()
        assertFalse(state().permissionDenied)
    }

    @Test
    fun cannotAsk_goesStraightToDenied() {
        val p = FakeNotificationPermission(granted = false, canAsk = false)
        val v = LockScreenSettingsViewModel(data, store, p)
        val job = CoroutineScope(UnconfinedTestDispatcher()).launch { v.state.collect { } }
        v.onEnabled(true)
        assertFalse(store.settings.value.enabled)
        assertTrue(v.state.value.permissionDenied)
        job.cancel()
    }

    @Test
    fun noneLeft_isReportedWhenOnWithoutTrackers() {
        vm.onEnabled(true)
        assertTrue(state().noneLeft)
        vm.add("t1")
        assertFalse(state().noneLeft)
    }

    @Test
    fun showCounts_defaultsOn_andToggles() {
        assertTrue(store.settings.value.showCounts)
        vm.onShowCounts(false)
        assertFalse(store.settings.value.showCounts)
    }
}

@RunWith(RobolectricTestRunner::class)
class SharedPrefsLockScreenStoreTest {
    @Test
    fun choices_surviveANewStoreOverTheSamePreferences() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("lockscreen_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        SharedPrefsLockScreenStore(
            prefs,
        ).update { it.copy(enabled = true, trackerIds = listOf("b", "a"), showCounts = false) }
        val again = SharedPrefsLockScreenStore(prefs).settings.value
        assertEquals(LockScreenSettings(true, listOf("b", "a"), false), again)
    }

    @Test
    fun defaults_areOffEmptyAndCountsOn() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("lockscreen_empty", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        assertEquals(LockScreenSettings(), SharedPrefsLockScreenStore(prefs).settings.value)
    }

    @Test
    fun store_neverKeepsMoreThanSixOrDuplicates() {
        val store = InMemoryLockScreenStore()
        store.update { it.copy(trackerIds = listOf("a", "a", "b", "c", "d", "e", "f", "g")) }
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), store.settings.value.trackerIds)
    }
}
