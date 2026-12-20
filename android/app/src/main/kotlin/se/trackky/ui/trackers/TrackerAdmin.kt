package se.trackky.ui.trackers

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import se.trackky.data.Tracker
import se.trackky.data.TrackerResult
import se.trackky.data.TrackkyData
import timber.log.Timber

/** A tracker waiting for delete confirmation, with how many entries the delete would wipe. */
data class PendingTrackerDelete(
    val id: String,
    val name: String,
    val entryCount: Int,
)

/**
 * What can be done to the trackers (reorder, hide, unhide, delete with confirmation). Home and Settings → Trackers
 * both use it, so there is one copy of the rules. One instance per view-model: the pending delete is its state.
 */
class TrackerAdmin(
    private val data: TrackkyData,
) {
    private val pending = MutableStateFlow<PendingTrackerDelete?>(null)

    /** The tracker whose delete awaits the user's confirmation. */
    val pendingDelete: StateFlow<PendingTrackerDelete?> = pending.asStateFlow()

    /** Saves [orderedIds] (every active tracker, first to last); nothing is written when it is the current order. */
    suspend fun reorder(
        currentIds: List<String>,
        orderedIds: List<String>,
    ) {
        if (orderedIds == currentIds) return
        Timber.i("trackers: reorder count=%d", orderedIds.size)
        data.reorderTrackers(orderedIds)
    }

    /** Moves [id] by [delta] places (negative is earlier) within [currentIds]. */
    suspend fun move(
        currentIds: List<String>,
        id: String,
        delta: Int,
    ) {
        val moved = moved(currentIds, id, delta) ?: return
        reorder(currentIds, moved)
    }

    suspend fun setHidden(
        id: String,
        hidden: Boolean,
    ): TrackerResult {
        Timber.i("trackers: %s id=%s", if (hidden) "hide" else "unhide", id)
        return data.setArchived(id, hidden)
    }

    suspend fun requestDelete(tracker: Tracker) {
        pending.value = PendingTrackerDelete(tracker.id, tracker.name, data.eventCount(tracker.id))
    }

    fun dismissDelete() {
        pending.value = null
    }

    suspend fun confirmDelete() {
        val p = pending.value ?: return
        pending.value = null
        Timber.i("trackers: delete id=%s entries=%d", p.id, p.entryCount)
        data.deleteTracker(p.id)
    }

    companion object {
        /** [ids] with [id] moved by [delta] places, or null when [id] is unknown or does not move. */
        fun moved(
            ids: List<String>,
            id: String,
            delta: Int,
        ): List<String>? {
            val from = ids.indexOf(id)
            val to = (from + delta).coerceIn(0, (ids.size - 1).coerceAtLeast(0))
            if (from < 0 || from == to) return null
            return ids.toMutableList().apply { add(to, removeAt(from)) }
        }
    }
}
