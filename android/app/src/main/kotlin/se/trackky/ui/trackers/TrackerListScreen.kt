package se.trackky.ui.trackers

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import se.trackky.R
import se.trackky.data.Tracker
import se.trackky.data.TrackerError
import se.trackky.data.TrackkyData
import se.trackky.icons.TrackerIcon

/** Settings → Trackers: the hidden trackers, each with Unhide. New trackers and ordering live on Home. */
@Composable
fun TrackerListRoute(
    data: TrackkyData,
    onEdit: (String) -> Unit,
) {
    val vm: TrackerListViewModel = viewModel(factory = TrackerListViewModel.factory(data))
    TrackerListRoute(vm, onEdit)
}

@Composable
fun TrackerListRoute(
    viewModel: TrackerListViewModel,
    onEdit: (String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    TrackerListScreen(
        state = state,
        onEdit = onEdit,
        onRestore = viewModel::restore,
        onDismissError = viewModel::dismissError,
    )
}

@Composable
fun TrackerListScreen(
    state: TrackerListState,
    onEdit: (String) -> Unit,
    onRestore: (String) -> Unit,
    onDismissError: () -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxWidth().testTag("tracker_list")) {
        item(key = "hidden-header") {
            Text(
                stringResource(R.string.trackers_archived_header),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
            )
        }
        if (state.loaded && state.archived.isEmpty()) {
            item(key = "hidden-empty") { Text(stringResource(R.string.trackers_hidden_empty), Modifier.padding(16.dp)) }
        }
        items(state.archived, key = { it.id }) { tracker ->
            HiddenTrackerRow(tracker, onClick = { onEdit(tracker.id) }, onRestore = { onRestore(tracker.id) })
        }
    }
    state.error?.let { error ->
        AlertDialog(
            onDismissRequest = onDismissError,
            text = {
                val message =
                    if (error == TrackerError.NAME_TAKEN) R.string.trackers_restore_failed_name else error.messageRes()
                Text(stringResource(message))
            },
            confirmButton = {
                TextButton(
                    onClick = onDismissError,
                ) { Text(stringResource(R.string.trackers_error_dismiss)) }
            },
        )
    }
}

@Composable
private fun HiddenTrackerRow(
    tracker: Tracker,
    onClick: () -> Unit,
    onRestore: () -> Unit,
) {
    val color = Color(tracker.color)
    val onColor = if (color.luminance() > LUMINANCE_SPLIT) Color.Black else Color.White
    Surface(modifier = Modifier.fillMaxWidth().alpha(HIDDEN_ALPHA)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("row_${tracker.id}")
                        .clickable(onClick = onClick),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(color)
                            .clearAndSetSemantics { },
                ) {
                    TrackerIcon(tracker.icon, tint = onColor)
                }
                Text(tracker.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            }
            TextButton(onClick = onRestore, modifier = Modifier.testTag("restore_${tracker.id}")) {
                Text(stringResource(R.string.trackers_unhide))
            }
        }
    }
}

private const val LUMINANCE_SPLIT = 0.5f
private const val HIDDEN_ALPHA = 0.7f
