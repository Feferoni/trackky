package se.trackky.ui.main

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import se.trackky.R
import se.trackky.data.Tracker
import se.trackky.data.TrackkyData
import se.trackky.icons.TrackerIcon
import se.trackky.ui.nav.OverflowEntry
import se.trackky.ui.nav.Routes
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun MainRoute(
    data: TrackkyData,
    overflowEntries: List<OverflowEntry>,
    onNavigate: (String) -> Unit,
) {
    val vm: MainViewModel = viewModel(factory = MainViewModel.factory(data))
    MainRoute(vm, overflowEntries, onNavigate)
}

@Composable
fun MainRoute(
    viewModel: MainViewModel,
    overflowEntries: List<OverflowEntry>,
    onNavigate: (String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val undoLabel = stringResource(R.string.main_undo)
    val resources = LocalResources.current

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            when (message) {
                is MainMessage.Logged -> {
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        val result =
                            snackbarHostState.showSnackbar(
                                message = resources.getString(R.string.main_logged, message.trackerName),
                                actionLabel = undoLabel,
                                duration = SnackbarDuration.Short,
                            )
                        if (result == SnackbarResult.ActionPerformed) viewModel.undo(message.eventId)
                    }
                }
            }
        }
    }

    MainScreen(
        state = state,
        snackbarHostState = snackbarHostState,
        overflowEntries = overflowEntries,
        onTap = viewModel::onTap,
        onEditTracker = { onNavigate(Routes.editTracker(it)) },
        onRequestDelete = viewModel::requestDelete,
        onConfirmDelete = viewModel::confirmDelete,
        onDismissDelete = viewModel::dismissDelete,
        onNavigate = onNavigate,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    state: MainUiState,
    snackbarHostState: SnackbarHostState,
    overflowEntries: List<OverflowEntry>,
    onTap: (Tracker) -> Unit,
    onEditTracker: (String) -> Unit,
    onRequestDelete: (String) -> Unit,
    onConfirmDelete: () -> Unit,
    onDismissDelete: () -> Unit,
    onNavigate: (String) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = { OverflowMenu(overflowEntries, onNavigate) },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 150.dp),
            modifier = Modifier.fillMaxSize().padding(padding).testTag("main_grid"),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.loaded && state.tiles.isEmpty()) {
                fullSpan { Text(stringResource(R.string.main_no_trackers)) }
            }
            items(state.tiles, key = { it.tracker.id }) { tile -> TrackerButton(tile, onTap, onEditTracker) }
            fullSpan {
                Text(
                    text = stringResource(R.string.main_today_events),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (state.loaded && state.events.isEmpty()) {
                fullSpan { Text(stringResource(R.string.main_no_events)) }
            }
            items(state.events, key = { "event-" + it.id }, span = { GridItemSpan(maxLineSpan) }) { row ->
                EventListRow(row, onRequestDelete)
            }
        }
    }
    state.pendingDelete?.let { DeleteDialog(it, onConfirmDelete, onDismissDelete) }
}

private fun androidx.compose.foundation.lazy.grid.LazyGridScope.fullSpan(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { content() }
}

@Composable
private fun OverflowMenu(
    entries: List<OverflowEntry>,
    onNavigate: (String) -> Unit,
) {
    // No entries, no menu: there must never be a dead overflow button.
    if (entries.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    IconButton(onClick = { expanded = true }) {
        val label = stringResource(R.string.main_more_options)
        Text("⋮", modifier = Modifier.semantics { contentDescription = label })
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
        entries.forEach { entry ->
            DropdownMenuItem(
                text = { Text(stringResource(entry.label)) },
                onClick = {
                    expanded = false
                    onNavigate(entry.route)
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackerButton(
    tile: TrackerTile,
    onTap: (Tracker) -> Unit,
    onEdit: (String) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val container = Color(tile.tracker.color)
    val content = if (container.luminance() > LUMINANCE_SPLIT) Color.Black else Color.White
    val description = pluralStringResource(R.plurals.main_tracker_button, tile.count, tile.tracker.name, tile.count)
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 140.dp)
                .clip(CardDefaults.shape)
                // Tap logs an entry; a long press opens the tracker editor (events use long press to delete).
                .combinedClickable(
                    role = Role.Button,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        onTap(tile.tracker)
                    },
                    onLongClickLabel = stringResource(R.string.main_edit_tracker_label),
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onEdit(tile.tracker.id)
                    },
                ).testTag("tracker_${tile.tracker.id}")
                .clearAndSetSemantics { contentDescription = description },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TrackerIcon(tile.tracker.icon, size = 40.dp, tint = content)
            Text(tile.tracker.name, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text(
                text = tile.count.toString(),
                style = MaterialTheme.typography.displayMedium,
                modifier = Modifier.testTag("count_${tile.tracker.id}"),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EventListRow(
    row: EventRow,
    onRequestDelete: (String) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val time = formatTime(row.time)
    val description = stringResource(R.string.main_event_row, row.trackerName, time)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = {},
                    onLongClickLabel = stringResource(R.string.main_delete_event_label),
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onRequestDelete(row.id)
                    },
                ).heightIn(min = 48.dp)
                .testTag("event_${row.id}")
                .clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(row.trackerName, style = MaterialTheme.typography.bodyLarge)
        Text(time, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun DeleteDialog(
    row: EventRow,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.main_delete_title)) },
        text = { Text(stringResource(R.string.main_delete_message, row.trackerName, formatTime(row.time))) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.main_delete_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.main_delete_cancel)) } },
    )
}

private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

private fun formatTime(time: LocalTime): String = timeFormatter.format(time)

private const val LUMINANCE_SPLIT = 0.5f
