package se.trackky.ui.trackers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import se.trackky.data.Tracker
import se.trackky.data.TrackerError
import se.trackky.data.TrackerResult
import se.trackky.data.TrackkyData

data class TrackerListState(
    val loaded: Boolean = false,
    /** Active trackers in Home's order. */
    val active: List<Tracker> = emptyList(),
    val archived: List<Tracker> = emptyList(),
    /** Set when restoring was refused, e.g. an active tracker already uses the name. */
    val error: TrackerError? = null,
    /** The tracker awaiting delete confirmation, if any. */
    val pendingDelete: PendingTrackerDelete? = null,
)

/**
 * The Settings → Trackers area: every tracker, active and hidden, with the same actions as Home's long-press menu.
 * The rules live in [TrackerAdmin], shared with Home's view-model.
 */
class TrackerListViewModel(
    private val data: TrackkyData,
) : ViewModel() {
    private val admin = TrackerAdmin(data)
    private val error = MutableStateFlow<TrackerError?>(null)

    val state: StateFlow<TrackerListState> =
        combine(data.allTrackers(), error, admin.pendingDelete) { all, err, pending ->
            TrackerListState(
                loaded = true,
                active = all.filter { !it.archived },
                archived = all.filter { it.archived },
                error = err,
                pendingDelete = pending?.takeIf { p -> all.any { it.id == p.id } },
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), TrackerListState())

    fun archive(id: String) {
        viewModelScope.launch { report(admin.setHidden(id, true)) }
    }

    fun restore(id: String) {
        viewModelScope.launch { report(admin.setHidden(id, false)) }
    }

    /** Moves an active tracker by [delta] places (negative is earlier). */
    fun move(
        id: String,
        delta: Int,
    ) {
        val current = state.value.active.map { it.id }
        viewModelScope.launch { admin.move(current, id, delta) }
    }

    fun requestDelete(id: String) {
        val tracker = (state.value.active + state.value.archived).firstOrNull { it.id == id } ?: return
        viewModelScope.launch { admin.requestDelete(tracker) }
    }

    fun dismissDelete() = admin.dismissDelete()

    fun confirmDelete() {
        viewModelScope.launch { admin.confirmDelete() }
    }

    fun dismissError() {
        error.value = null
    }

    private fun report(result: TrackerResult) {
        error.value = (result as? TrackerResult.Invalid)?.error
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(data: TrackkyData) = viewModelFactory { initializer { TrackerListViewModel(data) } }
    }
}
