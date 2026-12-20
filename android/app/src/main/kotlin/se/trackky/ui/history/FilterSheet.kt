package se.trackky.ui.history

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import se.trackky.R
import se.trackky.data.Tracker
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val DATE_TIME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(
        FormatStyle.MEDIUM,
        FormatStyle.SHORT,
    )

private enum class RangeKind { ALL, TODAY, DAYS7, DAYS30, CUSTOM }

private fun HistoryRange.kind() =
    when (this) {
        HistoryRange.All -> RangeKind.ALL
        HistoryRange.Today -> RangeKind.TODAY
        HistoryRange.Days7 -> RangeKind.DAYS7
        HistoryRange.Days30 -> RangeKind.DAYS30
        is HistoryRange.Custom -> RangeKind.CUSTOM
    }

/** The words for an active [filter]: tracker names and the time range, for the line under the top bar. */
@Composable
fun filterSummary(
    filter: HistoryFilter,
    trackers: List<Tracker>,
): String {
    val names = trackers.filter { it.id in filter.trackerIds }.joinToString(", ") { it.name }
    val range =
        when (val r = filter.range) {
            HistoryRange.All -> {
                ""
            }

            HistoryRange.Today -> {
                stringResource(R.string.history_range_today)
            }

            HistoryRange.Days7 -> {
                stringResource(R.string.history_range_7)
            }

            HistoryRange.Days30 -> {
                stringResource(R.string.history_range_30)
            }

            is HistoryRange.Custom -> {
                when {
                    r.from != null && r.to != null -> {
                        stringResource(
                            R.string.history_summary_from_to,
                            DATE_TIME_FORMAT.format(r.from),
                            DATE_TIME_FORMAT.format(r.to),
                        )
                    }

                    r.from != null -> {
                        stringResource(R.string.history_summary_from, DATE_TIME_FORMAT.format(r.from))
                    }

                    r.to != null -> {
                        stringResource(R.string.history_summary_until, DATE_TIME_FORMAT.format(r.to))
                    }

                    else -> {
                        ""
                    }
                }
            }
        }
    return when {
        names.isNotEmpty() && range.isNotEmpty() -> stringResource(R.string.history_summary_both, names, range)
        names.isNotEmpty() -> names
        else -> range
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FilterSheet(
    applied: HistoryFilter,
    trackers: List<Tracker>,
    onApply: (HistoryFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableStateOf(applied) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.padding(horizontal = 16.dp).verticalScroll(rememberScrollState()).testTag("filter_sheet"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.history_filter_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.history_filter_trackers), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                trackers.forEach { t ->
                    val on = t.id in draft.trackerIds
                    FilterChip(
                        selected = on,
                        onClick = {
                            draft =
                                draft.copy(trackerIds = if (on) draft.trackerIds - t.id else draft.trackerIds + t.id)
                        },
                        label = { Text(t.name) },
                        modifier = Modifier.testTag("filter_tracker_${t.id}"),
                    )
                }
            }
            Text(stringResource(R.string.history_filter_time), style = MaterialTheme.typography.titleSmall)
            RangeChips(draft.range) { draft = draft.copy(range = it) }
            (draft.range as? HistoryRange.Custom)?.let { custom ->
                CustomRange(custom) { draft = draft.copy(range = it) }
            }
            if (!draft.isValid) {
                Text(
                    stringResource(R.string.history_filter_invalid),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("filter_invalid"),
                )
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { draft = HistoryFilter() }, modifier = Modifier.testTag("filter_reset")) {
                    Text(stringResource(R.string.history_filter_reset))
                }
                Button(
                    onClick = { onApply(draft) },
                    enabled = draft.isValid,
                    modifier = Modifier.testTag("filter_apply"),
                ) { Text(stringResource(R.string.history_filter_apply)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RangeChips(
    range: HistoryRange,
    onChange: (HistoryRange) -> Unit,
) {
    val kind = range.kind()
    val options =
        listOf(
            Triple(RangeKind.ALL, R.string.history_range_all, HistoryRange.All as HistoryRange),
            Triple(RangeKind.TODAY, R.string.history_range_today, HistoryRange.Today),
            Triple(RangeKind.DAYS7, R.string.history_range_7, HistoryRange.Days7),
            Triple(RangeKind.DAYS30, R.string.history_range_30, HistoryRange.Days30),
            Triple(RangeKind.CUSTOM, R.string.history_range_custom, HistoryRange.Custom()),
        )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (k, label, value) ->
            FilterChip(
                selected = kind == k,
                onClick = { if (kind != k) onChange(value) },
                label = { Text(stringResource(label)) },
                modifier = Modifier.testTag("filter_range_${k.name.lowercase()}"),
            )
        }
    }
}

@Composable
private fun CustomRange(
    custom: HistoryRange.Custom,
    onChange: (HistoryRange.Custom) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DateTimeField(R.string.history_filter_from, custom.from, "filter_from") { onChange(custom.copy(from = it)) }
        DateTimeField(R.string.history_filter_to, custom.to, "filter_to") { onChange(custom.copy(to = it)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateTimeField(
    label: Int,
    value: LocalDateTime?,
    tag: String,
    onChange: (LocalDateTime?) -> Unit,
) {
    var stage by remember { mutableStateOf(Stage.NONE) }
    var pickedDate by remember { mutableStateOf<LocalDate?>(null) }
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
        OutlinedButton(onClick = { stage = Stage.DATE }, modifier = Modifier.testTag(tag)) {
            Text(value?.let { DATE_TIME_FORMAT.format(it) } ?: stringResource(R.string.history_filter_not_set))
        }
    }
    if (stage == Stage.DATE) {
        val initial = (value?.toLocalDate() ?: LocalDate.now()).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        val state = rememberDatePickerState(initialSelectedDateMillis = initial)
        DatePickerDialog(
            onDismissRequest = { stage = Stage.NONE },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickedDate =
                            state.selectedDateMillis?.let {
                                Instant
                                    .ofEpochMilli(
                                        it,
                                    ).atZone(ZoneOffset.UTC)
                                    .toLocalDate()
                            }
                        stage = if (pickedDate == null) Stage.NONE else Stage.TIME
                    },
                ) { Text(stringResource(R.string.history_pick_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { stage = Stage.NONE }) { Text(stringResource(R.string.main_delete_cancel)) }
            },
        ) { DatePicker(state) }
    }
    val date = pickedDate
    if (stage == Stage.TIME && date != null) {
        val time = value?.toLocalTime() ?: LocalTime.of(0, 0)
        val state = rememberTimePickerState(time.hour, time.minute, DateFormat.is24HourFormat(LocalContext.current))
        AlertDialog(
            onDismissRequest = { stage = Stage.NONE },
            text = { TimePicker(state) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onChange(LocalDateTime.of(date, LocalTime.of(state.hour, state.minute)))
                        stage = Stage.NONE
                    },
                ) { Text(stringResource(R.string.history_pick_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { stage = Stage.NONE }) { Text(stringResource(R.string.main_delete_cancel)) }
            },
        )
    }
}

private enum class Stage { NONE, DATE, TIME }
