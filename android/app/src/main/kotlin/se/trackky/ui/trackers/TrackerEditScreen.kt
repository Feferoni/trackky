package se.trackky.ui.trackers

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import se.trackky.R
import se.trackky.cost.Currencies
import se.trackky.data.TrackerColors
import se.trackky.data.TrackerError
import se.trackky.data.TrackkyData
import se.trackky.icons.CropRect
import se.trackky.icons.CustomIcons
import se.trackky.icons.IconImportError
import se.trackky.icons.TrackerIcon
import se.trackky.icons.TrackerIcons

@Composable
fun TrackerEditRoute(
    data: TrackkyData,
    trackerId: String?,
    onDone: () -> Unit,
    currency: StateFlow<String> = MutableStateFlow(Currencies.FALLBACK),
) {
    val icons = LocalIconImports.current
    val vm: TrackerEditViewModel =
        viewModel(key = "edit-$trackerId", factory = TrackerEditViewModel.factory(data, trackerId, icons, currency))
    TrackerEditRoute(vm, onDone)
}

@Composable
fun TrackerEditRoute(
    viewModel: TrackerEditViewModel,
    onDone: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.saved) { if (state.saved) onDone() }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) viewModel.onImagePicked(uri)
        }
    TrackerEditScreen(
        state = state,
        onBack = onDone,
        onName = viewModel::setName,
        onIcon = viewModel::setIcon,
        onColor = viewModel::setColor,
        onSave = viewModel::save,
        onUpload = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        onCropConfirm = viewModel::confirmCrop,
        onCropCancel = viewModel::cancelCrop,
        onDismissIconError = viewModel::dismissIconError,
        cost =
            CostEditCallbacks(
                onAddField = { viewModel.addField() },
                onFieldName = viewModel::setFieldName,
                onFieldKind = viewModel::setFieldKind,
                onFieldValue = viewModel::setFieldValue,
                onMoveField = viewModel::moveField,
                onRemoveField = viewModel::removeField,
                onConfirmFieldDelete = viewModel::confirmFieldDelete,
                onCancelFieldDelete = viewModel::cancelFieldDelete,
                onAddOperand = viewModel::addOperand,
                onAddOperator = viewModel::addOperator,
                onAddBracket = viewModel::addBracket,
                onReplaceChip = viewModel::replaceChip,
                onRemoveChip = viewModel::removeChip,
                onClearFormula = viewModel::clearFormula,
            ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerEditScreen(
    state: TrackerEditState,
    onBack: () -> Unit,
    onName: (String) -> Unit,
    onIcon: (String) -> Unit,
    onColor: (Int) -> Unit,
    onSave: () -> Unit,
    onUpload: () -> Unit = {},
    onCropConfirm: (CropRect) -> Unit = {},
    onCropCancel: () -> Unit = {},
    onDismissIconError: () -> Unit = {},
    cost: CostEditCallbacks = CostEditCallbacks(),
) {
    state.cropImage?.let { CropDialog(it, state.iconBusy, onCropConfirm, onCropCancel) }
    state.iconError?.let { IconErrorDialog(it, onDismissIconError) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(if (state.isNew) R.string.edit_title_new else R.string.edit_title_edit))
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_ui_arrow_back), stringResource(R.string.trackers_back))
                    }
                },
                actions = {
                    TextButton(onClick = onSave, enabled = state.canSave, modifier = Modifier.testTag("save")) {
                        Text(stringResource(R.string.edit_save))
                    }
                },
            )
        },
    ) { padding ->
        when {
            state.notFound -> Text(stringResource(R.string.edit_not_found), Modifier.padding(padding).padding(16.dp))
            !state.loaded -> Box(Modifier.fillMaxSize().padding(padding))
            else -> EditForm(state, padding, onName, onIcon, onColor, onUpload, cost)
        }
    }
}

