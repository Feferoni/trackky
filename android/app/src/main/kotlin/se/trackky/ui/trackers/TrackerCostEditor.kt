package se.trackky.ui.trackers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import se.trackky.R
import se.trackky.cost.CostFailure
import se.trackky.cost.Decimals
import se.trackky.cost.FieldKind
import se.trackky.cost.FieldProblem
import se.trackky.cost.FormulaEditing
import se.trackky.cost.FormulaGroup
import se.trackky.cost.FormulaItem
import se.trackky.cost.FormulaOp
import se.trackky.cost.FormulaText
import se.trackky.cost.GroupPath
import se.trackky.cost.TrackerField
import java.util.Locale

/** Everything the Fields and Cost sections of the tracker editor can ask for. */
data class CostEditCallbacks(
    val onAddField: () -> Unit = {},
    val onFieldName: (String, String) -> Unit = { _, _ -> },
    val onFieldKind: (String, FieldKind) -> Unit = { _, _ -> },
    val onFieldValue: (String, String) -> Unit = { _, _ -> },
    val onMoveField: (String, Int) -> Unit = { _, _ -> },
    val onRemoveField: (String) -> Unit = {},
    val onConfirmFieldDelete: () -> Unit = {},
    val onCancelFieldDelete: () -> Unit = {},
    val onAddOperand: (GroupPath, FormulaItem.Operand) -> Unit = { _, _ -> },
    val onAddOperator: (GroupPath, FormulaOp) -> Unit = { _, _ -> },
    val onAddBracket: (GroupPath) -> Unit = {},
    val onReplaceChip: (GroupPath, Int, FormulaItem) -> Unit = { _, _, _ -> },
    val onRemoveChip: (GroupPath, Int) -> Unit = { _, _ -> },
    val onClearFormula: () -> Unit = {},
)

@Composable
private fun locale(): Locale = LocalConfiguration.current.locales[0]

