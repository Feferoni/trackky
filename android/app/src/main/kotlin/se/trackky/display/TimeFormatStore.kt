package se.trackky.display

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the display choices are kept. More display settings (e.g. currency) join [TimeFormat] here. */
interface TimeFormatStore {
    val format: StateFlow<TimeFormat>

    fun set(format: TimeFormat)
}

/** Plain in-memory store, used by tests and previews. */
class InMemoryTimeFormatStore(
    initial: TimeFormat = TimeFormat.DEFAULT,
) : TimeFormatStore {
    private val state = MutableStateFlow(initial)
    override val format: StateFlow<TimeFormat> = state.asStateFlow()

    override fun set(format: TimeFormat) {
        state.value = format
    }
}

/** Keeps the choice in its own preferences file, which the backup rules exclude like the other settings. */
class SharedPrefsTimeFormatStore(
    private val prefs: SharedPreferences,
) : TimeFormatStore {
    private val state = MutableStateFlow(TimeFormat.fromKey(prefs.getString(KEY, null)))
    override val format: StateFlow<TimeFormat> = state.asStateFlow()

    override fun set(format: TimeFormat) {
        prefs.edit { putString(KEY, format.key) }
        state.value = format
    }

    companion object {
        const val FILE = "trackky_display"
        private const val KEY = "time_format"
    }
}
