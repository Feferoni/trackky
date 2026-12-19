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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import se.trackky.data.TrackerColors
import se.trackky.data.TrackerError
import se.trackky.data.TrackerResult
import se.trackky.data.TrackerRules
import se.trackky.data.TrackkyData

data class TrackerEditState(
    val loaded: Boolean = false,
    val isNew: Boolean = true,
    /** Editing a tracker id that does not exist (any more). */
    val notFound: Boolean = false,
    val name: String = "",
    val icon: String = DEFAULT_ICON,
    val color: Int = TrackerColors.palette.first(),
    /** Shown once the user has typed or tried to save, so an empty new form is not red. */
    val nameError: TrackerError? = null,
    /** The repository's refusal on save; it can disagree with [nameError] after a race. */
    val saveError: TrackerError? = null,
    val canSave: Boolean = false,
    val saved: Boolean = false,
) {
    companion object {
        const val DEFAULT_ICON = "star"
    }
}

/** Create (trackerId null) or edit one tracker. Validation mirrors, but does not replace, the repository's. */
class TrackerEditViewModel(
    private val data: TrackkyData,
    private val trackerId: String?,
) : ViewModel() {
    private data class Form(
        val loaded: Boolean,
        val notFound: Boolean = false,
        val archived: Boolean = false,
        val name: String = "",
        val icon: String = TrackerEditState.DEFAULT_ICON,
        val color: Int = TrackerColors.palette.first(),
        val touched: Boolean = false,
        val saveError: TrackerError? = null,
        val saved: Boolean = false,
    )

    private val form = MutableStateFlow(Form(loaded = trackerId == null))

    val state: StateFlow<TrackerEditState> =
        combine(form, data.trackers()) { f, active ->
            // Archived trackers may share a name, so only an active tracker is checked against the others.
            val others = if (f.archived) emptyList() else active.filter { it.id != trackerId }.map { it.name }
            val error = TrackerRules.nameError(f.name, others)
            TrackerEditState(
                loaded = f.loaded,
                isNew = trackerId == null,
                notFound = f.notFound,
                name = f.name,
                icon = f.icon,
                color = f.color,
                nameError = if (f.touched) error else null,
                saveError = f.saveError,
                canSave = f.loaded && !f.notFound && error == null && !f.saved,
                saved = f.saved,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            TrackerEditState(
                loaded =
                    trackerId == null,
            ),
        )

    init {
        if (trackerId != null) {
            viewModelScope.launch {
                val tracker = data.tracker(trackerId)
                form.update {
                    if (tracker == null) {
                        it.copy(loaded = true, notFound = true)
                    } else {
                        it.copy(
                            loaded = true,
                            archived = tracker.archived,
                            name = tracker.name,
                            icon = tracker.icon,
                            color = tracker.color,
                        )
                    }
                }
            }
        }
    }

    fun setName(name: String) = form.update { it.copy(name = name, touched = true, saveError = null) }

    fun setIcon(icon: String) = form.update { it.copy(icon = icon, saveError = null) }

    fun setColor(color: Int) = form.update { it.copy(color = color, saveError = null) }

    fun save() {
        val f = form.value
        if (!state.value.canSave) {
            form.update { it.copy(touched = true) }
            return
        }
        viewModelScope.launch {
            val result =
                if (trackerId == null) {
                    data.createTracker(f.name, f.icon, f.color)
                } else {
                    data.updateTracker(trackerId, f.name, f.icon, f.color)
                }
            form.update {
                when (result) {
                    is TrackerResult.Saved -> it.copy(saved = true, saveError = null)
                    is TrackerResult.Invalid -> it.copy(saveError = result.error, touched = true)
                }
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(
            data: TrackkyData,
            trackerId: String?,
        ) = viewModelFactory { initializer { TrackerEditViewModel(data, trackerId) } }
    }
}
