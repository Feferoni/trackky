package se.trackky.lockscreen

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
import se.trackky.data.Tracker
import se.trackky.data.TrackkyData

data class LockScreenState(
    val loaded: Boolean = false,
    val enabled: Boolean = false,
    val showCounts: Boolean = true,
    /** The chosen trackers that are still live, in button order. */
    val chosen: List<Tracker> = emptyList(),
    /** Live trackers not chosen yet. */
    val available: List<Tracker> = emptyList(),
    /** One-shot: the screen should show the system dialog, then call [LockScreenSettingsViewModel.onPermissionRequestLaunched]. */
    val permissionRequest: Boolean = false,
    /** Notifications are off for the app: say so and link to its notification settings. */
    val permissionDenied: Boolean = false,
) {
    val maxReached: Boolean get() = chosen.size >= LockScreen.MAX_BUTTONS

    /** On, but nothing left to show. */
    val noneLeft: Boolean get() = enabled && chosen.isEmpty()
}

class LockScreenSettingsViewModel(
    private val data: TrackkyData,
    private val store: LockScreenStore,
    private val permission: NotificationPermission,
    private val onChanged: () -> Unit = {},
) : ViewModel() {
    private val ui = MutableStateFlow(Ui(granted = permission.isGranted()))

    val state: StateFlow<LockScreenState> =
        combine(store.settings, data.trackers(), ui) { s, active, u ->
            val byId = active.associateBy { it.id }
            val chosen = s.trackerIds.mapNotNull(byId::get)
            LockScreenState(
                loaded = true,
                enabled = s.enabled,
                showCounts = s.showCounts,
                chosen = chosen,
                available = active.filter { it.id !in s.trackerIds },
                permissionRequest = u.request,
                permissionDenied = u.denied || (s.enabled && !u.granted),
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LockScreenState())

    fun onEnabled(on: Boolean) {
        if (!on) {
            ui.update { it.copy(denied = false) }
            apply { it.copy(enabled = false) }
            return
        }
        when {
            permission.isGranted() -> {
                ui.update { it.copy(granted = true, denied = false) }
                apply { it.copy(enabled = true) }
            }

            permission.canAsk -> {
                ui.update { it.copy(request = true) }
            }

            else -> {
                ui.update { it.copy(granted = false, denied = true) }
            }
        }
    }

    fun onPermissionRequestLaunched() = ui.update { it.copy(request = false) }

    /** The system dialog came back. A grant turns the buttons on; a refusal leaves them off and says why. */
    fun onPermissionResult(granted: Boolean) {
        ui.update { it.copy(granted = granted, denied = !granted, request = false) }
        if (granted) apply { it.copy(enabled = true) }
    }

    /** Back from the system settings: the user may have changed the notification permission there. */
    fun onResume() {
        val granted = permission.isGranted()
        ui.update { it.copy(granted = granted, denied = if (granted) false else it.denied) }
    }

    fun onShowCounts(on: Boolean) = apply { it.copy(showCounts = on) }

    /** Adds [trackerId] at the end; ignored when 6 are chosen already. */
    fun add(trackerId: String) =
        apply { s ->
            if (trackerId in s.trackerIds ||
                s.trackerIds.size >= LockScreen.MAX_BUTTONS
            ) {
                s
            } else {
                s.copy(trackerIds = s.trackerIds + trackerId)
            }
        }

    fun remove(trackerId: String) = apply { it.copy(trackerIds = it.trackerIds - trackerId) }

    fun moveUp(trackerId: String) = move(trackerId, -1)

    fun moveDown(trackerId: String) = move(trackerId, 1)

    private fun move(
        trackerId: String,
        by: Int,
    ) = apply { s ->
        val from = s.trackerIds.indexOf(trackerId)
        val to = from + by
        if (from < 0 || to !in s.trackerIds.indices) {
            s
        } else {
            s.copy(trackerIds = s.trackerIds.toMutableList().also { it.add(to, it.removeAt(from)) })
        }
    }

    private fun apply(transform: (LockScreenSettings) -> LockScreenSettings) {
        store.update(transform)
        onChanged()
    }

    private data class Ui(
        val granted: Boolean,
        val denied: Boolean = false,
        val request: Boolean = false,
    )

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(
            data: TrackkyData,
            store: LockScreenStore,
            permission: NotificationPermission,
            onChanged: () -> Unit = {},
        ) = viewModelFactory { initializer { LockScreenSettingsViewModel(data, store, permission, onChanged) } }
    }
}
