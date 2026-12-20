package se.trackky.ui.trackers

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import se.trackky.FakeClock
import se.trackky.data.TrackerColors
import se.trackky.data.TrackerError
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.main.testTracker
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class TrackerViewModelsTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val data =
        FakeTrackkyData(
            clock,
            listOf(testTracker("a", "Snus", 0), testTracker("b", "Leaf", 1), testTracker("c", "Tea", 2)),
        )

    private fun TestScope.edit(id: String?): TrackerEditViewModel {
        val vm = TrackerEditViewModel(data, id)
        backgroundScope.launch { vm.state.collect {} }
        return vm
    }

    private fun TestScope.list(): TrackerListViewModel {
        val vm = TrackerListViewModel(data)
        backgroundScope.launch { vm.state.collect {} }
        return vm
    }

    private fun names() =
        data.trackerList.value
            .filter { !it.archived }
            .sortedBy { it.sortOrder }
            .map { it.name }

    // ---- editor ----

    @Test
    fun newTracker_startsEmptyAndCannotBeSaved_withoutShowingAnErrorYet() =
        runTest(mainRule.dispatcher) {
            val vm = edit(null)
            val s = vm.state.value
            assertTrue(s.loaded && s.isNew)
            assertFalse(s.canSave)
            assertNull(s.nameError)
        }

    @Test
    fun nameValidation_isLive() =
        runTest(mainRule.dispatcher) {
            val vm = edit(null)
            vm.setName("   ")
            assertEquals(TrackerError.NAME_EMPTY, vm.state.value.nameError)
            vm.setName("snus")
            assertEquals(TrackerError.NAME_TAKEN, vm.state.value.nameError)
            assertFalse(vm.state.value.canSave)
            vm.setName("a".repeat(65))
            assertEquals(TrackerError.NAME_TOO_LONG, vm.state.value.nameError)
            vm.setName("  Water ")
            assertNull(vm.state.value.nameError)
            assertTrue(vm.state.value.canSave)
        }

    @Test
    fun save_createsTrackerWithChosenIconAndColor() =
        runTest(mainRule.dispatcher) {
            val vm = edit(null)
            vm.setName(" Water ")
            vm.setIcon("water_drop")
            vm.setColor(TrackerColors.palette[2])
            vm.save()
            assertTrue(vm.state.value.saved)
            val created = data.trackerList.value.last()
            assertEquals(
                listOf("Water", "water_drop", TrackerColors.palette[2]),
                listOf(created.name, created.icon, created.color),
            )
            assertEquals(3, created.sortOrder)
        }

    @Test
    fun save_withInvalidName_doesNothing_andShowsTheError() =
        runTest(mainRule.dispatcher) {
            val vm = edit(null)
            vm.save()
            assertFalse(vm.state.value.saved)
            assertEquals(TrackerError.NAME_EMPTY, vm.state.value.nameError)
            assertEquals(3, data.trackerList.value.size)
        }

    @Test
    fun save_whenRepositoryRefuses_reportsSaveError() =
        runTest(mainRule.dispatcher) {
            val vm = edit(null)
            vm.setName("Fresh")
            vm.setIcon("not_in_the_list")
            vm.save()
            assertFalse(vm.state.value.saved)
            assertEquals(TrackerError.ICON_INVALID, vm.state.value.saveError)
            vm.setIcon("coffee")
            assertNull(vm.state.value.saveError)
        }

    @Test
    fun editExisting_loadsFields_andKeepsOwnNameValid() =
        runTest(mainRule.dispatcher) {
            val vm = edit("b")
            val s = vm.state.value
            assertTrue(s.loaded && !s.isNew)
            assertEquals("Leaf", s.name)
            assertTrue(s.canSave)
            vm.setName("Tea")
            assertEquals(TrackerError.NAME_TAKEN, vm.state.value.nameError)
            vm.setName("Leafy")
            vm.save()
            assertTrue(vm.state.value.saved)
            assertEquals(
                "Leafy",
                data.trackerList.value
                    .first { it.id == "b" }
                    .name,
            )
            assertEquals(
                clock.now().toEpochMilli(),
                data.trackerList.value
                    .first { it.id == "b" }
                    .updatedAt,
            )
        }

    @Test
    fun editUnknownTracker_isReportedNotFound() =
        runTest(mainRule.dispatcher) {
            val vm = edit("ghost")
            assertTrue(vm.state.value.notFound)
            assertFalse(vm.state.value.canSave)
        }

    // ---- list ----

    @Test
    fun list_splitsActiveAndArchived() =
        runTest(mainRule.dispatcher) {
            val vm = list()
            vm.archive("b")
            assertEquals(
                listOf("a", "c"),
                vm.state.value.active
                    .map { it.id },
            )
            assertEquals(
                listOf("b"),
                vm.state.value.archived
                    .map { it.id },
            )
        }

    @Test
    fun restore_putsTrackerLast() =
        runTest(mainRule.dispatcher) {
            val vm = list()
            vm.archive("a")
            vm.restore("a")
            assertEquals(
                listOf("b", "c", "a"),
                vm.state.value.active
                    .map { it.id },
            )
        }

    @Test
    fun restore_withNameClash_reportsErrorUntilDismissed() =
        runTest(mainRule.dispatcher) {
            val vm = list()
            vm.archive("a")
            // The editor refuses a clashing name now; only a sync can bring one in.
            data.trackerList.value = data.trackerList.value + testTracker("x", "snus", 3)
            vm.restore("a")
            assertEquals(TrackerError.NAME_TAKEN, vm.state.value.error)
            assertEquals(
                listOf("a"),
                vm.state.value.archived
                    .map { it.id },
            )
            vm.dismissError()
            assertNull(vm.state.value.error)
        }

    private fun activeIds() =
        data.trackerList.value
            .filter { !it.archived }
            .sortedBy { it.sortOrder }
            .map { it.id }

    @Test
    fun move_reordersThroughTheSharedRules_andIgnoresTheEnds() =
        runTest(mainRule.dispatcher) {
            val vm = list()
            vm.move("a", 1)
            assertEquals(listOf("b", "a", "c"), activeIds())
            vm.move("b", -1) // already first: nothing changes
            assertEquals(listOf("b", "a", "c"), activeIds())
            vm.move("c", 1) // already last
            assertEquals(listOf("b", "a", "c"), activeIds())
            vm.move("ghost", 1)
            assertEquals(listOf("b", "a", "c"), activeIds())
            vm.move("c", -2)
            assertEquals(listOf("c", "b", "a"), activeIds())
        }

    @Test
    fun delete_asksFirst_andOnlyConfirmDeletes() =
        runTest(mainRule.dispatcher) {
            val vm = list()
            vm.requestDelete("b")
            assertEquals(
                "b",
                vm.state.value.pendingDelete
                    ?.id,
            )
            assertEquals(
                "Leaf",
                vm.state.value.pendingDelete
                    ?.name,
            )
            assertTrue(data.deleteCalls.isEmpty())
            vm.dismissDelete()
            assertNull(vm.state.value.pendingDelete)
            assertTrue(data.deleteCalls.isEmpty())
            vm.requestDelete("b")
            vm.confirmDelete()
            assertEquals(listOf("b"), data.deleteCalls)
            assertNull(vm.state.value.pendingDelete)
        }

    @Test
    fun delete_works_forAHiddenTrackerToo_andIgnoresAnUnknownId() =
        runTest(mainRule.dispatcher) {
            val vm = list()
            vm.archive("a")
            vm.requestDelete("a")
            assertEquals(
                "a",
                vm.state.value.pendingDelete
                    ?.id,
            )
            vm.confirmDelete()
            assertEquals(listOf("a"), data.deleteCalls)
            vm.requestDelete("ghost")
            assertNull(vm.state.value.pendingDelete)
            vm.confirmDelete() // nothing pending: nothing happens
            assertEquals(listOf("a"), data.deleteCalls)
        }

    @Test
    fun moved_isPureAndClampsAtTheEnds() {
        val ids = listOf("a", "b", "c")
        assertEquals(listOf("b", "a", "c"), TrackerAdmin.moved(ids, "a", 1))
        assertEquals(listOf("c", "a", "b"), TrackerAdmin.moved(ids, "c", -2))
        assertEquals(listOf("b", "c", "a"), TrackerAdmin.moved(ids, "a", 99))
        assertNull(TrackerAdmin.moved(ids, "a", -1))
        assertNull(TrackerAdmin.moved(ids, "c", 1))
        assertNull(TrackerAdmin.moved(ids, "x", 1))
        assertNull(TrackerAdmin.moved(emptyList(), "a", 1))
    }
}
