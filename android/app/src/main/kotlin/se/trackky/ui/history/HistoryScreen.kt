package se.trackky.ui.history

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import se.trackky.Clock
import se.trackky.R
import se.trackky.SystemClock
import se.trackky.cost.MoneyFormat
import se.trackky.data.EventSource
import se.trackky.data.TrackkyData
import se.trackky.display.currentTimeFormatter
import se.trackky.icons.TrackerIcon
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun HistoryRoute(
    data: TrackkyData,
    clock: Clock = SystemClock,
) {
    val vm: HistoryViewModel = viewModel(factory = HistoryViewModel.factory(data, clock))
    HistoryRoute(vm)
}

@Composable
fun HistoryRoute(vm: HistoryViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    HistoryScreen(state, HistoryActions.of(vm))
}

class HistoryActions(
    val onOpenFilter: () -> Unit = {},
    val onCloseFilter: () -> Unit = {},
    val onApplyFilter: (HistoryFilter) -> Unit = {},
    val onClearFilter: () -> Unit = {},
    val onLoadMore: () -> Unit = {},
    val onLongPress: (String) -> Unit = {},
    val onToggle: (String) -> Unit = {},
    val onExitSelect: () -> Unit = {},
    val onSelectAll: () -> Unit = {},
    val onRequestDelete: () -> Unit = {},
    val onConfirmDelete: () -> Unit = {},
    val onDismissDelete: () -> Unit = {},
) {
    companion object {
        fun of(vm: HistoryViewModel) =
            HistoryActions(
                onOpenFilter = vm::openFilter,
                onCloseFilter = vm::closeFilter,
                onApplyFilter = vm::applyFilter,
                onClearFilter = vm::clearFilter,
                onLoadMore = vm::loadMore,
                onLongPress = vm::startSelecting,
                onToggle = vm::toggle,
                onExitSelect = vm::exitSelecting,
                onSelectAll = vm::selectAll,
                onRequestDelete = vm::requestDelete,
                onConfirmDelete = vm::confirmDelete,
                onDismissDelete = vm::dismissDelete,
            )
    }
}

private const val LOAD_MORE_DISTANCE = 20

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    state: HistoryUiState,
    actions: HistoryActions,
) {
    BackHandler(enabled = state.selecting, onBack = actions.onExitSelect)
    val listState = rememberLazyListState()
    LaunchedEffect(listState, state.items.size) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo
                .lastOrNull()
                ?.index ?: 0
        }.collect { last ->
            if (state.items.isNotEmpty() && last >= state.items.size - LOAD_MORE_DISTANCE) actions.onLoadMore()
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { HistoryTitle(state) },
                navigationIcon = {
                    if (state.selecting) {
                        IconButton(onClick = actions.onExitSelect, modifier = Modifier.testTag("history_exit_select")) {
                            Icon(painterResource(R.drawable.ic_ui_close), stringResource(R.string.history_select_exit))
                        }
                    }
                },
                actions = { TopBarActions(state, actions) },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!state.selecting && state.filter.isActive) FilterSummary(state, actions.onClearFilter)
            HistoryList(state, actions, listState)
        }
    }
    HistoryDialogs(state, actions)
}

