package se.trackky.widget

import androidx.annotation.DrawableRes
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import se.trackky.data.TrackkyData
import se.trackky.icons.TrackerIcons
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** What one widget draws. */
sealed interface WidgetModel {
    /** Nothing read yet; drawn blank for the first frame. */
    data object Loading : WidgetModel

    /** The chosen tracker is archived, deleted, or none was chosen. */
    data object Removed : WidgetModel

    data class Tracker(
        val id: String,
        val name: String,
        @DrawableRes val iconRes: Int,
        /** Tracker colour as ARGB. */
        val color: Int,
        val count: Int,
        /** Time of the latest entry today, in the offset it was logged in; null when none today. */
        val lastAt: OffsetDateTime?,
        /** The tracker's icon key; an uploaded one (`custom_<hex>`) is drawn from its file, [iconRes] is the fallback. */
        val iconKey: String = "",
    ) : WidgetModel
}

/** Per-widget choice of tracker, kept in the widget's Glance state. */
object WidgetTracker {
    val KEY = stringPreferencesKey("tracker_id")
}

/**
 * The widget's live model. Collected inside the Glance session so every change to trackers or today's
 * events (tap, tile, app, undo, delete, sync merge, midnight) redraws it; never a one-off snapshot.
 */
fun widgetModelFlow(
    data: TrackkyData,
    trackerId: String?,
): Flow<WidgetModel> {
    if (trackerId == null) return flowOf(WidgetModel.Removed)
    return combine(data.allTrackers(), data.todayEvents()) { trackers, events ->
        val tracker = trackers.firstOrNull { it.id == trackerId }
        if (tracker == null || tracker.archived) {
            WidgetModel.Removed
        } else {
            val mine = events.filter { it.trackerId == trackerId }
            val last = mine.maxByOrNull { it.timestampUtc }
            WidgetModel.Tracker(
                id = tracker.id,
                name = tracker.name,
                iconRes = TrackerIcons.drawableFor(tracker.icon),
                color = tracker.color,
                iconKey = tracker.icon,
                count = mine.size,
                lastAt =
                    last?.let {
                        Instant
                            .ofEpochMilli(it.timestampUtc)
                            .atOffset(ZoneOffset.ofTotalSeconds(it.utcOffsetMinutes * SECONDS_PER_MINUTE))
                    },
            )
        }
    }.distinctUntilChanged()
}

private const val SECONDS_PER_MINUTE = 60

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
