package se.trackky.tile

import androidx.annotation.DrawableRes
import kotlinx.coroutines.flow.first
import se.trackky.Clock
import se.trackky.data.EventSource
import se.trackky.data.TrackkyData
import se.trackky.icons.TrackerIcons
import timber.log.Timber

/** What a tile should show. */
sealed interface TileModel {
    /** Slot not set up, or its tracker is archived or gone: show as unavailable and open settings on tap. */
    data object Unavailable : TileModel

    data class Active(
        val trackerId: String,
        val name: String,
        @DrawableRes val iconRes: Int,
        val count: Int,
        /** The tracker's icon key; an uploaded one is drawn from its file, [iconRes] is the fallback. */
        val iconKey: String = "",
    ) : TileModel
}

/** Tile logic as a plain class; the TileService subclasses are thin adapters around it. */
class TileActionHandler(
    private val data: TrackkyData,
    private val slots: TileSlotStore,
    private val clock: Clock,
) {
    private val lastTapMs = HashMap<Int, Long>()

    /** Current state of [slot]. The count is read fresh, so it is correct after midnight. */
    suspend fun model(slot: Int): TileModel {
        val id = slots.trackerFor(slot) ?: return TileModel.Unavailable
        val tracker = data.tracker(id)
        if (tracker == null || tracker.archived) return TileModel.Unavailable
        return TileModel.Active(
            tracker.id,
            tracker.name,
            TrackerIcons.drawableFor(tracker.icon),
            data.todayCount(tracker.id).first(),
            tracker.icon,
        )
    }

    /**
     * Logs one event with source `tile` for [slot] and returns the refreshed model. Nothing is logged
     * for an unavailable slot or a repeat delivery within [DEBOUNCE_MS].
     */
    suspend fun onTap(slot: Int): TileModel {
        val current = model(slot)
        if (current !is TileModel.Active) {
            Timber.i("tile tap ignored, slot=%d unavailable", slot)
            return current
        }
        val nowMs = clock.now().toEpochMilli()
        val previous = synchronized(lastTapMs) { lastTapMs.put(slot, nowMs) }
        if (previous != null && nowMs - previous in 0 until DEBOUNCE_MS) {
            Timber.i("tile tap ignored, duplicate slot=%d", slot)
            return current
        }
        return try {
            data.logEvent(current.trackerId, EventSource.TILE)
            Timber.i("tile tap logged slot=%d tracker=%s", slot, current.trackerId)
            model(slot)
        } catch (e: IllegalArgumentException) {
            Timber.w(e, "tile tap for unknown tracker=%s", current.trackerId)
            TileModel.Unavailable
        }
    }

    companion object {
        const val DEBOUNCE_MS = 250L
    }
}
