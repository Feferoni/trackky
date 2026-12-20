package se.trackky.ui.main

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import se.trackky.R
import se.trackky.cost.MoneyFormat
import se.trackky.data.Tracker
import se.trackky.data.TrackkyData
import se.trackky.display.currentTimeFormatter
import se.trackky.icons.TrackerIcon
import se.trackky.ui.nav.Routes
import se.trackky.ui.trackers.PendingTrackerDelete
import java.time.LocalTime

@Composable
fun MainRoute(
    data: TrackkyData,
    onNavigate: (String) -> Unit,
) {
    val vm: MainViewModel = viewModel(factory = MainViewModel.factory(data))
    MainRoute(vm, onNavigate)
}

@Composable
fun MainRoute(
    viewModel: MainViewModel,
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
        actions =
            HomeActions(
                onTap = viewModel::onTap,
                onNew = { onNavigate(Routes.editTracker()) },
                onEdit = { onNavigate(Routes.editTracker(it)) },
                onHide = viewModel::hide,
                onRequestDelete = viewModel::requestDeleteTracker,
                onReorder = viewModel::reorder,
                onMove = viewModel::move,
                onConfirmDelete = viewModel::confirmDeleteTracker,
                onDismissDelete = viewModel::dismissDeleteTracker,
            ),
    )
}

/** What the Home grid can ask for; kept together so the screen stays previewable and testable. */
class HomeActions(
    val onTap: (Tracker) -> Unit,
    val onNew: () -> Unit,
    val onEdit: (String) -> Unit,
    val onHide: (String) -> Unit,
    val onRequestDelete: (String) -> Unit,
    val onReorder: (List<String>) -> Unit,
    val onMove: (String, Int) -> Unit,
    val onConfirmDelete: () -> Unit,
    val onDismissDelete: () -> Unit,
)

/** The drag in progress: which tile, where its centre is (grid coordinates) and how far the finger travelled. */
@Stable
private class DragState {
    var id by mutableStateOf<String?>(null)
    var center by mutableStateOf(Offset.Zero)
    var travel = 0f
}

@Composable
fun MainScreen(
    state: MainUiState,
    snackbarHostState: SnackbarHostState,
    actions: HomeActions,
) {
    val gridState = rememberLazyGridState()
    val currentActions by rememberUpdatedState(actions)
    val currentIds by rememberUpdatedState(state.tiles.map { it.tracker.id })
    val tilesById = state.tiles.associateBy { it.tracker.id }
    val drag = remember { DragState() }
    // The order being edited while a drag is in progress, and the dropped order until storage reports it.
    val working = remember { mutableStateListOf<String>() }
    var dropped by remember { mutableStateOf<List<String>?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(state.tiles.map { it.tracker.id }) { dropped = null }

    val shownIds = (if (drag.id != null) working.toList() else dropped ?: currentIds).filter { it in tilesById }

    val dragHandlers =
        remember(gridState) {
            DragHandlers(
                grid = gridState,
                drag = drag,
                working = working,
                touchSlop = touchSlop,
                shownIds = { (dropped ?: currentIds) },
                onStart = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                onDropped = { order ->
                    dropped = order
                    currentActions.onReorder(order)
                },
                onRelease = { menuFor = it },
            )
        }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (state.loaded && state.tiles.isEmpty()) {
            EmptyHome(actions.onNew, Modifier.padding(padding))
            return@Scaffold
        }
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(minSize = 150.dp),
            modifier = Modifier.fillMaxSize().padding(padding).testTag("main_grid"),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(shownIds.size, key = { shownIds[it] }) { index ->
                val id = shownIds[index]
                val tile = tilesById.getValue(id)
                TrackerBox(
                    tile = tile,
                    dragged = drag.id == id,
                    dragOffset = { dragHandlers.translationOf(id) },
                    menuOpen = menuFor == id,
                    modifier = Modifier.animateItemFor(this, drag.id == id),
                    handlers = dragHandlers,
                    actions = actions,
                    canMoveEarlier = index > 0,
                    canMoveLater = index < shownIds.lastIndex,
                    onOpenMenu = { menuFor = id },
                    onCloseMenu = { menuFor = null },
                )
            }
            item(key = ADD_KEY) { NewTrackerBox(actions.onNew) }
        }
    }
    state.pendingTrackerDelete?.let { TrackerDeleteDialog(it, actions.onConfirmDelete, actions.onDismissDelete) }
}

