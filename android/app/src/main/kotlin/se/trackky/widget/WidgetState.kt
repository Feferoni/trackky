package se.trackky.widget

import androidx.annotation.DrawableRes
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import se.trackky.data.Tracker
import se.trackky.icons.TrackerIcons

/** What one widget button shows. */
data class WidgetItem(
    val id: String,
    val name: String,
    @DrawableRes val iconRes: Int,
    /** Tracker colour as ARGB. */
    val color: Int,
    val count: Int,
)

/** Per-widget choice of trackers, kept in the widget's Glance state. Absent means "all active trackers". */
object WidgetSelection {
    val KEY = stringSetPreferencesKey("tracker_ids")

    fun read(prefs: Preferences): Set<String>? = prefs[KEY]

    /**
     * What to store for [selected] out of [activeIds]: null (meaning "all", so trackers added later
     * appear automatically) when everything is selected, otherwise the chosen ids.
     */
    fun toStore(
        selected: Set<String>,
        activeIds: Collection<String>,
    ): Set<String>? = if (selected.containsAll(activeIds)) null else selected.intersect(activeIds.toSet())
}

/**
 * Buttons for the widget: active trackers (already in display order) restricted to [selected]
 * (null = all), with today's count. Archived or deleted trackers drop out of a stored selection.
 */
fun buildWidgetItems(
    trackers: List<Tracker>,
    selected: Set<String>?,
    counts: Map<String, Int>,
): List<WidgetItem> =
    trackers
        .filter { !it.archived && (selected == null || it.id in selected) }
        .map { WidgetItem(it.id, it.name, TrackerIcons.drawableFor(it.icon), it.color, counts[it.id] ?: 0) }

/** Black or white, whichever reads better on [color]. */
fun contentColorFor(color: Int): Int {
    val r = (color shr RED_SHIFT) and CHANNEL
    val g = (color shr GREEN_SHIFT) and CHANNEL
    val b = color and CHANNEL
    val luminance = (LUMA_R * r + LUMA_G * g + LUMA_B * b) / CHANNEL
    return if (luminance > LUMA_THRESHOLD) BLACK else WHITE
}

private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val CHANNEL = 0xFF
private const val LUMA_R = 0.299
private const val LUMA_G = 0.587
private const val LUMA_B = 0.114
private const val LUMA_THRESHOLD = 0.6
private const val BLACK = 0xFF000000.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()
