package se.trackky.ui.main

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import se.trackky.FakeClock
import se.trackky.ui.trackers.PendingTrackerDelete
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val stockholm = ZoneId.of("Europe/Stockholm")
    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), stockholm) // 12:00 local
    private val a = testTracker("a", "Snus", 0)
    private val b = testTracker("b", "Leaf", 1)
    private val data = FakeTrackkyData(clock, listOf(a, b))
    private val vm by lazy { MainViewModel(data) }

    private fun kotlinx.coroutines.test.TestScope.collectState() = backgroundScope.launch { vm.state.collect {} }

    @Test
    fun initialState_listsTrackersInOrder_withZeroCounts() =
        runTest(mainRule.dispatcher) {
            collectState()
            val s = vm.state.value
            assertTrue(s.loaded)
            assertEquals(listOf("a", "b"), s.tiles.map { it.tracker.id })
            assertEquals(listOf(0, 0), s.tiles.map { it.count })
            assertTrue(s.events.isEmpty())
        }

    @Test
    fun noTrackers_isLoadedAndEmpty() =
        runTest(mainRule.dispatcher) {
            data.trackerList.value = emptyList()
            collectState()
            assertTrue(vm.state.value.loaded)
            assertTrue(
                vm.state.value.tiles
                    .isEmpty(),
            )
        }

    @Test
    fun tap_logsAppEvent_updatesCount_andOffersUndo() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.onTap(a)
            assertEquals(
                1,
                vm.state.value.tiles
                    .first { it.tracker.id == "a" }
                    .count,
            )
            assertEquals(
                0,
                vm.state.value.tiles
                    .first { it.tracker.id == "b" }
                    .count,
            )
            assertEquals(
                "app",
                data.events.value
                    .single()
                    .source,
            )
            val msg = vm.messages.first() as MainMessage.Logged
            assertEquals(
                data.events.value
                    .single()
                    .id,
                msg.eventId,
            )
            assertEquals("Snus", msg.trackerName)
        }

    @Test
    fun undo_softDeletesThatEvent() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.onTap(a)
            vm.onTap(a)
            val first =
                data.events.value
                    .first()
                    .id
            vm.undo(first)
            assertEquals(
                1,
                vm.state.value.tiles
                    .first()
                    .count,
            )
            assertTrue(
                data.events.value
                    .first { it.id == first }
                    .deleted,
            )
            vm.undo(first) // repeated undo is harmless
            assertEquals(
                1,
                vm.state.value.tiles
                    .first()
                    .count,
            )
        }

    @Test
    fun tap_onVanishedTracker_writesNothingAndSendsNoMessage() =
        runTest(mainRule.dispatcher) {
            collectState()
            data.trackerList.value = listOf(b)
            vm.onTap(a)
            assertTrue(data.events.value.isEmpty())
            assertTrue(
                vm.state.value.events
                    .isEmpty(),
            )
        }

    @Test
    fun events_newestFirst_withTrackerNameAndOwnOffsetTime() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.onTap(a)
            clock.set(Instant.parse("2026-06-01T11:30:00Z"))
            vm.onTap(b)
            val rows = vm.state.value.events
            assertEquals(listOf("Leaf", "Snus"), rows.map { it.trackerName })
            assertEquals(LocalTime.of(13, 30), rows[0].time)
            assertEquals(LocalTime.of(12, 0), rows[1].time)
        }

    @Test
    fun deleteFlow_requestThenConfirm_deletes() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.onTap(a)
            val id =
                vm.state.value.events
                    .single()
                    .id
            vm.requestDelete(id)
            assertEquals(
                id,
                vm.state.value.pendingDelete
                    ?.id,
            )
            vm.confirmDelete()
            assertNull(vm.state.value.pendingDelete)
            assertTrue(
                vm.state.value.events
                    .isEmpty(),
            )
            assertEquals(
                0,
                vm.state.value.tiles
                    .first()
                    .count,
            )
        }

    @Test
    fun deleteFlow_dismiss_keepsEvent_andConfirmWithoutRequestIsNoOp() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.onTap(a)
            vm.confirmDelete()
            assertEquals(1, vm.state.value.events.size)
            vm.requestDelete(
                vm.state.value.events
                    .single()
                    .id,
            )
            vm.dismissDelete()
            assertNull(vm.state.value.pendingDelete)
            assertEquals(1, vm.state.value.events.size)
        }

    @Test
    fun midnightRollover_resetsCountsAndList_withoutRestart() =
        runTest(mainRule.dispatcher) {
            clock.set(Instant.parse("2026-06-01T21:59:00Z")) // 23:59 local
            collectState()
            vm.onTap(a)
            assertEquals(
                1,
                vm.state.value.tiles
                    .first()
                    .count,
            )
            clock.set(Instant.parse("2026-06-01T22:00:01Z")) // 00:00:01 June 2 local
            mainRule.dispatcher.scheduler.advanceTimeBy(61_000)
            assertEquals(
                0,
                vm.state.value.tiles
                    .first()
                    .count,
            )
            assertTrue(
                vm.state.value.events
                    .isEmpty(),
            )
            vm.onTap(a)
            assertEquals(
                1,
                vm.state.value.tiles
                    .first()
                    .count,
            )
        }

    private fun order() =
        data.trackerList.value
            .filter { !it.archived }
            .sortedBy { it.sortOrder }
            .map { it.id }

    @Test
    fun tile_hasLastTime_ofTodaysLatestEntry() =
        runTest(mainRule.dispatcher) {
            collectState()
            assertNull(
                vm.state.value.tiles
                    .first()
                    .lastTime,
            )
            vm.onTap(a)
            clock.set(Instant.parse("2026-06-01T12:32:00Z")) // 14:32 local
            vm.onTap(a)
            assertEquals(
                LocalTime.of(14, 32),
                vm.state.value.tiles
                    .first()
                    .lastTime,
            )
            assertNull(
                vm.state.value.tiles
                    .last()
                    .lastTime,
            )
        }

    @Test
    fun reorder_savesTheOrder_andIgnoresAnUnchangedOne() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.reorder(listOf("b", "a"))
            assertEquals(listOf("b", "a"), order())
            assertEquals(
                listOf("b", "a"),
                vm.state.value.tiles
                    .map { it.tracker.id },
            )
            val before = data.trackerList.value
            vm.reorder(listOf("b", "a"))
            assertEquals(before, data.trackerList.value)
        }

    @Test
    fun move_shiftsOnePlace_clampedAtTheEnds() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.move("a", -1) // already first
            assertEquals(listOf("a", "b"), order())
            vm.move("a", 1)
            assertEquals(listOf("b", "a"), order())
            vm.move("a", 5) // already last
            assertEquals(listOf("b", "a"), order())
            vm.move("a", -1)
            assertEquals(listOf("a", "b"), order())
            vm.move("zzz", 1) // unknown id: no change
            assertEquals(listOf("a", "b"), order())
        }

    @Test
    fun hide_archivesTheTracker_andDropsItFromTiles() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.hide("a")
            assertTrue(
                data.trackerList.value
                    .single { it.id == "a" }
                    .archived,
            )
            assertEquals(
                listOf("b"),
                vm.state.value.tiles
                    .map { it.tracker.id },
            )
        }

    @Test
    fun deleteTracker_asksFirst_withTheEntryCount_thenDeletesOnConfirm() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.onTap(a)
            vm.onTap(a)
            vm.onTap(b)
            vm.requestDeleteTracker("a")
            assertEquals(PendingTrackerDelete("a", "Snus", 2), vm.state.value.pendingTrackerDelete)
            assertTrue(data.deleteCalls.isEmpty())
            vm.confirmDeleteTracker()
            assertNull(vm.state.value.pendingTrackerDelete)
            assertEquals(listOf("a"), data.deleteCalls)
            assertEquals(
                listOf("b"),
                vm.state.value.tiles
                    .map { it.tracker.id },
            )
        }

    @Test
    fun deleteTracker_dismissDeletesNothing_andUnknownIdAsksNothing() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.requestDeleteTracker("a")
            vm.dismissDeleteTracker()
            assertNull(vm.state.value.pendingTrackerDelete)
            vm.confirmDeleteTracker() // nothing pending
            vm.requestDeleteTracker("zzz")
            assertNull(vm.state.value.pendingTrackerDelete)
            assertTrue(data.deleteCalls.isEmpty())
        }
}