/** The "Fields" section: add, rename, re-order and delete fields, pick a kind and enter a value. */
@Composable
fun FieldsSection(
    state: TrackerEditState,
    callbacks: CostEditCallbacks,
) {
    Column(Modifier.fillMaxWidth().testTag("fields_section"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.edit_fields_header), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.edit_fields_hint), style = MaterialTheme.typography.bodySmall)
        state.fields.forEach { row -> FieldCard(row, state.hasMoneyField, state.currency, callbacks) }
        OutlinedButton(
            onClick = callbacks.onAddField,
            enabled = state.canAddField,
            modifier = Modifier.testTag("add_field"),
        ) {
            Icon(painterResource(R.drawable.ic_ui_add), contentDescription = null)
            Text(stringResource(R.string.edit_field_add), Modifier.padding(start = 8.dp))
        }
    }
    state.pendingFieldDelete?.let { pending ->
        AlertDialog(
            onDismissRequest = callbacks.onCancelFieldDelete,
            title = { Text(stringResource(R.string.edit_field_delete_title, pending.name)) },
            text = { Text(stringResource(R.string.edit_field_delete_message)) },
            confirmButton = {
                TextButton(
                    onClick = callbacks.onConfirmFieldDelete,
                    modifier = Modifier.testTag("confirm_field_delete"),
                ) {
                    Text(stringResource(R.string.edit_field_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = callbacks.onCancelFieldDelete,
                    modifier = Modifier.testTag("cancel_field_delete"),
                ) {
                    Text(stringResource(R.string.edit_field_delete_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FieldCard(
    row: FieldRow,
    hasMoney: Boolean,
    currency: String,
    callbacks: CostEditCallbacks,
) {
    val label = row.name.ifBlank { stringResource(R.string.edit_field_unnamed) }
    Surface(
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().testTag("field_${row.id}"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(
                value = row.name,
                onValueChange = { callbacks.onFieldName(row.id, it) },
                label = { Text(stringResource(R.string.edit_field_name)) },
                singleLine = true,
                isError = row.nameProblem != null,
                supportingText = { row.nameProblem?.let { Text(stringResource(it.messageRes())) } },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().testTag("field_name_${row.id}"),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldKind.entries.forEach { kind ->
                    val moneyTaken = kind == FieldKind.MONEY && hasMoney && row.kind != FieldKind.MONEY
                    FilterChip(
                        selected = row.kind == kind,
                        onClick = { callbacks.onFieldKind(row.id, kind) },
                        enabled = !moneyTaken,
                        label = { Text(stringResource(kind.labelRes())) },
                        modifier = Modifier.testTag("field_kind_${row.id}_${kind.wireName}"),
                    )
                }
            }
            if (row.kind == FieldKind.MONEY) {
                Text(
                    stringResource(R.string.edit_field_money_note, currency),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedTextField(
                value = row.value,
                onValueChange = { callbacks.onFieldValue(row.id, it) },
                label = { Text(stringResource(R.string.edit_field_value)) },
                singleLine = row.kind != FieldKind.TEXT,
                isError = row.valueInvalid,
                supportingText = { if (row.valueInvalid) Text(stringResource(R.string.edit_field_error_value)) },
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = if (row.kind == FieldKind.TEXT) KeyboardType.Text else KeyboardType.Decimal,
                    ),
                modifier = Modifier.fillMaxWidth().testTag("field_value_${row.id}"),
            )
            Row {
                IconButton(
                    onClick = { callbacks.onMoveField(row.id, -1) },
                    enabled = row.canMoveUp,
                    modifier = Modifier.testTag("field_up_${row.id}"),
                ) {
                    Icon(painterResource(R.drawable.ic_ui_arrow_up), stringResource(R.string.edit_field_up, label))
                }
                IconButton(
                    onClick = { callbacks.onMoveField(row.id, 1) },
                    enabled = row.canMoveDown,
                    modifier = Modifier.testTag("field_down_${row.id}"),
                ) {
                    Icon(painterResource(R.drawable.ic_ui_arrow_down), stringResource(R.string.edit_field_down, label))
                }
                IconButton(
                    onClick = { callbacks.onRemoveField(row.id) },
                    modifier = Modifier.testTag("field_delete_${row.id}"),
                ) {
                    Icon(painterResource(R.drawable.ic_ui_delete), stringResource(R.string.edit_field_delete, label))
                }
            }
        }
    }
}

private fun FieldKind.labelRes(): Int =
    when (this) {
        FieldKind.MONEY -> R.string.edit_field_kind_money
        FieldKind.NUMBER -> R.string.edit_field_kind_number
        FieldKind.TEXT -> R.string.edit_field_kind_text
    }

private fun FieldProblem.messageRes(): Int =
    when (this) {
        FieldProblem.NAME_LENGTH -> R.string.edit_field_error_name_too_long

        FieldProblem.NAME_TAKEN -> R.string.edit_field_error_name_taken

        FieldProblem.NAME_BLANK, FieldProblem.NAME_CONTROL -> R.string.edit_field_error_name_empty

        FieldProblem.TOO_MANY, FieldProblem.BAD_ID, FieldProblem.DUPLICATE_ID, FieldProblem.SECOND_MONEY,
        FieldProblem.VALUE_INVALID,
        -> R.string.edit_field_error_name_empty
    }

/** A chip being changed: the group it is in, its index and what it is now. */
private data class ChipTarget(
    val path: GroupPath,
    val index: Int,
    val item: FormulaItem,
)

/** Dialog state for adding a fixed number to the group at [path]. */
private data class NumberTarget(
    val path: GroupPath,
)

/** The "Cost per tap" section: a row of chips, tinted bracket boxes, a live line and the reason it cannot be saved. */
@Composable
fun CostSection(
    state: TrackerEditState,
    callbacks: CostEditCallbacks,
) {
    var chip by remember { mutableStateOf<ChipTarget?>(null) }
    var number by remember { mutableStateOf<NumberTarget?>(null) }
    val locale = locale()
    val numericFields = state.costFields.filter { it.kind.numeric && it.name.isNotBlank() }
    Column(Modifier.fillMaxWidth().testTag("cost_section"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.edit_cost_header), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.edit_cost_hint), style = MaterialTheme.typography.bodySmall)
        GroupView(
            group = state.formula,
            path = emptyList(),
            fields = state.costFields,
            numericFields = numericFields,
            callbacks = callbacks,
            onChip = { chip = it },
            onNumber = { number = it },
        )
        if (state.formula.items.isEmpty()) {
            Text(stringResource(R.string.edit_cost_empty), style = MaterialTheme.typography.bodySmall)
        } else {
            LiveLineText(state, locale)
            TextButton(onClick = callbacks.onClearFormula, modifier = Modifier.testTag("clear_formula")) {
                Text(stringResource(R.string.edit_cost_clear))
            }
        }
        state.costProblem?.let { problem ->
            Text(
                problem.message(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("cost_problem"),
            )
        }
    }
    chip?.let { target ->
        ChipDialog(
            target = target,
            numericFields = numericFields,
            onReplace = { item ->
                callbacks.onReplaceChip(target.path, target.index, item)
                chip = null
            },
            onRemove = {
                callbacks.onRemoveChip(target.path, target.index)
                chip = null
            },
            onDismiss = { chip = null },
        )
    }
    number?.let { target ->
        NumberDialog(
            initial = "",
            onOk = {
                callbacks.onAddOperand(target.path, FormulaItem.Const(it))
                number = null
            },
            onDismiss = { number = null },
        )
    }
}

@Composable
private fun LiveLineText(
    state: TrackerEditState,
    locale: Locale,
) {
    val live = FormulaText.live(state.formula, state.costFields, state.currency, locale)
    val text =
        if (live.result != null) {
            stringResource(R.string.edit_cost_live, live.expression, live.result, state.currency)
        } else {
            stringResource(R.string.edit_cost_live_incomplete, live.expression)
        }
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("cost_live"))
}

@Composable
private fun costProblemMessage(problem: CostProblem): String =
    when (problem) {
        CostProblem.Incomplete -> {
            stringResource(R.string.edit_cost_problem_incomplete)
        }

        is CostProblem.Failed -> {
            val chip = problem.chip
            when (problem.reason) {
                CostFailure.DIVISION_BY_ZERO -> {
                    if (chip != null) {
                        stringResource(R.string.edit_cost_problem_div_zero_at, chip)
                    } else {
                        stringResource(R.string.edit_cost_problem_div_zero)
                    }
                }

                CostFailure.NEGATIVE -> {
                    stringResource(R.string.edit_cost_problem_negative)
                }

                CostFailure.OVER_CAP -> {
                    stringResource(R.string.edit_cost_problem_over_cap)
                }

                CostFailure.MISSING_FIELD -> {
                    stringResource(R.string.edit_cost_problem_missing_at)
                }

                CostFailure.EMPTY_VALUE -> {
                    if (chip != null) {
                        stringResource(R.string.edit_cost_problem_empty_at, chip)
                    } else {
                        stringResource(R.string.edit_cost_problem_invalid)
                    }
                }

                CostFailure.INVALID -> {
                    stringResource(R.string.edit_cost_problem_invalid)
                }
            }
        }
    }

@Composable
private fun CostProblem.message(): String = costProblemMessage(this)

private fun pathKey(path: GroupPath): String = if (path.isEmpty()) "root" else path.joinToString("-")

/** One row of chips (the outer row or the inside of a bracket) followed by what can be added next. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupView(
    group: FormulaGroup,
    path: GroupPath,
    fields: List<TrackerField>,
    numericFields: List<TrackerField>,
    callbacks: CostEditCallbacks,
    onChip: (ChipTarget) -> Unit,
    onNumber: (NumberTarget) -> Unit,
) {
    val key = pathKey(path)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth().testTag("group_$key"),
    ) {
        group.items.forEachIndexed { index, item ->
            val here = ChipTarget(path, index, item)
            when (item) {
                is FormulaItem.Bracket -> {
                    BracketBox(
                        modifier = Modifier.testTag("chip_${key}_$index"),
                        onRemove = { callbacks.onRemoveChip(path, index) },
                    ) {
                        GroupView(item.group, path + index, fields, numericFields, callbacks, onChip, onNumber)
                    }
                }

                else -> {
                    ItemChip(
                        item,
                        fields,
                        key,
                        index,
                        onClick = { onChip(here) },
                        onRemove = { callbacks.onRemoveChip(path, index) },
                    )
                }
            }
        }
        if (FormulaEditing.canAppendOperand(group)) {
            numericFields.forEach { f ->
                AddChip(
                    label = f.name,
                    tag = "add_field_${f.id}_$key",
                    description = stringResource(R.string.edit_cost_chip_field, f.name),
                ) { callbacks.onAddOperand(path, FormulaItem.FieldRef(f.id)) }
            }
            AddChip(stringResource(R.string.edit_cost_add_number), "add_const_$key") { onNumber(NumberTarget(path)) }
            if (FormulaEditing.canNestBracket(path)) {
                AddChip(
                    stringResource(R.string.edit_cost_add_bracket),
                    "add_bracket_$key",
                ) { callbacks.onAddBracket(path) }
            }
        }
        if (FormulaEditing.canAppendOperator(group)) {
            FormulaOp.entries.forEach { op ->
                AddChip(op.symbol, "add_op_${op.wireName}_$key", stringResource(op.labelRes())) {
                    callbacks.onAddOperator(path, op)
                }
            }
        }
    }
}

private fun FormulaOp.labelRes(): Int =
    when (this) {
        FormulaOp.ADD -> R.string.edit_cost_op_add
        FormulaOp.SUB -> R.string.edit_cost_op_sub
        FormulaOp.MUL -> R.string.edit_cost_op_mul
        FormulaOp.DIV -> R.string.edit_cost_op_div
    }

/** A tinted, outlined box for a bracket group; holding it removes the whole bracket. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BracketBox(
    modifier: Modifier,
    onRemove: () -> Unit,
    content: @Composable () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
        shape = MaterialTheme.shapes.small,
        modifier = modifier.combinedClickable(onClick = {}, onLongClick = onRemove),
    ) {
        Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("(", style = MaterialTheme.typography.titleMedium)
            Column(Modifier.weight(1f, fill = false)) { content() }
            Text(")", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** A chip that is part of the formula: tap to change it, hold to remove it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemChip(
    item: FormulaItem,
    fields: List<TrackerField>,
    key: String,
    index: Int,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val missing = item is FormulaItem.FieldRef && fields.none { it.id == item.fieldId && it.kind.numeric }
    val label =
        when (item) {
            is FormulaItem.FieldRef -> {
                if (missing) {
                    stringResource(R.string.edit_cost_missing_field)
                } else {
                    fields.first { it.id == item.fieldId }.name
                }
            }

            is FormulaItem.Const -> {
                item.value
            }

            is FormulaItem.Operator -> {
                item.op.symbol
            }

            is FormulaItem.Bracket -> {
                stringResource(R.string.edit_cost_add_bracket)
            }
        }
    val description =
        when (item) {
            is FormulaItem.Operator -> stringResource(item.op.labelRes())
            is FormulaItem.Const -> stringResource(R.string.edit_cost_chip_number, label)
            else -> stringResource(R.string.edit_cost_chip_field, label)
        }
    val container =
        when {
            missing -> MaterialTheme.colorScheme.errorContainer
            item is FormulaItem.Operator -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.surfaceVariant
        }
    Surface(
        color = container,
        shape = MaterialTheme.shapes.small,
        border = if (missing) BorderStroke(1.dp, MaterialTheme.colorScheme.error) else null,
        modifier =
            Modifier
                .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onRemove)
                .semantics { contentDescription = description }
                .testTag("chip_${key}_$index"),
    ) {
        Text(
            label,
            color = if (missing) MaterialTheme.colorScheme.onErrorContainer else Color.Unspecified,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** A chip that adds something to the row. */
@Composable
private fun AddChip(
    label: String,
    tag: String,
    description: String = label,
    onClick: () -> Unit,
) {
    Surface(
        color = Color.Transparent,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = description }.testTag(tag),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipDialog(
    target: ChipTarget,
    numericFields: List<TrackerField>,
    onReplace: (FormulaItem) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (val item = target.item) {
        is FormulaItem.Const -> {
            NumberDialog(initial = item.value, onOk = {
                onReplace(FormulaItem.Const(it))
            }, onDismiss = onDismiss, onRemove = onRemove)
        }

        is FormulaItem.Bracket -> {
            onDismiss()
        }

        else -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.edit_cost_chip_title)) },
                text = {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (item is FormulaItem.Operator) {
                            FormulaOp.entries.forEach { op ->
                                OutlinedButton(
                                    onClick = { onReplace(FormulaItem.Operator(op)) },
                                    modifier = Modifier.testTag("edit_op_${op.wireName}"),
                                ) { Text(op.symbol) }
                            }
                        } else {
                            numericFields.forEach { f ->
                                OutlinedButton(
                                    onClick = { onReplace(FormulaItem.FieldRef(f.id)) },
                                    modifier = Modifier.testTag("edit_field_${f.id}"),
                                ) { Text(f.name) }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = onRemove, modifier = Modifier.testTag("chip_remove")) {
                        Text(stringResource(R.string.edit_cost_chip_remove))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = onDismiss,
                    ) { Text(stringResource(R.string.edit_field_delete_cancel)) }
                },
            )
        }
    }
}

/** Asks for a fixed number; accepts `,` or `.` as the decimal separator. */
@Composable
private fun NumberDialog(
    initial: String,
    onOk: (String) -> Unit,
    onDismiss: () -> Unit,
    onRemove: (() -> Unit)? = null,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val value = Decimals.fromInput(text)
    val valid = Decimals.isValid(value)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_cost_number_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.edit_cost_number_label)) },
                singleLine = true,
                isError = text.isNotEmpty() && !valid,
                supportingText = {
                    if (text.isNotEmpty() &&
                        !valid
                    ) {
                        Text(stringResource(R.string.edit_cost_number_invalid))
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag("const_input"),
            )
        },
        confirmButton = {
            Button(onClick = { onOk(value) }, enabled = valid, modifier = Modifier.testTag("const_ok")) {
                Text(stringResource(R.string.edit_cost_number_ok))
            }
        },
        dismissButton = {
            Row {
                if (onRemove != null) {
                    TextButton(onClick = onRemove, modifier = Modifier.testTag("chip_remove")) {
                        Text(stringResource(R.string.edit_cost_chip_remove))
                    }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.edit_field_delete_cancel)) }
            }
        },
    )
}
