package se.trackky.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import se.trackky.cost.Money
import se.trackky.data.Event
import se.trackky.data.EventSource
import se.trackky.data.Tracker
import se.trackky.ui.history.HistoryItem
import se.trackky.ui.history.groupByDay
import java.time.LocalDate

class CostDisplayTest {
    private fun e(
        id: String,
        micros: Long?,
        currency: String?,
    ) = Event(id, "t", 1_000, 0, EventSource.APP.wireName, false, true, 1, 1, micros, currency)

    @Test
    fun todayCosts_sumPerCurrency_andSkipEventsWithoutACost() {
        val sums =
            listOf(
                e("1", 2_300_000, "SEK"),
                e("2", 2_300_000, "SEK"),
                e("3", null, null),
                e("4", 1_000_000, "EUR"),
            ).todayCosts()
        assertEquals(listOf(Money(1_000_000, "EUR"), Money(4_600_000, "SEK")), sums)
        assertEquals(emptyList<Money>(), listOf(e("5", null, null)).todayCosts())
    }

    @Test
    fun historyRows_showEachEventsStampedCost() {
        val tracker = Tracker("t", "Snus", "star", 0, 0, false, 1, 1)
        val items =
            groupByDay(
                listOf(e("1", 2_300_000, "SEK"), e("2", null, null)),
                mapOf("t" to tracker),
                LocalDate.of(1970, 1, 1),
            )
        val rows = items.filterIsInstance<HistoryItem.Row>().map { it.row }
        assertEquals(Money(2_300_000, "SEK"), rows[0].cost)
        assertNull(rows[1].cost)
    }
}
