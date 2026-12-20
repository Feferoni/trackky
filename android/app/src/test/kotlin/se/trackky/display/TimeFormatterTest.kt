package se.trackky.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import se.trackky.FakeClock
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

class TimeFormatterTest {
    private val stockholm = ZoneId.of("Europe/Stockholm")
    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), stockholm)

    private fun formatter(
        setting: TimeFormat,
        phoneIs24: Boolean = false,
        locale: Locale = Locale.US,
    ) = TimeFormatter({ setting }, { phoneIs24 }, clock, { locale })

    private data class Case(
        val name: String,
        val setting: TimeFormat,
        val phoneIs24: Boolean,
        val time: LocalTime,
        val expected: String,
    )

    @Test
    fun time_table() {
        val cases =
            listOf(
                Case("24h afternoon", TimeFormat.H24, false, LocalTime.of(14, 32), "14:32"),
                Case("12h afternoon", TimeFormat.H12, true, LocalTime.of(14, 32), "2:32 PM"),
                Case("phone is 24", TimeFormat.PHONE, true, LocalTime.of(14, 32), "14:32"),
                Case("phone is 12", TimeFormat.PHONE, false, LocalTime.of(14, 32), "2:32 PM"),
                Case("24h just after midnight", TimeFormat.H24, false, LocalTime.of(0, 5), "00:05"),
                Case("12h just after midnight", TimeFormat.H12, true, LocalTime.of(0, 5), "12:05 AM"),
                Case("24h noon", TimeFormat.H24, false, LocalTime.of(12, 0), "12:00"),
                Case("12h noon", TimeFormat.H12, true, LocalTime.of(12, 0), "12:00 PM"),
                Case("phone 12 noon", TimeFormat.PHONE, false, LocalTime.of(12, 0), "12:00 PM"),
                Case("phone 24 midnight", TimeFormat.PHONE, true, LocalTime.of(0, 5), "00:05"),
            )
        for (c in cases) {
            assertEquals(c.name, c.expected, formatter(c.setting, c.phoneIs24).time(c.time))
        }
    }

    @Test
    fun time_ofAnInstant_usesTheGivenZoneOrTheClocks() {
        val at = Instant.parse("2026-06-01T12:32:00Z")
        val f = formatter(TimeFormat.H24)
        assertEquals("14:32", f.time(at))
        assertEquals("12:32", f.time(at, ZoneId.of("UTC")))
    }

    @Test
    fun ampmText_followsTheLocale() {
        val pm = LocalTime.of(14, 32)
        val shown =
            listOf(Locale.US, Locale.forLanguageTag("sv-SE"), Locale.GERMANY)
                .associateWith { formatter(TimeFormat.H12, locale = it).time(pm) }
        assertEquals("2:32 PM", shown.getValue(Locale.US))
        assertEquals("2:32 em", shown.getValue(Locale.forLanguageTag("sv-SE")))
        assertEquals("2:32 PM", shown.getValue(Locale.GERMANY))
        // 24-hour never has the text, whatever the language.
        for (l in shown.keys) assertEquals("14:32", formatter(TimeFormat.H24, locale = l).time(pm))
    }

    @Test
    fun dateTime_keepsTheLocalizedDate() {
        val at = LocalDateTime.of(2026, 6, 1, 14, 32)
        assertEquals("Jun 1, 2026, 2:32 PM", formatter(TimeFormat.H12).dateTime(at))
        assertEquals("Jun 1, 2026, 14:32", formatter(TimeFormat.H24).dateTime(at))
        assertEquals(
            "1 juni 2026, 14:32",
            formatter(TimeFormat.H24, locale = Locale.forLanguageTag("sv-SE")).dateTime(at),
        )
        assertEquals("01.06.2026, 14:32", formatter(TimeFormat.H24, locale = Locale.GERMANY).dateTime(at))
    }

    @Test
    fun dateTime_ofAnInstant_usesTheZone() {
        val at = Instant.parse("2026-06-01T22:30:00Z")
        assertEquals("Jun 2, 2026, 00:30", formatter(TimeFormat.H24).dateTime(at))
    }

    @Test
    fun phoneSetting_isReadOnEveryCall() {
        var is24 = false
        val f = TimeFormatter({ TimeFormat.PHONE }, { is24 }, clock, { Locale.US })
        assertEquals("2:32 PM", f.time(LocalTime.of(14, 32)))
        assertFalse(f.is24Hour())
        is24 = true
        assertEquals("14:32", f.time(LocalTime.of(14, 32)))
        assertTrue(f.is24Hour())
    }

    @Test
    fun storedKey_roundTrips_andUnknownFallsBackToPhone() {
        for (f in TimeFormat.entries) assertEquals(f, TimeFormat.fromKey(f.key))
        assertEquals(TimeFormat.PHONE, TimeFormat.fromKey("nonsense"))
        assertEquals(TimeFormat.PHONE, TimeFormat.fromKey(null))
        assertEquals(TimeFormat.PHONE, TimeFormat.DEFAULT)
    }
}
