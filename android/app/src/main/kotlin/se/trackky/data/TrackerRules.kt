package se.trackky.data

import se.trackky.icons.CustomIcons
import se.trackky.icons.TrackerIcons
import java.util.Locale

/** Why a tracker change was refused. */
enum class TrackerError {
    NAME_EMPTY,
    NAME_TOO_LONG,
    NAME_TAKEN,
    ICON_INVALID,
    COLOR_INVALID,
    NOT_FOUND,
}

/** Outcome of a tracker write: the stored row, or the reason nothing was written. */
sealed interface TrackerResult {
    data class Saved(
        val tracker: Tracker,
    ) : TrackerResult

    data class Invalid(
        val error: TrackerError,
    ) : TrackerResult
}

/** The tracker colors the editor offers (ARGB).  */
object TrackerColors {
    val palette: List<Int> =
        listOf(
            0xFF1E88E5.toInt(), // blue
            0xFF43A047.toInt(), // green
            0xFFE53935.toInt(), // red
            0xFFFB8C00.toInt(), // orange
            0xFFFDD835.toInt(), // yellow
            0xFF8E24AA.toInt(), // purple
            0xFF00ACC1.toInt(), // cyan
            0xFFD81B60.toInt(), // pink
            0xFF6D4C41.toInt(), // brown
            0xFF546E7A.toInt(), // blue grey
            0xFF3949AB.toInt(), // indigo
            0xFF7CB342.toInt(), // light green
        )
}

/** Validation shared by the repository (authoritative) and the editor (live feedback). */
object TrackerRules {
    const val MAX_NAME_LENGTH = 64

    fun normalizeName(raw: String): String = raw.trim()

    /** What two names are compared by: trimmed and lower-cased with [Locale.ROOT], so it never depends on the device language. */
    fun nameKey(raw: String): String = normalizeName(raw).lowercase(Locale.ROOT)

    /**
     * Checks [raw] after trimming. [otherLiveNames] are the names of the live trackers (archived ones
     * included, deleted ones not) that are not the one being edited; names are compared with [nameKey].
     */
    fun nameError(
        raw: String,
        otherLiveNames: Collection<String>,
    ): TrackerError? {
        val name = normalizeName(raw)
        return when {
            name.isEmpty() -> TrackerError.NAME_EMPTY
            name.length > MAX_NAME_LENGTH -> TrackerError.NAME_TOO_LONG
            otherLiveNames.any { nameKey(it) == nameKey(name) } -> TrackerError.NAME_TAKEN
            else -> null
        }
    }

    /** A bundled icon, or an uploaded one (`custom_<hex>`; its file may be missing on this device, see TrackerIcon). */
    fun iconError(key: String): TrackerError? =
        if (TrackerIcons.isAllowed(key) || CustomIcons.isCustomKey(key)) null else TrackerError.ICON_INVALID

    fun colorError(color: Int): TrackerError? = if (color in TrackerColors.palette) null else TrackerError.COLOR_INVALID
}
