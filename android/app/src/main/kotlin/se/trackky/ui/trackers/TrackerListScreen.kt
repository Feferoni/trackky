package se.trackky.ui.trackers

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import se.trackky.R
import se.trackky.data.Tracker
import se.trackky.data.TrackerError
import se.trackky.data.TrackkyData
import se.trackky.icons.TrackerIcon

@Composable
fun TrackerListRoute(
    data: TrackkyData,
    onBack: () -> Unit,
    onNew: () -> Unit,
    onEdit: (String) -> Unit,
) {
    val vm: TrackerListViewModel = viewModel(factory = TrackerListViewModel.factory(data))
    TrackerListRoute(vm, onBack, onNew, onEdit)
}

@Composable
fun TrackerListRoute(
    viewModel: TrackerListViewModel,
    onBack: () -> Unit,
    onNew: () -> Unit,
    onEdit: (String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    TrackerListScreen(
        state = state,
        onBack = onBack,
        onNew = onNew,
        onEdit = onEdit,
        onArchive = viewModel::archive,
        onRestore = viewModel::restore,
        onReorder = viewModel::reorder,
        onMove = viewModel::move,
        onDismissError = viewModel::dismissError,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerListScreen(
    state: TrackerListState,
    onBack: () -> Unit,
    onNew: () -> Unit,
    onEdit: (String) -> Unit,
    onArchive: (String) -> Unit,
    onRestore: (String) -> Unit,
    onReorder: (List<String>) -> Unit,
    onMove: (String, Int) -> Unit,
    onDismissError: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.trackers_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_ui_arrow_back), stringResource(R.string.trackers_back))
                    }
                },
                actions = {
                    IconButton(onClick = onNew, modifier = Modifier.testTag("add_tracker")) {
                        Icon(painterResource(R.drawable.ic_ui_add), stringResource(R.string.trackers_add))
                    }
                },
            )
        },
    ) { padding ->
        TrackerRows(
            state = state,
            onEdit = onEdit,
            onArchive = onArchive,
            onRestore = onRestore,
            onReorder = onReorder,
            onMove = onMove,
            modifier = Modifier.padding(padding),
        )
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
private fun TrackerRows(
    state: TrackerListState,
    onEdit: (String) -> Unit,
    onArchive: (String) -> Unit,
    onRestore: (String) -> Unit,
    onReorder: (List<String>) -> Unit,
    onMove: (String, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    // The order is edited locally while a drag is in progress and committed when the finger lifts.
    val order = remember(state.active) { mutableStateListOf<Tracker>().apply { addAll(state.active) } }
    var dragging by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }

    fun swapIfPastHalf() {
        val id = dragging ?: return
        val index = order.indexOfFirst { it.id == id }
        val height = listState.heightOf(id) ?: return
        if (index < 0) return
        if (offset > height / 2 && index < order.lastIndex) {
            order.add(index + 1, order.removeAt(index))
            offset -= height
        } else if (offset < -height / 2 && index > 0) {
            order.add(index - 1, order.removeAt(index))
            offset += height
        }
    }

    fun finishDrag(commit: Boolean) {
        dragging = null
        offset = 0f
        if (commit) {
            val ids = order.map { it.id }
            if (ids != state.active.map { it.id }) onReorder(ids)
        } else {
            order.clear()
            order.addAll(state.active)
        }
    }

    LazyColumn(state = listState, modifier = modifier.fillMaxWidth().testTag("tracker_list")) {
        if (state.loaded &&
            order.isEmpty()
        ) {
            item { Text(stringResource(R.string.trackers_empty), Modifier.padding(16.dp)) }
        }
        items(order, key = { it.id }) { tracker ->
            val index = order.indexOfFirst { it.id == tracker.id }
            val isDragged = dragging == tracker.id
            TrackerRow(
                tracker = tracker,
                modifier =
                    Modifier
                        .zIndex(if (isDragged) 1f else 0f)
                        .graphicsLayer { translationY = if (isDragged) offset else 0f },
                onMoveUp = if (index > 0) ({ onMove(tracker.id, -1) }) else null,
                onMoveDown = if (index < order.lastIndex) ({ onMove(tracker.id, 1) }) else null,
                onClick = { onEdit(tracker.id) },
                trailing = {
                    IconButton(
                        onClick = { onArchive(tracker.id) },
                        modifier = Modifier.testTag("archive_${tracker.id}"),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_ui_archive),
                            stringResource(R.string.trackers_archive, tracker.name),
                        )
                    }
                    Box(
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("handle_${tracker.id}")
                                .pointerInput(tracker.id) {
                                    detectDragGestures(
                                        onDragStart = {
                                            dragging = tracker.id
                                            offset = 0f
                                        },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            offset += amount.y
                                            swapIfPastHalf()
                                        },
                                        onDragEnd = { finishDrag(commit = true) },
                                        onDragCancel = { finishDrag(commit = false) },
                                    )
                                },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_ui_drag_handle),
                            stringResource(R.string.trackers_drag_handle, tracker.name),
                        )
                    }
                },
            )
        }
        if (state.archived.isNotEmpty()) {
            item(key = "archived-header") {
                Text(
                    stringResource(R.string.trackers_archived_header),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
                )
            }
            items(state.archived, key = { "archived-" + it.id }) { tracker ->
                TrackerRow(
                    tracker = tracker,
                    modifier = Modifier.alpha(ARCHIVED_ALPHA),
                    onMoveUp = null,
                    onMoveDown = null,
                    onClick = { onEdit(tracker.id) },
                    trailing = {
                        IconButton(
                            onClick = { onRestore(tracker.id) },
                            modifier = Modifier.testTag("restore_${tracker.id}"),
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_ui_unarchive),
                                stringResource(R.string.trackers_restore, tracker.name),
                            )
                        }
                    },
                )
            }
        }
    }
}

private fun LazyListState.heightOf(id: String): Int? = layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.size

@Composable
private fun TrackerRow(
    tracker: Tracker,
    modifier: Modifier,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val color = Color(tracker.color)
    val onColor = if (color.luminance() > LUMINANCE_SPLIT) Color.Black else Color.White
    val up = stringResource(R.string.trackers_move_up)
    val down = stringResource(R.string.trackers_move_down)
    Surface(modifier = modifier.fillMaxWidth()) {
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
                        .clickable(onClick = onClick)
                        .semantics {
                            customActions =
                                listOfNotNull(
                                    onMoveUp?.let { move ->
                                        CustomAccessibilityAction(up) {
                                            move()
                                            true
                                        }
                                    },
                                    onMoveDown?.let { move ->
                                        CustomAccessibilityAction(down) {
                                            move()
                                            true
                                        }
                                    },
                                )
                        },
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
}

private const val LUMINANCE_SPLIT = 0.5f
private const val ARCHIVED_ALPHA = 0.7f
