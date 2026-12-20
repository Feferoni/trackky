package se.trackky.display

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import se.trackky.cost.Currencies
import java.util.Locale

/** Where the display choices are kept: the time format, the Settings layout and the currency. */
interface TimeFormatStore {
    val format: StateFlow<TimeFormat>

    fun set(format: TimeFormat)

    val layout: StateFlow<SettingsLayout>

    fun setLayout(layout: SettingsLayout)

    /** The ISO 4217 code stamped on new taps (task 043): the phone locale's currency until the user picks one. */
    val currency: StateFlow<String>

    fun setCurrency(code: String)
}

/** Plain in-memory store, used by tests and previews. */
class InMemoryTimeFormatStore(
    initial: TimeFormat = TimeFormat.DEFAULT,
    initialLayout: SettingsLayout = SettingsLayout.DEFAULT,
    initialCurrency: String = "SEK",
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

    private val currencyState = MutableStateFlow(initialCurrency)
    override val currency: StateFlow<String> = currencyState.asStateFlow()

    override fun setCurrency(code: String) {
        currencyState.value = code
    }
}

/** Keeps the choice in its own preferences file, which the backup rules exclude like the other settings. */
class SharedPrefsTimeFormatStore(
    private val prefs: SharedPreferences,
    private val defaultCurrency: () -> String = { Currencies.defaultFor(Locale.getDefault()) },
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

    private val currencyState =
        MutableStateFlow(prefs.getString(CURRENCY_KEY, null)?.takeIf { Currencies.isKnown(it) } ?: defaultCurrency())
    override val currency: StateFlow<String> = currencyState.asStateFlow()

    override fun setCurrency(code: String) {
        prefs.edit { putString(CURRENCY_KEY, code) }
        currencyState.value = code
    }

    companion object {
        const val FILE = "trackky_display"
        private const val CURRENCY_KEY = "currency"
        private const val KEY = "time_format"
        private const val LAYOUT_KEY = "settings_layout"
    }
}
