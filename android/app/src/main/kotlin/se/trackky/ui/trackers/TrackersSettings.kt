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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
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
import se.trackky.ui.main.TrackerDeleteDialog
import se.trackky.ui.settings.SettingsArea
import se.trackky.ui.settings.SettingsPage
import se.trackky.ui.settings.SettingsSection
import se.trackky.ui.settings.SettingsSectionBlock

/** What the Trackers area can ask for; the same actions as Home's long-press menu. */
class TrackerListActions(
    val onEdit: (String) -> Unit = {},
    val onNew: () -> Unit = {},
    val onMove: (String, Int) -> Unit = { _, _ -> },
    val onHide: (String) -> Unit = {},
    val onUnhide: (String) -> Unit = {},
    val onRequestDelete: (String) -> Unit = {},
    val onConfirmDelete: () -> Unit = {},
    val onDismissDelete: () -> Unit = {},
    val onDismissError: () -> Unit = {},
)

/** Settings → Trackers: the active trackers (reorder, edit, hide, delete) and the hidden ones (unhide, edit, delete). */
@Composable
fun TrackerListRoute(
    data: TrackkyData,
    onEdit: (String) -> Unit,
    onNew: () -> Unit,
) {
    val vm: TrackerListViewModel = viewModel(factory = TrackerListViewModel.factory(data))
    TrackerListRoute(vm, onEdit, onNew)
}

@Composable
fun TrackerListRoute(
    viewModel: TrackerListViewModel,
    onEdit: (String) -> Unit,
    onNew: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    TrackerListScreen(
        state,
        TrackerListActions(
            onEdit = onEdit,
            onNew = onNew,
            onMove = viewModel::move,
            onHide = viewModel::archive,
            onUnhide = viewModel::restore,
            onRequestDelete = viewModel::requestDelete,
            onConfirmDelete = viewModel::confirmDelete,
            onDismissDelete = viewModel::dismissDelete,
            onDismissError = viewModel::dismissError,
        ),
    )
}

@Composable
fun TrackerListScreen(
    state: TrackerListState,
    actions: TrackerListActions,
) {
    SettingsPage(SettingsArea.TRACKERS) {
        SettingsSectionBlock(SettingsSection.ACTIVE) {
            if (state.loaded && state.active.isEmpty()) {
                Text(stringResource(R.string.main_empty_hint), modifier = Modifier.testTag("active_empty"))
            }
            state.active.forEachIndexed { index, tracker ->
                ActiveTrackerRow(
                    tracker = tracker,
                    canMoveEarlier = index > 0,
                    canMoveLater = index < state.active.lastIndex,
                    actions = actions,
                )
            }
            Button(onClick = actions.onNew, modifier = Modifier.testTag("add_tracker")) {
                Icon(painterResource(R.drawable.ic_ui_add), null)
                Text(stringResource(R.string.trackers_add), modifier = Modifier.padding(start = 8.dp))
            }
        }
        SettingsSectionBlock(SettingsSection.HIDDEN) {
            if (state.loaded && state.archived.isEmpty()) {
                Text(stringResource(R.string.trackers_hidden_empty), modifier = Modifier.testTag("hidden_empty"))
            }
            state.archived.forEach { tracker -> HiddenTrackerRow(tracker, actions) }
        }
    }
    state.pendingDelete?.let { TrackerDeleteDialog(it, actions.onConfirmDelete, actions.onDismissDelete) }
    state.error?.let { error ->
        AlertDialog(
            onDismissRequest = actions.onDismissError,
            text = {
                val message =
                    if (error == TrackerError.NAME_TAKEN) R.string.trackers_restore_failed_name else error.messageRes()
                Text(stringResource(message))
            },
            confirmButton = {
                TextButton(
                    onClick = actions.onDismissError,
                ) { Text(stringResource(R.string.trackers_error_dismiss)) }
            },
        )
    }
}

@Composable
private fun ActiveTrackerRow(
    tracker: Tracker,
    canMoveEarlier: Boolean,
    canMoveLater: Boolean,
    actions: TrackerListActions,
) {
    TrackerRow(tracker, onClick = { actions.onEdit(tracker.id) }) {
        IconButton(
            onClick = { actions.onMove(tracker.id, -1) },
            enabled = canMoveEarlier,
            modifier = Modifier.testTag("tracker_up_${tracker.id}"),
        ) {
            Icon(
                painterResource(R.drawable.ic_ui_arrow_up),
                stringResource(R.string.trackers_move_earlier, tracker.name),
            )
        }
        IconButton(
            onClick = { actions.onMove(tracker.id, 1) },
            enabled = canMoveLater,
            modifier = Modifier.testTag("tracker_down_${tracker.id}"),
        ) {
            Icon(
                painterResource(R.drawable.ic_ui_arrow_down),
                stringResource(R.string.trackers_move_later, tracker.name),
            )
        }
        TrackerMenu(tracker) { close ->
            MenuItem(R.string.main_menu_edit, "menu_edit_${tracker.id}") {
                close()
                actions.onEdit(tracker.id)
            }
            MenuItem(R.string.main_menu_hide, "menu_hide_${tracker.id}") {
                close()
                actions.onHide(tracker.id)
            }
            MenuItem(R.string.main_menu_delete, "menu_delete_${tracker.id}") {
                close()
                actions.onRequestDelete(tracker.id)
            }
        }
    }
}

@Composable
private fun HiddenTrackerRow(
    tracker: Tracker,
    actions: TrackerListActions,
) {
    TrackerRow(tracker, onClick = { actions.onEdit(tracker.id) }, modifier = Modifier.alpha(HIDDEN_ALPHA)) {
        TextButton(onClick = { actions.onUnhide(tracker.id) }, modifier = Modifier.testTag("restore_${tracker.id}")) {
            Text(stringResource(R.string.trackers_unhide))
        }
        TrackerMenu(tracker) { close ->
            MenuItem(R.string.main_menu_edit, "menu_edit_${tracker.id}") {
                close()
                actions.onEdit(tracker.id)
            }
            MenuItem(R.string.main_menu_delete, "menu_delete_${tracker.id}") {
                close()
                actions.onRequestDelete(tracker.id)
            }
        }
    }
}

/** The tracker's colored icon and name (tap to edit), then [trailing] buttons. */
@Composable
private fun TrackerRow(
    tracker: Tracker,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    val color = Color(tracker.color)
    val onColor = if (color.luminance() > LUMINANCE_SPLIT) Color.Black else Color.White
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onClick)
                    .testTag("row_${tracker.id}"),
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
        trailing()
    }
}

/** The ⋮ button of a row and its dropdown; [items] gets the function that closes the menu. */
@Composable
private fun TrackerMenu(
    tracker: Tracker,
    items: @Composable (close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("tracker_menu_${tracker.id}")) {
            Icon(painterResource(R.drawable.ic_ui_more), stringResource(R.string.trackers_options, tracker.name))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { items { open = false } }
    }
}

@Composable
private fun MenuItem(
    label: Int,
    tag: String,
    onClick: () -> Unit,
) = DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = onClick, modifier = Modifier.testTag(tag))

private const val LUMINANCE_SPLIT = 0.5f
private const val HIDDEN_ALPHA = 0.7f