@Composable
private fun EditForm(
    state: TrackerEditState,
    padding: PaddingValues,
    onName: (String) -> Unit,
    onIcon: (String) -> Unit,
    onColor: (Int) -> Unit,
    onUpload: () -> Unit,
    cost: CostEditCallbacks,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val icons = remember(query) { TrackerIcons.search(query) }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 56.dp),
        modifier = Modifier.fillMaxSize().padding(padding).testTag("edit_grid"),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        fullSpan {
            NameField(state, onName)
        }
        fullSpan { FieldsSection(state, cost) }
        fullSpan { CostSection(state, cost) }
        fullSpan { SectionHeader(R.string.edit_color_header) }
        items(TrackerColors.palette, key = { "color-$it" }) { color ->
            ColorSwatch(color, selected = color == state.color, index = TrackerColors.palette.indexOf(color) + 1) {
                onColor(color)
            }
        }
        fullSpan { SectionHeader(R.string.edit_icon_header) }
        fullSpan {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.edit_icon_search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("icon_search"),
            )
        }
        if (state.canUpload) {
            item(key = "icon-upload") { UploadTile(busy = state.iconBusy, onClick = onUpload) }
        }
        if (CustomIcons.isCustomKey(state.icon)) {
            item(key = "icon-current-custom") {
                IconCell(
                    selected = true,
                    description = stringResource(R.string.edit_icon_uploaded),
                    tag = "icon_custom",
                ) {
                    TrackerIcon(state.icon, size = 40.dp)
                }
            }
        }
        if (icons.isEmpty()) fullSpan { Text(stringResource(R.string.edit_icon_none_found)) }
        items(icons, key = { "icon-" + it.key }) { icon ->
            val description = stringResource(R.string.edit_icon_option, icon.label)
            val selected = icon.key == state.icon
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .selectable(selected = selected, role = Role.RadioButton, onClick = { onIcon(icon.key) })
                        .semantics { contentDescription = description }
                        .testTag("icon_${icon.key}"),
            ) {
                TrackerIcon(icon.key, size = 28.dp)
            }
        }
    }
}

@Composable
private fun UploadTile(
    busy: Boolean,
    onClick: () -> Unit,
) {
    val description = stringResource(R.string.edit_icon_upload)
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .size(56.dp)
                .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), CircleShape)
                .clip(CircleShape)
                .clickable(enabled = !busy, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = description }
                .testTag("icon_upload"),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painterResource(R.drawable.ic_ui_add), contentDescription = null, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.edit_icon_upload_short), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun IconCell(
    selected: Boolean,
    description: String,
    tag: String,
    content: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .semantics { contentDescription = description }
                .testTag(tag),
    ) { content() }
}

@Composable
private fun IconErrorDialog(
    error: IconImportError,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.edit_icon_error_ok)) } },
        text = {
            Text(
                stringResource(
                    when (error) {
                        IconImportError.FILE_TOO_LARGE -> R.string.edit_icon_error_file_too_large
                        IconImportError.DIMENSIONS_TOO_LARGE -> R.string.edit_icon_error_dimensions
                        IconImportError.NOT_AN_IMAGE -> R.string.edit_icon_error_not_image
                        IconImportError.STORAGE_FAILED -> R.string.edit_icon_error_storage
                    },
                ),
                modifier = Modifier.testTag("icon_error"),
            )
        },
    )
}

@Composable
private fun NameField(
    state: TrackerEditState,
    onName: (String) -> Unit,
) {
    val error = state.nameError ?: state.saveError
    OutlinedTextField(
        value = state.name,
        onValueChange = onName,
        label = { Text(stringResource(R.string.edit_name_label)) },
        singleLine = true,
        isError = error != null,
        supportingText = { error?.let { Text(stringResource(it.messageRes()), Modifier.testTag("name_error")) } },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.fillMaxWidth().testTag("name_field"),
    )
}

@Composable
private fun SectionHeader(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun ColorSwatch(
    color: Int,
    selected: Boolean,
    index: Int,
    onClick: () -> Unit,
) {
    val description = stringResource(R.string.edit_color_option, index)
    val ring = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent
    Box(
        modifier =
            Modifier
                .size(56.dp)
                .border(BorderStroke(3.dp, ring), CircleShape)
                .padding(6.dp)
                .clip(CircleShape)
                .background(Color(color))
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .semantics { contentDescription = description }
                .testTag("color_$color"),
    )
}

private fun LazyGridScope.fullSpan(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { content() }
}

/** The text shown for a refusal; shared by the editor and the list screen. */
fun TrackerError.messageRes(): Int =
    when (this) {
        TrackerError.NAME_EMPTY -> R.string.edit_name_error_empty

        TrackerError.NAME_TOO_LONG -> R.string.edit_name_error_too_long

        TrackerError.NAME_TAKEN -> R.string.edit_name_error_taken

        TrackerError.ICON_INVALID,
        TrackerError.COLOR_INVALID,
        TrackerError.NOT_FOUND,
        TrackerError.COST_INVALID,
        -> R.string.trackers_error_generic
    }
