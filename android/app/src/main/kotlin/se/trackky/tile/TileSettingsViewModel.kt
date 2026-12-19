package se.trackky.tile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import se.trackky.data.Tracker
import se.trackky.data.TrackkyData

data class TileSlotRow(
    val slot: Int,
    /** The mapped tracker, or null when unmapped (or when it was archived or deleted since). */
    val tracker: Tracker?,
)

data class TileSettingsState(
    val loaded: Boolean = false,
    val rows: List<TileSlotRow> = emptyList(),
    /** Trackers a slot can be mapped to. */
    val choices: List<Tracker> = emptyList(),
)

class TileSettingsViewModel(
    private val data: TrackkyData,
    private val slots: TileSlotStore,
    private val onChanged: () -> Unit = {},
) : ViewModel() {
    val state: StateFlow<TileSettingsState> =
        combine(data.trackers(), slots.mapping()) { active, mapping ->
            val byId = active.associateBy { it.id }
            TileSettingsState(
                loaded = true,
                rows = TileSlots.all.map { TileSlotRow(it, mapping[it]?.let(byId::get)) },
                choices = active,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), TileSettingsState())

    /** Maps [slot] to [trackerId], or clears it when null, and asks the tiles to redraw. */
    fun assign(
        slot: Int,
        trackerId: String?,
    ) {
        viewModelScope.launch {
            slots.set(slot, trackerId)
            onChanged()
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(
            data: TrackkyData,
            slots: TileSlotStore,
            onChanged: () -> Unit = {},
        ) = viewModelFactory { initializer { TileSettingsViewModel(data, slots, onChanged) } }
    }
}
