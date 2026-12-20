package se.trackky.ui.main

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import se.trackky.FakeClock
import se.trackky.cost.Money
import se.trackky.cost.const
import se.trackky.cost.group
import se.trackky.data.EventSource
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class CostTileTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val withCost = testTracker("a", "Coffee", 0).copy(costFormula = group(const("5")))
    private val without = testTracker("b", "Walk", 1)
    private val data = FakeTrackkyData(clock, listOf(withCost, without))

    @Test
    fun aTrackerWithAFormula_showsTodaysCost_othersShowNone() =
        runTest(mainRule.dispatcher) {
            val vm = MainViewModel(data)
            backgroundScope.launch { vm.state.collect {} }
            val now = clock.now().toEpochMilli()

            fun ev(
                id: String,
                tracker: String,
                micros: Long?,
            ) = se.trackky.data
                .Event(
                    id,
                    tracker,
                    now,
                    0,
                    EventSource.APP.wireName,
                    false,
                    false,
                    now,
                    now,
                    micros,
                    micros?.let {
                        "SEK"
                    },
                )
            data.events.value =
                listOf(ev("1", "a", 5_000_000), ev("2", "a", 5_000_000), ev("3", "b", 1_000_000), ev("4", "a", null))
            val tiles =
                vm.state.value.tiles
                    .associateBy { it.tracker.id }
            assertEquals(listOf(Money(10_000_000, "SEK")), tiles.getValue("a").costs)
            assertEquals(emptyList<Money>(), tiles.getValue("b").costs)
        }
}
