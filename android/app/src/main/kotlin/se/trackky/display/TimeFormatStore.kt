package se.trackky.display

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the display choices are kept: the time format and the Settings layout. More (e.g. currency) join here. */
interface TimeFormatStore {
    val format: StateFlow<TimeFormat>

    fun set(format: TimeFormat)

    val layout: StateFlow<SettingsLayout>

    fun setLayout(layout: SettingsLayout)
}

/** Plain in-memory store, used by tests and previews. */
class InMemoryTimeFormatStore(
    initial: TimeFormat = TimeFormat.DEFAULT,
    initialLayout: SettingsLayout = SettingsLayout.DEFAULT,
) : TimeFormatStore {
    private val state = MutableStateFlow(initial)
    override val format: StateFlow<TimeFormat> = state.asStateFlow()

    override fun set(format: TimeFormat) {
        state.value = format
    }

    private val layoutState = MutableStateFlow(initialLayout)
    override val layout: StateFlow<SettingsLayout> = layoutState.asStateFlow()

    override fun setLayout(layout: SettingsLayout) {
        layoutState.value = layout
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

    private val layoutState = MutableStateFlow(SettingsLayout.fromKey(prefs.getString(LAYOUT_KEY, null)))
    override val layout: StateFlow<SettingsLayout> = layoutState.asStateFlow()

    override fun setLayout(layout: SettingsLayout) {
        prefs.edit { putString(LAYOUT_KEY, layout.key) }
        layoutState.value = layout
    }

    companion object {
        const val FILE = "trackky_display"
        private const val KEY = "time_format"
        private const val LAYOUT_KEY = "settings_layout"
    }
}
