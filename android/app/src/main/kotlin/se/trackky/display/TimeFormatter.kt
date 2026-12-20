package se.trackky.display

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import se.trackky.Clock
import se.trackky.SystemClock
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** How the user wants times of day shown. [key] is what is stored. */
enum class TimeFormat(
    val key: String,
) {
    /** Follow Android's "Use 24-hour format" switch. The default. */
    PHONE("phone"),
    H24("h24"),
    H12("h12"),
    ;

    companion object {
        val DEFAULT = PHONE

        fun fromKey(key: String?): TimeFormat = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/**
 * The one place a time of day is turned into text. [setting] and [phoneIs24] are read on every call, so a change in
 * this app or in Android's settings shows without a restart. Dates stay localized; only the time part changes.
 */
class TimeFormatter(
    private val setting: () -> TimeFormat,
    private val phoneIs24: () -> Boolean,
    private val clock: Clock = SystemClock,
    private val locale: () -> Locale = { Locale.getDefault(Locale.Category.FORMAT) },
) {
    /** True when times are shown on the 24-hour clock right now (also what the time picker uses). */
    fun is24Hour(): Boolean =
        when (setting()) {
            TimeFormat.H24 -> true
            TimeFormat.H12 -> false
            TimeFormat.PHONE -> phoneIs24()
        }

    fun time(time: LocalTime): String = timePattern().format(time)

    fun time(
        at: Instant,
        zone: ZoneId = clock.zone(),
    ): String = timePattern().format(at.atZone(zone))

    /** The localized date, then the time. */
    fun dateTime(dateTime: LocalDateTime): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale()).format(dateTime) +
            ", " + time(dateTime.toLocalTime())

    fun dateTime(
        at: Instant,
        zone: ZoneId = clock.zone(),
    ): String = dateTime(LocalDateTime.ofInstant(at, zone))

    private fun timePattern(): DateTimeFormatter =
        DateTimeFormatter.ofPattern(if (is24Hour()) "HH:mm" else "h:mm a", locale())

    companion object {
        /** Follows the phone's setting; used where no choice is wired in (previews, tests). */
        fun phone(context: Context): TimeFormatter =
            TimeFormatter({ TimeFormat.PHONE }, { DateFormat.is24HourFormat(context) })

        /** The formatter backed by the user's stored choice. */
        fun stored(
            context: Context,
            store: TimeFormatStore,
            clock: Clock = SystemClock,
        ): TimeFormatter = TimeFormatter({ store.format.value }, { DateFormat.is24HourFormat(context) }, clock)
    }
}

/** The formatter the screens use; the nav host provides it. */
val LocalTimeFormatter = compositionLocalOf<TimeFormatter?> { null }

/** The provided formatter, or one that follows the phone when none is provided. */
@Composable
fun currentTimeFormatter(): TimeFormatter {
    val provided = LocalTimeFormatter.current
    val context = LocalContext.current
    return provided ?: remember(context) { TimeFormatter.phone(context) }
}
