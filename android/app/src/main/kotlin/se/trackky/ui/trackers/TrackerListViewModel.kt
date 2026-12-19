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
    val active: List<Tracker> = emptyList(),
    val archived: List<Tracker> = emptyList(),
    /** Set when restoring was refused, e.g. an active tracker already uses the name. */
    val error: TrackerError? = null,
)

/** The Settings → Trackers tab: the hidden trackers and unhiding them (ordering and hiding live on Home). */
class TrackerListViewModel(
    private val data: TrackkyData,
) : ViewModel() {
    private val error = MutableStateFlow<TrackerError?>(null)

    val state: StateFlow<TrackerListState> =
        combine(data.allTrackers(), error) { all, err ->
            TrackerListState(
                loaded = true,
                active = all.filter { !it.archived },
                archived = all.filter { it.archived },
                error = err,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), TrackerListState())

    fun archive(id: String) {
        viewModelScope.launch { report(data.setArchived(id, true)) }
    }

    fun restore(id: String) {
        viewModelScope.launch { report(data.setArchived(id, false)) }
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
