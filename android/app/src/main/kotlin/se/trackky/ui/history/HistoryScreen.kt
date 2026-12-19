package se.trackky.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import se.trackky.R
import se.trackky.data.TrackkyData
import se.trackky.ui.main.DeleteDialog
import se.trackky.ui.main.EventListRow
import se.trackky.ui.main.MainUiState
import se.trackky.ui.main.MainViewModel

/** Placeholder History screen: today's events with long-press delete. Task 021 replaces it. */
@Composable
fun HistoryRoute(data: TrackkyData) {
    val vm: MainViewModel = viewModel(factory = MainViewModel.factory(data))
    val state by vm.state.collectAsStateWithLifecycle()
    HistoryScreen(state, vm::requestDelete, vm::confirmDelete, vm::dismissDelete)
}

@Composable
fun HistoryScreen(
    state: MainUiState,
    onRequestDelete: (String) -> Unit,
    onConfirmDelete: () -> Unit,
    onDismissDelete: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp).testTag("history_list"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item { Text(stringResource(R.string.main_today_events), style = MaterialTheme.typography.titleMedium) }
        if (state.loaded && state.events.isEmpty()) item { Text(stringResource(R.string.main_no_events)) }
        items(state.events, key = { it.id }) { row -> EventListRow(row, onRequestDelete) }
    }
    state.pendingDelete?.let { DeleteDialog(it, onConfirmDelete, onDismissDelete) }
}