@Composable
private fun TrackerBox(
    tile: TrackerTile,
    dragged: Boolean,
    dragOffset: () -> Offset,
    menuOpen: Boolean,
    modifier: Modifier,
    handlers: DragHandlers,
    actions: HomeActions,
    canMoveEarlier: Boolean,
    canMoveLater: Boolean,
    onOpenMenu: () -> Unit,
    onCloseMenu: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val tracker = tile.tracker
    val container = Color(tracker.color)
    val content = if (container.luminance() > LUMINANCE_SPLIT) Color.Black else Color.White
    val description = pluralStringResource(R.plurals.main_tracker_button, tile.count, tracker.name, tile.count)
    val earlier = stringResource(R.string.main_move_earlier)
    val later = stringResource(R.string.main_move_later)
    val menuLabel = stringResource(R.string.main_menu_label)
    // Order matters: the gesture detector sits outside the graphicsLayer so that its coordinates do not move
    // with the lifted box, and inside clickable so that it sees (and consumes) the release first.
    // No clip here: it would cut off the lifted box as it leaves its own slot.
    Box(
        modifier =
            modifier
                .zIndex(if (dragged) 1f else 0f)
                .clickable(role = Role.Button) {
                    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    actions.onTap(tracker)
                }.pointerInput(tracker.id) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { handlers.start(tracker.id) },
                        onDrag = { change, amount ->
                            change.consume()
                            handlers.drag(amount)
                        },
                        onDragEnd = { handlers.end() },
                        onDragCancel = { handlers.cancel() },
                    )
                }.testTag("tracker_${tracker.id}")
                .clearAndSetSemantics {
                    contentDescription = description
                    onLongClick(menuLabel) {
                        onOpenMenu()
                        true
                    }
                    customActions =
                        listOfNotNull(
                            CustomAccessibilityAction(earlier) {
                                actions.onMove(tracker.id, -1)
                                true
                            }.takeIf { canMoveEarlier },
                            CustomAccessibilityAction(later) {
                                actions.onMove(tracker.id, 1)
                                true
                            }.takeIf { canMoveLater },
                        )
                }.graphicsLayer {
                    val o = dragOffset()
                    translationX = o.x
                    translationY = o.y
                    val lift = if (dragged) LIFT_SCALE else 1f
                    scaleX = lift
                    scaleY = lift
                },
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
            elevation = CardDefaults.cardElevation(defaultElevation = if (dragged) LIFT_ELEVATION else 0.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TrackerIcon(tracker.icon, size = 40.dp, tint = content)
                Text(tracker.name, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Text(
                    text = pluralStringResource(R.plurals.main_count_today, tile.count, tile.count),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.testTag("count_${tracker.id}"),
                )
                if (tile.costs.isNotEmpty()) {
                    val locale = LocalConfiguration.current.locales[0]
                    Text(
                        text =
                            stringResource(
                                R.string.main_cost_today,
                                tile.costs.joinToString(" + ") { MoneyFormat.format(it.micros, it.currency, locale) },
                            ),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("cost_${tracker.id}"),
                    )
                }
                tile.lastTime?.let {
                    Text(
                        text = stringResource(R.string.main_last_time, currentTimeFormatter().time(it)),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("last_${tracker.id}"),
                    )
                }
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = onCloseMenu) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.main_menu_edit)) },
                onClick = {
                    onCloseMenu()
                    actions.onEdit(tracker.id)
                },
                modifier = Modifier.testTag("menu_edit_${tracker.id}"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.main_menu_hide)) },
                onClick = {
                    onCloseMenu()
                    actions.onHide(tracker.id)
                },
                modifier = Modifier.testTag("menu_hide_${tracker.id}"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.main_menu_delete)) },
                onClick = {
                    onCloseMenu()
                    actions.onRequestDelete(tracker.id)
                },
                modifier = Modifier.testTag("menu_delete_${tracker.id}"),
            )
        }
    }
}

/** Placement animation for the boxes that make room; the lifted one follows the finger instead. */
private fun Modifier.animateItemFor(
    scope: androidx.compose.foundation.lazy.grid.LazyGridItemScope,
    dragged: Boolean,
): Modifier =
    with(scope) {
        animateItem(
            placementSpec =
                if (dragged) {
                    null
                } else {
                    androidx.compose.animation.core
                        .spring()
                },
        )
    }

/**
 * The long-press drag behind Home's reorder. A long press lifts the box ([start]); moving the finger drags
 * it and the boxes it passes swap places; releasing ([end]) saves the new order. A long press that is
 * released without having moved more than the touch slop reorders nothing and opens the menu instead.
 */
