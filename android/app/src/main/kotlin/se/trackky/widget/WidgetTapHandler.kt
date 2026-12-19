package se.trackky.widget

import se.trackky.Clock
import se.trackky.data.EventSource
import se.trackky.data.TrackkyData
import timber.log.Timber

/** Logs a widget tap through the shared repository. The Glance callback is a thin adapter around this. */
class WidgetTapHandler(
    private val data: TrackkyData,
    private val clock: Clock,
) {
    private val lastTapMs = HashMap<String, Long>()

    /**
     * Records one event with source `widget`. Returns false when nothing was logged: the tracker is
     * archived or gone, or this is a repeat delivery of the same tap within [DEBOUNCE_MS].
     * Only the widget id and tracker id are logged.
     */
    suspend fun onTap(
        trackerId: String,
        widgetId: Int,
    ): Boolean {
        val nowMs = clock.now().toEpochMilli()
        val previous = synchronized(lastTapMs) { lastTapMs.put(trackerId, nowMs) }
        if (previous != null && nowMs - previous in 0 until DEBOUNCE_MS) {
            Timber.i("widget tap ignored, duplicate widget=%d tracker=%s", widgetId, trackerId)
            return false
        }
        val tracker = data.tracker(trackerId)
        if (tracker == null || tracker.archived) {
            Timber.w("widget tap ignored, tracker removed widget=%d tracker=%s", widgetId, trackerId)
            return false
        }
        return try {
            data.logEvent(trackerId, EventSource.WIDGET)
            Timber.i("widget tap logged widget=%d tracker=%s", widgetId, trackerId)
            true
        } catch (e: IllegalArgumentException) {
            Timber.w(e, "widget tap for unknown widget=%d tracker=%s", widgetId, trackerId)
            false
        }
    }

    companion object {
        const val DEBOUNCE_MS = 250L
    }
}
