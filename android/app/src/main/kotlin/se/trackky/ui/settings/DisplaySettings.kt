package se.trackky.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import se.trackky.display.DisplayServices
import se.trackky.display.TimeFormat

/** What the Display tab shows. New display settings add fields here. */
data class DisplayState(
    val timeFormat: TimeFormat = TimeFormat.DEFAULT,
    /** Android's "Use 24-hour format" right now, for the "Phone setting (now 24-hour)" label. */
    val phoneIs24: Boolean = false,
)

class DisplaySettingsViewModel(
    private val services: DisplayServices,
) : ViewModel() {
    private val phoneIs24 = MutableStateFlow(services.phoneIs24())

    val state: StateFlow<DisplayState> =
        combine(services.timeFormats.format, phoneIs24) { format, is24 -> DisplayState(format, is24) }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                DisplayState(services.timeFormats.format.value, services.phoneIs24()),
            )

    fun onTimeFormat(format: TimeFormat) {
        if (format == services.timeFormats.format.value) return
        services.timeFormats.set(format)
        services.onChanged()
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

@Composable
fun DisplaySettingsRoute(services: DisplayServices) {
    val vm: DisplaySettingsViewModel = viewModel(factory = DisplaySettingsViewModel.factory(services))
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }
    DisplaySettingsScreen(state, vm::onTimeFormat)
}

@Composable
fun DisplaySettingsScreen(
    state: DisplayState,
    onTimeFormat: (TimeFormat) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState())
                .testTag("display_list"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(R.string.display_time_format), style = MaterialTheme.typography.titleMedium)
        TimeFormat.entries.forEach { option ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = state.timeFormat == option,
                            onClick = { onTimeFormat(option) },
                            role = Role.RadioButton,
                        ).testTag("time_format_${option.key}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = state.timeFormat == option, onClick = null)
                Text(
                    stringResource(optionLabel(option, state.phoneIs24)),
                    modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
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
