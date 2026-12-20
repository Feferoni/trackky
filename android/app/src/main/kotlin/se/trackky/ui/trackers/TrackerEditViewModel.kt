package se.trackky.ui.trackers

import android.graphics.Bitmap
import android.net.Uri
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
import se.trackky.icons.CropRect
import se.trackky.icons.IconImportError
import se.trackky.icons.IconImports
import se.trackky.icons.IconLoad
import se.trackky.icons.IconSave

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
    /** The editor can import an uploaded icon (an importer is available). */
    val canUpload: Boolean = false,
    /** The picked image waiting for the user to crop it; null when no crop is in progress. */
    val cropImage: Bitmap? = null,
    /** An upload is being decoded or stored. */
    val iconBusy: Boolean = false,
    /** Why the last picked image was refused; cleared by the next pick or [TrackerEditViewModel.dismissIconError]. */
    val iconError: IconImportError? = null,
) {
    companion object {
        const val DEFAULT_ICON = "star"
    }
}

/** Create (trackerId null) or edit one tracker. Validation mirrors, but does not replace, the repository's. */
class TrackerEditViewModel(
    private val data: TrackkyData,
    private val trackerId: String?,
    private val icons: IconImports? = null,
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
        val cropImage: Bitmap? = null,
        val iconBusy: Boolean = false,
        val iconError: IconImportError? = null,
    )

    /** An uploaded icon stored by this editor session that no saved tracker uses yet; discarded if not kept. */
    private var pendingIcon: String? = null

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
                canUpload = icons != null,
                cropImage = f.cropImage,
                iconBusy = f.iconBusy,
                iconError = f.iconError,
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

    fun setIcon(icon: String) {
        if (icon != pendingIcon) discardPending()
        form.update { it.copy(icon = icon, saveError = null) }
    }

    /** The user picked [uri] in the system photo picker: decode it and open the crop step. */
    fun onImagePicked(uri: Uri) {
        val imports = icons ?: return
        form.update { it.copy(iconBusy = true, iconError = null) }
        viewModelScope.launch {
            val result = imports.load(uri)
            form.update {
                when (result) {
                    is IconLoad.Loaded -> it.copy(iconBusy = false, cropImage = result.image)
                    is IconLoad.Failed -> it.copy(iconBusy = false, iconError = result.error)
                }
            }
        }
    }

    /** The user confirmed the square [crop] of the picked image: store it and select it as the icon. */
    fun confirmCrop(crop: CropRect) {
        val imports = icons ?: return
        val image = form.value.cropImage ?: return
        form.update { it.copy(iconBusy = true) }
        viewModelScope.launch {
            when (val result = imports.save(image, crop)) {
                is IconSave.Saved -> {
                    discardPending()
                    pendingIcon = result.key
                    form.update {
                        it.copy(icon = result.key, cropImage = null, iconBusy = false, saveError = null)
                    }
                }

                is IconSave.Failed -> {
                    form.update { it.copy(cropImage = null, iconBusy = false, iconError = result.error) }
                }
            }
        }
    }

    fun cancelCrop() = form.update { it.copy(cropImage = null) }

    fun dismissIconError() = form.update { it.copy(iconError = null) }

    private fun discardPending() {
        pendingIcon?.let { icons?.discard(it) }
        pendingIcon = null
    }

    override fun onCleared() {
        // Leaving the editor without saving must not leave the new upload behind.
        if (!form.value.saved) discardPending()
    }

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
                    is TrackerResult.Saved -> {
                        pendingIcon = null
                        it.copy(saved = true, saveError = null)
                    }

                    is TrackerResult.Invalid -> {
                        it.copy(saveError = result.error, touched = true)
                    }
                }
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(
            data: TrackkyData,
            trackerId: String?,
            icons: IconImports? = null,
        ) = viewModelFactory { initializer { TrackerEditViewModel(data, trackerId, icons) } }
    }
}
