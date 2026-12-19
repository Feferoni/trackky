package se.trackky.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import se.trackky.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class LocalDaysTest {
    @Test
    fun emitsAgainAtEachLocalMidnight_acrossDst() =
        runTest {
            val start = Instant.parse("2027-03-27T20:00:00Z") // 21:00 CET, Mar 27
            val zone = ZoneId.of("Europe/Stockholm")
            val clock =
                object : Clock {
                    override fun now(): Instant = start.plusMillis(currentTime)

                    override fun zone(): ZoneId = zone
                }
            val days = localDays(clock).take(3).toList()
            assertEquals(
                listOf(LocalDate.parse("2027-03-27"), LocalDate.parse("2027-03-28"), LocalDate.parse("2027-03-29")),
                days,
            )
            // Mar 27 21:00 CET -> Mar 29 00:00 CEST is 2 days minus 1 hour of DST, less 21h... check by virtual time:
            // 3h to Mar 28 00:00, then 23h (spring-forward day) to Mar 29 00:00.
            assertEquals(26 * 3_600_000L, currentTime)
        }
}
