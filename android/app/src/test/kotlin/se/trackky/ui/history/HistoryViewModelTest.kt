package se.trackky.ui.history

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import se.trackky.FakeClock
import se.trackky.data.EventSource
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.main.testTracker
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModelTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val clock = FakeClock(Instant.parse("2026-06-10T10:00:00Z"), ZoneId.of("Europe/Stockholm"))
    private val data = FakeTrackkyData(clock, listOf(testTracker("a", "Snus", 0), testTracker("b", "Leaf", 1)))
    private val vm by lazy { HistoryViewModel(data, clock) }

    private fun kotlinx.coroutines.test.TestScope.collectState() = backgroundScope.launch { vm.state.collect {} }

    /** Logs one event per tracker id at [iso] (UTC), in order. */
    private suspend fun log(vararg entries: Pair<String, String>) {
        for ((tracker, iso) in entries) {
            clock.set(Instant.parse(iso))
            data.logEvent(tracker, EventSource.APP)
        }
        clock.set(Instant.parse("2026-06-10T10:00:00Z"))
    }

    private fun ids(s: HistoryUiState) = s.items.filterIsInstance<HistoryItem.Row>().map { it.row.id }

    @Test
    fun listsNewestFirst_underDayHeaders() =
        runTest(mainRule.dispatcher) {
            log("a" to "2026-06-09T08:00:00Z", "b" to "2026-06-10T08:00:00Z", "a" to "2026-06-10T09:00:00Z")
            collectState()
            val s = vm.state.value
            assertTrue(s.loaded)
            assertEquals(3, s.matchCount)
            assertEquals(2, s.items.count { it is HistoryItem.Header })
            assertEquals(DayKind.TODAY, (s.items[0] as HistoryItem.Header).kind)
            assertEquals(listOf("e2", "e1", "e0"), ids(s))
        }

    @Test
    fun filter_byTrackersAndRange_andClear() =
        runTest(mainRule.dispatcher) {
            log("a" to "2026-06-01T08:00:00Z", "b" to "2026-06-09T08:00:00Z", "a" to "2026-06-10T08:00:00Z")
            collectState()
            vm.applyFilter(HistoryFilter(setOf("a")))
            assertEquals(listOf("e2", "e0"), ids(vm.state.value))
            vm.applyFilter(HistoryFilter(setOf("a"), HistoryRange.Days7))
            assertEquals(listOf("e2"), ids(vm.state.value))
            assertEquals(1, vm.state.value.matchCount)
            vm.clearFilter()
            assertEquals(3, vm.state.value.matchCount)
            assertFalse(vm.state.value.filter.isActive)
        }

    @Test
    fun invalidCustomRange_isRefused() =
        runTest(mainRule.dispatcher) {
            log("a" to "2026-06-10T08:00:00Z")
            collectState()
            vm.openFilter()
            val bad =
                HistoryFilter(
                    range =
                        HistoryRange.Custom(
                            LocalDateTime.parse("2026-06-10T12:00"),
                            LocalDateTime.parse("2026-06-10T11:00"),
                        ),
                )
            vm.applyFilter(bad)
            assertFalse(vm.state.value.filter.isActive)
            assertTrue(vm.state.value.filterOpen)
        }

    @Test
    fun filterSheet_closesOnApplyAndStateSurvivesInTheViewModel() =
        runTest(mainRule.dispatcher) {
            collectState()
            vm.openFilter()
            assertTrue(vm.state.value.filterOpen)
            vm.applyFilter(HistoryFilter(setOf("b")))
            assertFalse(vm.state.value.filterOpen)
            vm.openFilter()
            vm.closeFilter()
            assertEquals(setOf("b"), vm.state.value.filter.trackerIds)
        }

    @Test
    fun selectMode_transitions() =
        runTest(mainRule.dispatcher) {
            log("a" to "2026-06-10T08:00:00Z", "a" to "2026-06-10T09:00:00Z")
            collectState()
            vm.toggle("e0") // not selecting: ignored
            assertFalse(vm.state.value.selecting)
            vm.startSelecting("e0")
            assertTrue(vm.state.value.selecting)
            assertEquals(setOf("e0"), vm.state.value.selected)
            vm.toggle("e1")
            assertEquals(setOf("e0", "e1"), vm.state.value.selected)
            vm.toggle("e0")
            vm.toggle("e1")
            assertTrue(vm.state.value.selecting) // stays in select mode with nothing selected
            vm.requestDelete()
            assertFalse(vm.state.value.confirmDelete) // nothing to delete
            vm.exitSelecting()
            assertFalse(vm.state.value.selecting)
            assertTrue(
                vm.state.value.selected
                    .isEmpty(),
            )
        }

    @Test
    fun selectAll_selectsEveryMatch_notOnlyLoaded_andRespectsTheFilter() =
        runTest(mainRule.dispatcher) {
            log("a" to "2026-06-10T08:00:00Z", "b" to "2026-06-10T08:30:00Z", "a" to "2026-06-10T09:00:00Z")
            collectState()
            vm.applyFilter(HistoryFilter(setOf("a")))
            vm.startSelecting("e0")
            vm.selectAll()
            assertEquals(setOf("e0", "e2"), vm.state.value.selected)
            vm.exitSelecting()
            vm.selectAll() // not in select mode: ignored
            assertTrue(
                vm.state.value.selected
                    .isEmpty(),
            )
        }

    @Test
    fun changingTheFilter_clearsTheSelection_butKeepsSelectMode() =
        runTest(mainRule.dispatcher) {
            log("a" to "2026-06-10T08:00:00Z")
            collectState()
            vm.startSelecting("e0")
            vm.applyFilter(HistoryFilter(setOf("b")))
            assertTrue(vm.state.value.selecting)
            assertTrue(
                vm.state.value.selected
                    .isEmpty(),
            )
        }

    @Test
    fun delete_needsConfirmation_thenDeletesTheSelectionInOneCall() =
        runTest(mainRule.dispatcher) {
            log("a" to "2026-06-10T08:00:00Z", "a" to "2026-06-10T09:00:00Z", "b" to "2026-06-10T09:30:00Z")
            collectState()
            vm.startSelecting("e0")
            vm.toggle("e2")
            vm.requestDelete()
            assertTrue(vm.state.value.confirmDelete)
            vm.dismissDelete()
            assertTrue(data.bulkDeletes.isEmpty())
            assertEquals(setOf("e0", "e2"), vm.state.value.selected)
            vm.requestDelete()
            vm.confirmDelete()
            assertEquals(listOf(setOf("e0", "e2")), data.bulkDeletes.map { it.toSet() })
            assertEquals(listOf("e1"), ids(vm.state.value))
            assertFalse(vm.state.value.selecting)
            assertEquals(1, vm.state.value.matchCount)
        }

    @Test
    fun loadMore_growsTheWindowOnlyWhenItIsFull() =
        runTest(mainRule.dispatcher) {
            log("a" to "2026-06-10T08:00:00Z")
            collectState()
            vm.loadMore() // 1 loaded of a 200 window: nothing more to load
            assertEquals(listOf("e0"), ids(vm.state.value))
            repeat(PAGE_SIZE + 5) { data.logEvent("a", EventSource.APP) }
            assertEquals(PAGE_SIZE, ids(vm.state.value).size)
            vm.loadMore()
            assertEquals(PAGE_SIZE + 6, ids(vm.state.value).size)
            assertEquals(PAGE_SIZE + 6, vm.state.value.matchCount)
        }
}
