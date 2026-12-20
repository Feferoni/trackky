package se.trackky.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import se.trackky.R
import se.trackky.cost.Currencies
import se.trackky.data.TrackkyData
import se.trackky.display.DisplayServices
import se.trackky.display.SettingsLayout
import se.trackky.display.TimeFormat
import se.trackky.lockscreen.LockScreenServices
import se.trackky.lockscreen.LockScreenSettingsRoute
import se.trackky.tile.TileSettingsRoute
import se.trackky.tile.TileSlotStore
import timber.log.Timber
import java.util.Locale

/** What Display → General shows. New display settings add fields here. */
data class DisplayState(
    val timeFormat: TimeFormat = TimeFormat.DEFAULT,
    val layout: SettingsLayout = SettingsLayout.DEFAULT,
    /** Android's "Use 24-hour format" right now, for the "Phone setting (now 24-hour)" label. */
    val phoneIs24: Boolean = false,
    /** The ISO 4217 code stamped on new taps (task 043). */
    val currency: String = Currencies.FALLBACK,
)

class DisplaySettingsViewModel(
    private val services: DisplayServices,
) : ViewModel() {
    private val phoneIs24 = MutableStateFlow(services.phoneIs24())

    val state: StateFlow<DisplayState> =
        combine(
            services.timeFormats.format,
            services.timeFormats.layout,
            phoneIs24,
            services.timeFormats.currency,
        ) { format, layout, is24, currency ->
            DisplayState(format, layout, is24, currency)
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            DisplayState(
                services.timeFormats.format.value,
                services.timeFormats.layout.value,
                services.phoneIs24(),
                services.timeFormats.currency.value,
            ),
        )

    fun onTimeFormat(format: TimeFormat) {
        if (format == services.timeFormats.format.value) return
        services.timeFormats.set(format)
        services.onChanged()
    }

    /** Switching the layout needs no redraw of widgets or tiles; the Settings screen follows the store at once. */
    fun onLayout(layout: SettingsLayout) {
        if (layout == services.timeFormats.layout.value) return
        Timber.i("Settings layout: %s", layout.key)
        services.timeFormats.setLayout(layout)
    }

    /** New taps get this code; taps already logged keep theirs, so nothing needs redrawing. */
    fun onCurrency(code: String) {
        if (code == services.timeFormats.currency.value || !Currencies.isKnown(code)) return
        Timber.i("Currency: %s", code)
        services.timeFormats.setCurrency(code)
    }

    /** The screen came back: Android's setting may have changed meanwhile. */
    fun onResume() {
        phoneIs24.value = services.phoneIs24()
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(services: DisplayServices) = viewModelFactory { initializer { DisplaySettingsViewModel(services) } }
    }
}

/** Settings → Display: General (time format, settings layout), Lock screen and Tiles. */
@Composable
fun DisplayArea(
    data: TrackkyData,
    tileSlots: TileSlotStore,
    onTilesChanged: () -> Unit,
    lockScreen: LockScreenServices,
    display: DisplayServices,
) {
    val vm: DisplaySettingsViewModel = viewModel(factory = DisplaySettingsViewModel.factory(display))
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }
    SettingsPage(SettingsArea.DISPLAY) {
        SettingsSectionBlock(
            SettingsSection.GENERAL,
        ) { DisplayGeneral(state, vm::onTimeFormat, vm::onLayout, vm::onCurrency) }
        SettingsSectionBlock(SettingsSection.LOCKSCREEN) { LockScreenSettingsRoute(data, lockScreen) }
        SettingsSectionBlock(SettingsSection.TILES) { TileSettingsRoute(data, tileSlots, onChanged = onTilesChanged) }
    }
}

/** The settings of Display → General: time format, settings layout and currency. */
@Composable
fun DisplayGeneral(
    state: DisplayState,
    onTimeFormat: (TimeFormat) -> Unit,
    onLayout: (SettingsLayout) -> Unit,
    onCurrency: (String) -> Unit = {},
) {
    Column(modifier = Modifier.testTag("display_general"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.display_time_format), style = MaterialTheme.typography.titleMedium)
        TimeFormat.entries.forEach { option ->
            RadioRow(
                selected = state.timeFormat == option,
                label = stringResource(optionLabel(option, state.phoneIs24)),
                tag = "time_format_${option.key}",
                onClick = { onTimeFormat(option) },
            )
        }
        Text(
            stringResource(R.string.display_layout),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
        SettingsLayout.entries.forEach { option ->
            RadioRow(
                selected = state.layout == option,
                label = stringResource(layoutLabel(option)),
                tag = "layout_${option.key}",
                onClick = { onLayout(option) },
            )
        }
        CurrencySetting(state.currency, onCurrency)
    }
}

/** The current currency with a button that opens a searchable list of ISO 4217 codes and names. */
@Composable
private fun CurrencySetting(
    code: String,
    onPick: (String) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    Text(
        stringResource(R.string.display_currency),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 8.dp),
    )
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.display_currency_current, code, Currencies.nameOf(code, locale)),
            modifier = Modifier.weight(1f).testTag("currency_current"),
        )
        OutlinedButton(onClick = { open = true }, modifier = Modifier.testTag("currency_change")) {
            Text(stringResource(R.string.display_currency_change))
        }
    }
    Text(stringResource(R.string.display_currency_note), style = MaterialTheme.typography.bodySmall)
    if (open) {
        CurrencyDialog(
            locale = locale,
            selected = code,
            onPick = {
                onPick(it)
                open = false
            },
            onDismiss = { open = false },
        )
    }
}

@Composable
private fun CurrencyDialog(
    locale: Locale,
    selected: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val all = remember(locale) { Currencies.all(locale) }
    val shown = remember(query, all) { Currencies.search(query, locale) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.display_currency_close)) }
        },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.display_currency_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("currency_search"),
                )
                if (shown.isEmpty()) Text(stringResource(R.string.display_currency_none))
                LazyColumn(Modifier.heightIn(max = 360.dp).testTag("currency_list")) {
                    items(shown, key = { it.code }) { info ->
                        RadioRow(
                            selected = info.code == selected,
                            label = stringResource(R.string.display_currency_current, info.code, info.name),
                            tag = "currency_${info.code}",
                            onClick = { onPick(info.code) },
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun RadioRow(
    selected: Boolean,
    label: String,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
                .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp))
    }
}

private fun layoutLabel(option: SettingsLayout): Int =
    when (option) {
        SettingsLayout.TABS -> R.string.display_layout_tabs
        SettingsLayout.LIST -> R.string.display_layout_list
    }

private fun optionLabel(
    option: TimeFormat,
    phoneIs24: Boolean,
): Int =
    when (option) {
        TimeFormat.PHONE -> if (phoneIs24) R.string.display_time_phone_24 else R.string.display_time_phone_12
        TimeFormat.H24 -> R.string.display_time_24
        TimeFormat.H12 -> R.string.display_time_12
    }
