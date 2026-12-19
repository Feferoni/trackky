package se.trackky.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import se.trackky.data.Event
import se.trackky.data.EventSource
import se.trackky.data.Tracker
import se.trackky.data.TrackkyData
import timber.log.Timber
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset

data class TrackerTile(
    val tracker: Tracker,
    val count: Int,
    /** Local time of today's latest entry, null when nothing was logged today. */
    val lastTime: LocalTime? = null,
)

/** A tracker waiting for delete confirmation, with how many entries the delete would wipe. */
data class PendingTrackerDelete(
    val id: String,
    val name: String,
    val entryCount: Int,
)

data class EventRow(
    val id: String,
    val trackerName: String,
    /** Local time of day, taken from the event's own stored UTC offset. */
    val time: LocalTime,
)

data class MainUiState(
    val loaded: Boolean = false,
    val tiles: List<TrackerTile> = emptyList(),
    val events: List<EventRow> = emptyList(),
    /** The event awaiting delete confirmation, if any. */
    val pendingDelete: EventRow? = null,
    /** The tracker awaiting delete confirmation, if any. */
    val pendingTrackerDelete: PendingTrackerDelete? = null,
)

/** One-shot UI messages. */
sealed interface MainMessage {
    /** An event was just logged; offer to undo it. */
    data class Logged(
        val eventId: String,
        val trackerName: String,
    ) : MainMessage
}

class MainViewModel(
    private val data: TrackkyData,
) : ViewModel() {
    private val pendingDeleteId = MutableStateFlow<String?>(null)
    private val pendingTracker = MutableStateFlow<PendingTrackerDelete?>(null)
    private val messageChannel = Channel<MainMessage>(Channel.BUFFERED)

    val messages: Flow<MainMessage> = messageChannel.receiveAsFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val tiles: Flow<List<TrackerTile>> =
        data.trackers().flatMapLatest { trackers ->
            if (trackers.isEmpty()) {
                flowOf(emptyList())
            } else {
                combine(trackers.map { t -> data.todayCount(t.id).map { TrackerTile(t, it) } }) { it.toList() }
            }
        }

    val state: StateFlow<MainUiState> =
        combine(
            tiles,
            data.todayEvents(),
            pendingDeleteId,
            pendingTracker,
        ) { tiles, events, pendingId, pendingTracker ->
            val names = tiles.associate { it.tracker.id to it.tracker.name }
            val latest = events.groupBy { it.trackerId }.mapValues { (_, list) -> list.maxBy { it.timestampUtc } }
            // Events of archived trackers have no name to show, so they are left out of the list.
            val rows = events.mapNotNull { e -> names[e.trackerId]?.let { e.toRow(it) } }
            MainUiState(
                loaded = true,
                tiles = tiles.map { t -> t.copy(lastTime = latest[t.tracker.id]?.toRow(t.tracker.name)?.time) },
                events = rows,
                pendingDelete = rows.firstOrNull { it.id == pendingId },
                pendingTrackerDelete = pendingTracker?.takeIf { p -> tiles.any { it.tracker.id == p.id } },
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), MainUiState())

    fun onTap(tracker: Tracker) {
        viewModelScope.launch {
            try {
                val event = data.logEvent(tracker.id, EventSource.APP)
                messageChannel.send(MainMessage.Logged(event.id, tracker.name))
            } catch (e: IllegalArgumentException) {
                // The tracker vanished between render and tap; nothing was written.
                Timber.w(e, "tap ignored for tracker=%s", tracker.id)
            }
        }
    }

    fun undo(eventId: String) {
        viewModelScope.launch { data.deleteEvent(eventId) }
    }

    fun requestDelete(eventId: String) {
        pendingDeleteId.value = eventId
    }

    fun dismissDelete() {
        pendingDeleteId.value = null
    }

    fun confirmDelete() {
        val id = pendingDeleteId.value ?: return
        pendingDeleteId.value = null
        viewModelScope.launch { data.deleteEvent(id) }
    }

    /** Saves the order of the Home grid; [orderedIds] is every shown tracker, first to last. */
    fun reorder(orderedIds: List<String>) {
        if (orderedIds == state.value.tiles.map { it.tracker.id }) return
        Timber.i("home: reorder trackers count=%d", orderedIds.size)
        viewModelScope.launch { data.reorderTrackers(orderedIds) }
    }

    /** Moves [id] by [delta] places (negative is earlier); the TalkBack alternative to dragging. */
    fun move(
        id: String,
        delta: Int,
    ) {
        val ids = state.value.tiles.map { it.tracker.id }
        val from = ids.indexOf(id)
        val to = (from + delta).coerceIn(0, (ids.size - 1).coerceAtLeast(0))
        if (from < 0 || from == to) return
        reorder(ids.toMutableList().apply { add(to, removeAt(from)) })
    }

    /** Hides (archives) a tracker; it can be unhidden under Settings → Trackers. */
    fun hide(id: String) {
        Timber.i("home: hide tracker id=%s", id)
        viewModelScope.launch { data.setArchived(id, true) }
    }

    fun requestDeleteTracker(id: String) {
        val tracker =
            state.value.tiles
                .firstOrNull { it.tracker.id == id }
                ?.tracker ?: return
        viewModelScope.launch { pendingTracker.value = PendingTrackerDelete(id, tracker.name, data.eventCount(id)) }
    }

    fun dismissDeleteTracker() {
        pendingTracker.value = null
    }

    fun confirmDeleteTracker() {
        val pending = pendingTracker.value ?: return
        pendingTracker.value = null
        Timber.i("home: delete tracker id=%s entries=%d", pending.id, pending.entryCount)
        viewModelScope.launch { data.deleteTracker(pending.id) }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(data: TrackkyData) = viewModelFactory { initializer { MainViewModel(data) } }
    }
}

private fun Event.toRow(trackerName: String) =
    EventRow(
        id = id,
        trackerName = trackerName,
        time =
            Instant
                .ofEpochMilli(timestampUtc)
                .atOffset(ZoneOffset.ofTotalSeconds(utcOffsetMinutes * SECONDS_PER_MINUTE))
                .toLocalTime(),
    )

private const val SECONDS_PER_MINUTE = 60
