package se.trackky.lockscreen

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the user chose for the lock-screen buttons. */
data class LockScreenSettings(
    val enabled: Boolean = false,
    /** The chosen trackers, in the order the buttons appear. At most [LockScreen.MAX_BUTTONS]. */
    val trackerIds: List<String> = emptyList(),
    val showCounts: Boolean = true,
)

object LockScreen {
    const val MAX_BUTTONS = 6
}

/** Where the lock-screen choices are kept. */
interface LockScreenStore {
    val settings: StateFlow<LockScreenSettings>

    fun update(transform: (LockScreenSettings) -> LockScreenSettings)
}

/** Plain in-memory store, used by tests and previews. */
class InMemoryLockScreenStore(
    initial: LockScreenSettings = LockScreenSettings(),
) : LockScreenStore {
    private val state = MutableStateFlow(initial)
    override val settings: StateFlow<LockScreenSettings> = state.asStateFlow()

    override fun update(transform: (LockScreenSettings) -> LockScreenSettings) {
        state.value = transform(state.value).normalized()
    }
}

/**
 * Keeps the choices in their own preferences file, which backup_rules and data_extraction_rules exclude like
 * the other settings.
 */
class SharedPrefsLockScreenStore(
    private val prefs: SharedPreferences,
) : LockScreenStore {
    private val state = MutableStateFlow(read())
    override val settings: StateFlow<LockScreenSettings> = state.asStateFlow()

    override fun update(transform: (LockScreenSettings) -> LockScreenSettings) {
        synchronized(this) {
            val next = transform(state.value).normalized()
            prefs.edit {
                putBoolean(ENABLED, next.enabled)
                putString(IDS, next.trackerIds.joinToString(SEPARATOR))
                putBoolean(SHOW_COUNTS, next.showCounts)
            }
            state.value = next
        }
    }

    private fun read() =
        LockScreenSettings(
            enabled = prefs.getBoolean(ENABLED, false),
            trackerIds =
                prefs
                    .getString(IDS, "")
                    .orEmpty()
                    .split(SEPARATOR)
                    .filter { it.isNotBlank() },
            showCounts = prefs.getBoolean(SHOW_COUNTS, true),
        ).normalized()

    companion object {
        const val FILE = "trackky_lockscreen"
        private const val ENABLED = "enabled"
        private const val IDS = "tracker_ids"
        private const val SHOW_COUNTS = "show_counts"
        private const val SEPARATOR = ","
    }
}

private fun LockScreenSettings.normalized() = copy(trackerIds = trackerIds.distinct().take(LockScreen.MAX_BUTTONS))