@Composable
private fun HistoryList(
    state: HistoryUiState,
    actions: HistoryActions,
    listState: LazyListState,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("history_list"),
    ) {
        if (state.loaded && state.items.isEmpty()) {
            item {
                val text = if (state.filter.isActive) R.string.history_empty_filtered else R.string.history_empty
                Text(stringResource(text), Modifier.padding(vertical = 16.dp).testTag("history_empty"))
            }
        }
        items(state.items, key = { it.key() }) { item ->
            when (item) {
                is HistoryItem.Header -> {
                    DayHeader(item)
                }

                is HistoryItem.Row -> {
                    HistoryRowView(
                        item.row,
                        state.selecting,
                        item.row.id in state.selected,
                        actions,
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryDialogs(
    state: HistoryUiState,
    actions: HistoryActions,
) {
    if (state.filterOpen) {
        FilterSheet(state.filter, state.trackers, actions.onApplyFilter, actions.onCloseFilter)
    }
    if (state.confirmDelete) {
        val count = state.selected.size
        AlertDialog(
            onDismissRequest = actions.onDismissDelete,
            title = { Text(pluralStringResource(R.plurals.history_delete_title, count, count)) },
            confirmButton = {
                TextButton(onClick = actions.onConfirmDelete, modifier = Modifier.testTag("history_delete_confirm")) {
                    Text(stringResource(R.string.main_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = actions.onDismissDelete, modifier = Modifier.testTag("history_delete_cancel")) {
                    Text(stringResource(R.string.main_delete_cancel))
                }
            },
        )
    }
}

private fun HistoryItem.key(): String =
    when (this) {
        is HistoryItem.Header -> "h-$date"
        is HistoryItem.Row -> row.id
    }

@Composable
private fun HistoryTitle(state: HistoryUiState) {
    if (state.selecting) {
        val n = state.selected.size
        Text(pluralStringResource(R.plurals.history_selected, n, n), Modifier.testTag("history_selected_count"))
    } else {
        Text(stringResource(R.string.history_title))
    }
}

/** The active filter in words, with a clear button; shown under the bar in normal mode. */
@Composable
private fun FilterSummary(
    state: HistoryUiState,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp).testTag("history_summary"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            filterSummary(state.filter, state.trackers),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onClear, modifier = Modifier.testTag("history_filter_clear")) {
            Icon(painterResource(R.drawable.ic_ui_close), stringResource(R.string.history_filter_clear))
        }
    }
}

@Composable
private fun TopBarActions(
    state: HistoryUiState,
    actions: HistoryActions,
) {
    if (state.selecting) {
        TextButton(onClick = actions.onSelectAll, modifier = Modifier.testTag("history_select_all")) {
            Text(stringResource(R.string.history_select_all))
        }
        IconButton(onClick = actions.onRequestDelete, modifier = Modifier.testTag("history_delete")) {
            Icon(painterResource(R.drawable.ic_ui_delete), stringResource(R.string.history_delete))
        }
    }
    IconButton(onClick = actions.onOpenFilter, modifier = Modifier.testTag("history_filter")) {
        Icon(painterResource(R.drawable.ic_ui_filter), stringResource(R.string.history_filter))
    }
}

@Composable
private fun DayHeader(header: HistoryItem.Header) {
    val text =
        when (header.kind) {
            DayKind.TODAY -> stringResource(R.string.history_today)
            DayKind.YESTERDAY -> stringResource(R.string.history_yesterday)
            DayKind.OTHER -> DATE_FORMAT.format(header.date)
        }
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp).testTag("day_${header.date}"),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRowView(
    row: HistoryRow,
    selecting: Boolean,
    isSelected: Boolean,
    actions: HistoryActions,
) {
    val haptic = LocalHapticFeedback.current
    val time = currentTimeFormatter().time(row.time)
    val source = row.source?.let { stringResource(sourceLabel(it)) }.orEmpty()
    val locale = LocalConfiguration.current.locales[0]
    val cost = row.cost?.let { MoneyFormat.format(it.micros, it.currency, locale) }
    val base = stringResource(R.string.history_row, row.trackerName, time, source)
    val description = if (cost == null) base else "$base, $cost"
    val tap = { if (selecting) actions.onToggle(row.id) }
    val hold = {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        if (selecting) actions.onToggle(row.id) else actions.onLongPress(row.id)
    }
    val highlight = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(highlight)
                .combinedClickable(onClick = { tap() }, onLongClick = { hold() })
                .heightIn(min = 48.dp)
                .padding(vertical = 4.dp)
                .testTag("event_${row.id}")
                .clearAndSetSemantics {
                    contentDescription = description
                    selected = isSelected
                    onClick {
                        tap()
                        true
                    }
                    onLongClick {
                        hold()
                        true
                    }
                },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isSelected) {
            Icon(painterResource(R.drawable.ic_ui_check), null, Modifier.size(24.dp))
        } else {
            TrackerIcon(row.icon)
        }
        Text(row.trackerName, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                if (source.isEmpty()) time else "$time · $source",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (cost != null) {
                Text(cost, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("cost_${row.id}"))
            }
        }
    }
}

private fun sourceLabel(source: EventSource): Int =
    when (source) {
        EventSource.APP -> R.string.history_source_app
        EventSource.WIDGET -> R.string.history_source_widget
        EventSource.TILE -> R.string.history_source_tile
        EventSource.NOTIFICATION -> R.string.history_source_notification
    }

private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