private class DragHandlers(
    private val grid: LazyGridState,
    private val drag: DragState,
    private val working: MutableList<String>,
    private val touchSlop: Float,
    private val shownIds: () -> List<String>,
    private val onStart: () -> Unit,
    private val onDropped: (List<String>) -> Unit,
    private val onRelease: (String) -> Unit,
) {
    private var startOrder: List<String> = emptyList()

    fun start(id: String) {
        val info = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id } ?: return
        startOrder = shownIds()
        working.clear()
        working.addAll(startOrder)
        drag.center = Offset(info.offset.x + info.size.width / 2f, info.offset.y + info.size.height / 2f)
        drag.travel = 0f
        drag.id = id
        onStart()
    }

    fun drag(amount: Offset) {
        val id = drag.id ?: return
        drag.center += amount
        drag.travel += amount.getDistance()
        val visible = grid.layoutInfo.visibleItemsInfo
        val own = visible.firstOrNull { it.key == id } ?: return
        val from = working.indexOf(id)
        // Wait until the grid has laid out the previous swap, or the boxes would swap back and forth.
        if (own.index != from) return
        val target =
            visible.firstOrNull {
                it.key != id &&
                    it.key != ADD_KEY &&
                    drag.center.x >= it.offset.x &&
                    drag.center.x < it.offset.x + it.size.width &&
                    drag.center.y >= it.offset.y &&
                    drag.center.y < it.offset.y + it.size.height
            } ?: return
        val to = working.indexOf(target.key)
        if (to >= 0) working.add(to, working.removeAt(from))
    }

    fun end() {
        val id = drag.id ?: return
        val order = working.toList()
        val moved = drag.travel > touchSlop
        drag.id = null
        when {
            order != startOrder -> onDropped(order)
            !moved -> onRelease(id)
        }
    }

    fun cancel() {
        drag.id = null
    }

    /** Where the lifted box has to be drawn, relative to the slot the grid currently gives it. */
    fun translationOf(id: String): Offset {
        if (drag.id != id) return Offset.Zero
        val info = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id } ?: return Offset.Zero
        return Offset(
            drag.center.x - (info.offset.x + info.size.width / 2f),
            drag.center.y - (info.offset.y + info.size.height / 2f),
        )
    }
}

/** Home with no trackers at all (a fresh install): nothing is shipped, so offer to add one. */
@Composable
private fun EmptyHome(
    onNew: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp).testTag("main_empty"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.main_empty_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.main_empty_hint),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onNew, modifier = Modifier.testTag("add_tracker")) {
            Text(stringResource(R.string.main_empty_add))
        }
    }
}

@Composable
private fun NewTrackerBox(onNew: () -> Unit) {
    val outline = MaterialTheme.colorScheme.outline
    val shape = CardDefaults.shape
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 140.dp)
                .clip(shape)
                .clickable(role = Role.Button, onClick = onNew)
                .drawBehind {
                    drawRoundRect(
                        color = outline,
                        cornerRadius = CornerRadius(DASH_RADIUS.dp.toPx()),
                        style =
                            Stroke(
                                width = 2.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(DASH.dp.toPx(), DASH.dp.toPx())),
                            ),
                    )
                }.testTag("add_tracker"),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(painterResource(R.drawable.ic_ui_add), null)
            Text(stringResource(R.string.trackers_add), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
internal fun TrackerDeleteDialog(
    pending: PendingTrackerDelete,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Text(
                pluralStringResource(
                    R.plurals.main_delete_tracker_message,
                    pending.entryCount,
                    pending.name,
                    pending.entryCount,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("delete_tracker_confirm")) {
                Text(stringResource(R.string.main_delete_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("delete_tracker_cancel")) {
                Text(stringResource(R.string.main_delete_cancel))
            }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EventListRow(
    row: EventRow,
    onRequestDelete: (String) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val time = currentTimeFormatter().time(row.time)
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
internal fun DeleteDialog(
    row: EventRow,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.main_delete_title)) },
        text = {
            Text(
                stringResource(R.string.main_delete_message, row.trackerName, currentTimeFormatter().time(row.time)),
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.main_delete_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.main_delete_cancel)) } },
    )
}

private const val ADD_KEY = "add-tracker"
private const val LUMINANCE_SPLIT = 0.5f
private const val LIFT_SCALE = 1.06f
private val LIFT_ELEVATION = 8.dp
private const val DASH = 8
private const val DASH_RADIUS = 12
