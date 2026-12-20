package se.trackky.ui.trackers

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import se.trackky.cost.CostEvaluator
import se.trackky.cost.CostFailure
import se.trackky.cost.CostLimits
import se.trackky.cost.CostResult
import se.trackky.cost.CostRules
import se.trackky.cost.CostSetup
import se.trackky.cost.Currencies
import se.trackky.cost.Decimals
import se.trackky.cost.FieldKind
import se.trackky.cost.FieldProblem
import se.trackky.cost.FormulaEditing
import se.trackky.cost.FormulaGroup
import se.trackky.cost.FormulaItem
import se.trackky.cost.FormulaOp
import se.trackky.cost.GroupPath
import se.trackky.cost.TrackerField
import se.trackky.data.TrackerColors
import se.trackky.data.TrackerError
import se.trackky.data.TrackerResult
import se.trackky.data.TrackerRules
import se.trackky.data.TrackkyData
import se.trackky.icons.CropRect
import se.trackky.icons.IconImportError
import se.trackky.icons.IconImports
import se.trackky.icons.IconLoad
import se.trackky.icons.IconSave
import java.util.UUID

/** One field as the editor shows it; [value] is what the user typed (a `,` is fine as the decimal separator). */
data class FieldRow(
    val id: String,
    val name: String,
    val kind: FieldKind,
    val value: String,
    /** Shown once the field was touched or a save was tried. */
    val nameProblem: FieldProblem? = null,
    val valueInvalid: Boolean = false,
    val canMoveUp: Boolean = false,
    val canMoveDown: Boolean = false,
    /** The formula reads this field. */
    val usedByFormula: Boolean = false,
)

/** Why the cost formula cannot be saved. [chip] names the chip at fault, when there is one. */
sealed interface CostProblem {
    /** The row ends in an operator or holds an empty bracket. */
    data object Incomplete : CostProblem

    data class Failed(
        val reason: CostFailure,
        val chip: String?,
    ) : CostProblem
}

/** A field the user asked to delete that the cost formula reads: confirm first. */
data class PendingFieldDelete(
    val id: String,
    val name: String,
)

data class TrackerEditState(
    val loaded: Boolean = false,
    val isNew: Boolean = true,
    /** Editing a tracker id that does not exist (any more). */
    val notFound: Boolean = false,
    val name: String = "",
    val icon: String = DEFAULT_ICON,
    val color: Int = TrackerColors.palette.first(),
    /** Shown once the user has typed or tried to save, so an empty new form is not red. */
    val nameError: TrackerError? = null,
    /** The repository's refusal on save; it can disagree with [nameError] after a race. */
    val saveError: TrackerError? = null,
    val canSave: Boolean = false,
    val saved: Boolean = false,
    /** The editor can import an uploaded icon (an importer is available). */
    val canUpload: Boolean = false,
    /** The picked image waiting for the user to crop it; null when no crop is in progress. */
    val cropImage: Bitmap? = null,
    /** An upload is being decoded or stored. */
    val iconBusy: Boolean = false,
    /** Why the last picked image was refused; cleared by the next pick or [TrackerEditViewModel.dismissIconError]. */
    val iconError: IconImportError? = null,
    val fields: List<FieldRow> = emptyList(),
    val canAddField: Boolean = true,
    /** Only one field can be money; true when one exists already. */
    val hasMoneyField: Boolean = false,
    /** The formula draft; an empty group means no cost. */
    val formula: FormulaGroup = FormulaGroup(),
    /** The fields with their typed values read as decimals, for the live line. */
    val costFields: List<TrackerField> = emptyList(),
    val currency: String = Currencies.FALLBACK,
    /** Why the formula cannot be saved; null when it is empty or computable. */
    val costProblem: CostProblem? = null,
    val pendingFieldDelete: PendingFieldDelete? = null,
) {
    companion object {
        const val DEFAULT_ICON = "star"
    }
}

/** Create (trackerId null) or edit one tracker. Validation mirrors, but does not replace, the repository's. */
class TrackerEditViewModel(
    private val data: TrackkyData,
    private val trackerId: String?,
    private val icons: IconImports? = null,
    private val currency: StateFlow<String> = MutableStateFlow(Currencies.FALLBACK),
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {
    /** A field being edited; [value] is the raw text. */
    private data class FieldDraft(
        val id: String,
        val name: String,
        val kind: FieldKind,
        val value: String,
        val touched: Boolean = false,
    )

    private data class Form(
        val loaded: Boolean,
        val notFound: Boolean = false,
        val archived: Boolean = false,
        val name: String = "",
        val icon: String = TrackerEditState.DEFAULT_ICON,
        val color: Int = TrackerColors.palette.first(),
        val touched: Boolean = false,
        val saveError: TrackerError? = null,
        val saved: Boolean = false,
        val cropImage: Bitmap? = null,
        val iconBusy: Boolean = false,
        val iconError: IconImportError? = null,
        val fields: List<FieldDraft> = emptyList(),
        val formula: FormulaGroup = FormulaGroup(),
        val pendingFieldDelete: String? = null,
    )

    /** An uploaded icon stored by this editor session that no saved tracker uses yet; discarded if not kept. */
    private var pendingIcon: String? = null

    private val form = MutableStateFlow(Form(loaded = trackerId == null))

    val state: StateFlow<TrackerEditState> =
        combine(form, data.allTrackers(), currency) { f, live, currencyCode ->
            // A name is unique among all live trackers, archived ones included.
            val others = live.filter { it.id != trackerId }.map { it.name }
            val error = TrackerRules.nameError(f.name, others)
            val cost = CostView.of(f)
            TrackerEditState(
                loaded = f.loaded,
                isNew = trackerId == null,
                notFound = f.notFound,
                name = f.name,
                icon = f.icon,
                color = f.color,
                nameError = if (f.touched) error else null,
                saveError = f.saveError,
                canSave = f.loaded && !f.notFound && error == null && !f.saved && cost.saveable,
                saved = f.saved,
                canUpload = icons != null,
                cropImage = f.cropImage,
                iconBusy = f.iconBusy,
                iconError = f.iconError,
                fields = cost.rows,
                canAddField = f.fields.size < CostLimits.MAX_FIELDS,
                hasMoneyField = f.fields.any { it.kind == FieldKind.MONEY },
                formula = f.formula,
                costFields = cost.modelFields,
                currency = currencyCode,
                costProblem = cost.problem,
                pendingFieldDelete =
                    f.pendingFieldDelete?.let { id ->
                        f.fields.firstOrNull { it.id == id }?.let { PendingFieldDelete(it.id, it.name) }
                    },
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            TrackerEditState(
                loaded =
                    trackerId == null,
            ),
        )

    init {
        if (trackerId != null) {
            viewModelScope.launch {
                val tracker = data.tracker(trackerId)
                form.update {
                    if (tracker == null) {
                        it.copy(loaded = true, notFound = true)
                    } else {
                        it.copy(
                            loaded = true,
                            archived = tracker.archived,
                            name = tracker.name,
                            icon = tracker.icon,
                            color = tracker.color,
                            fields = tracker.fields.map { FieldDraft(it.id, it.name, it.kind, it.value) },
                            formula = tracker.costFormula ?: FormulaGroup(),
                        )
                    }
                }
            }
        }
    }

    fun setName(name: String) = form.update { it.copy(name = name, touched = true, saveError = null) }

    fun setIcon(icon: String) {
        if (icon != pendingIcon) discardPending()
        form.update { it.copy(icon = icon, saveError = null) }
    }

    /** The user picked [uri] in the system photo picker: decode it and open the crop step. */
    fun onImagePicked(uri: Uri) {
        val imports = icons ?: return
        form.update { it.copy(iconBusy = true, iconError = null) }
        viewModelScope.launch {
            val result = imports.load(uri)
            form.update {
                when (result) {
                    is IconLoad.Loaded -> it.copy(iconBusy = false, cropImage = result.image)
                    is IconLoad.Failed -> it.copy(iconBusy = false, iconError = result.error)
                }
            }
        }
    }

    /** The user confirmed the square [crop] of the picked image: store it and select it as the icon. */
    fun confirmCrop(crop: CropRect) {
        val imports = icons ?: return
        val image = form.value.cropImage ?: return
        form.update { it.copy(iconBusy = true) }
        viewModelScope.launch {
            when (val result = imports.save(image, crop)) {
                is IconSave.Saved -> {
                    discardPending()
                    pendingIcon = result.key
                    form.update {
                        it.copy(icon = result.key, cropImage = null, iconBusy = false, saveError = null)
                    }
                }

                is IconSave.Failed -> {
                    form.update { it.copy(cropImage = null, iconBusy = false, iconError = result.error) }
                }
            }
        }
    }

    fun cancelCrop() = form.update { it.copy(cropImage = null) }

    fun dismissIconError() = form.update { it.copy(iconError = null) }

    private fun discardPending() {
        pendingIcon?.let { icons?.discard(it) }
        pendingIcon = null
    }

    override fun onCleared() {
        // Leaving the editor without saving must not leave the new upload behind.
        if (!form.value.saved) discardPending()
    }

    fun setColor(color: Int) = form.update { it.copy(color = color, saveError = null) }

    // ---- fields (task 043)

    /** Adds a field at the end: money first when there is none yet, else a number. Does nothing at the limit. */
    fun addField(kind: FieldKind? = null) =
        form.update { f ->
            if (f.fields.size >= CostLimits.MAX_FIELDS) return@update f
            val wanted = kind ?: if (f.fields.none { it.kind == FieldKind.MONEY }) FieldKind.MONEY else FieldKind.NUMBER
            val allowed =
                if (wanted == FieldKind.MONEY &&
                    f.fields.any { it.kind == FieldKind.MONEY }
                ) {
                    FieldKind.NUMBER
                } else {
                    wanted
                }
            f.copy(fields = f.fields + FieldDraft(newId(), "", allowed, ""), saveError = null)
        }

    fun setFieldName(
        id: String,
        name: String,
    ) = updateField(id) { it.copy(name = name, touched = true) }

    /** A second money field is refused (only one field can be money). */
    fun setFieldKind(
        id: String,
        kind: FieldKind,
    ) = form.update { f ->
        if (kind == FieldKind.MONEY && f.fields.any { it.kind == FieldKind.MONEY && it.id != id }) return@update f
        f.copy(fields = f.fields.map { if (it.id == id) it.copy(kind = kind, touched = true) else it })
    }

    fun setFieldValue(
        id: String,
        value: String,
    ) = updateField(id) { it.copy(value = value, touched = true) }

    fun moveField(
        id: String,
        delta: Int,
    ) = form.update { f ->
        val from = f.fields.indexOfFirst { it.id == id }
        val to = from + delta
        if (from < 0 || to !in f.fields.indices) return@update f
        f.copy(fields = f.fields.toMutableList().also { it.add(to, it.removeAt(from)) })
    }

    /** Deletes a field; one the formula reads is only deleted after [confirmFieldDelete]. */
    fun removeField(id: String) =
        form.update { f ->
            if (f.fields.none { it.id == id }) return@update f
            if (FormulaEditing.references(f.formula, id)) f.copy(pendingFieldDelete = id) else f.dropField(id)
        }

    /** The formula keeps its chips for the deleted field; they show as "missing field" until replaced. */
    fun confirmFieldDelete() = form.update { f -> f.pendingFieldDelete?.let { f.dropField(it) } ?: f }

    fun cancelFieldDelete() = form.update { it.copy(pendingFieldDelete = null) }

    private fun Form.dropField(id: String) = copy(fields = fields.filterNot { it.id == id }, pendingFieldDelete = null)

    private fun updateField(
        id: String,
        change: (FieldDraft) -> FieldDraft,
    ) = form.update { f -> f.copy(fields = f.fields.map { if (it.id == id) change(it) else it }, saveError = null) }

    // ---- the cost formula (task 043)

    fun addOperand(
        path: GroupPath,
        operand: FormulaItem.Operand,
    ) = editFormula { FormulaEditing.append(it, path, operand) }

    fun addOperator(
        path: GroupPath,
        op: FormulaOp,
    ) = editFormula { FormulaEditing.append(it, path, FormulaItem.Operator(op)) }

    /** Adds an empty bracket; the user taps into it to fill it. */
    fun addBracket(path: GroupPath) =
        editFormula { FormulaEditing.append(it, path, FormulaItem.Bracket(FormulaGroup())) }

    fun replaceChip(
        path: GroupPath,
        index: Int,
        item: FormulaItem,
    ) = editFormula { FormulaEditing.replace(it, path, index, item) }

    fun removeChip(
        path: GroupPath,
        index: Int,
    ) = editFormula { FormulaEditing.remove(it, path, index) }

    fun clearFormula() = editFormula { FormulaGroup() }

    private fun editFormula(change: (FormulaGroup) -> FormulaGroup) =
        form.update { f -> f.copy(formula = change(f.formula), saveError = null) }

    /** What the fields and the formula amount to: rows for the screen, the model fields, and whether saving is fine. */
    private class CostView(
        val rows: List<FieldRow>,
        val modelFields: List<TrackerField>,
        val problem: CostProblem?,
        val saveable: Boolean,
    ) {
        companion object {
            fun of(f: Form): CostView {
                val model =
                    f.fields.map {
                        val value = if (it.kind == FieldKind.TEXT) it.value else Decimals.fromInput(it.value)
                        TrackerField(it.id, it.name.trim(), it.kind, value)
                    }
                val issues = CostRules.fieldIssues(model).groupBy { it.index }
                val rows =
                    f.fields.mapIndexed { i, d ->
                        val problems = issues[i].orEmpty().map { it.problem }
                        FieldRow(
                            id = d.id,
                            name = d.name,
                            kind = d.kind,
                            value = d.value,
                            nameProblem =
                                problems
                                    .firstOrNull { it != FieldProblem.VALUE_INVALID && it != FieldProblem.SECOND_MONEY }
                                    .takeIf { d.touched },
                            valueInvalid = FieldProblem.VALUE_INVALID in problems,
                            canMoveUp = i > 0,
                            canMoveDown = i < f.fields.lastIndex,
                            usedByFormula = FormulaEditing.references(f.formula, d.id),
                        )
                    }
                val problem = formulaProblem(f.formula, model)
                val saveable = issues.isEmpty() && problem == null
                return CostView(rows, model, problem, saveable)
            }

            private fun formulaProblem(
                formula: FormulaGroup,
                fields: List<TrackerField>,
            ): CostProblem? {
                if (formula.items.isEmpty()) return null
                if (!FormulaEditing.isComplete(formula)) return CostProblem.Incomplete
                return when (val r = CostEvaluator.evaluate(formula, fields)) {
                    is CostResult.Ok -> null
                    is CostResult.Failed -> CostProblem.Failed(r.reason, chipLabel(formula, fields, r.path))
                }
            }

            private fun chipLabel(
                formula: FormulaGroup,
                fields: List<TrackerField>,
                path: List<Int>,
            ): String? =
                when (val item = FormulaEditing.itemAt(formula, path)) {
                    is FormulaItem.FieldRef -> {
                        fields.firstOrNull { it.id == item.fieldId }?.name?.takeIf {
                            it
                                .isNotBlank()
                        }
                    }

                    is FormulaItem.Const -> {
                        item.value
                    }

                    is FormulaItem.Bracket -> {
                        "( )"
                    }

                    else -> {
                        null
                    }
                }
        }
    }

    fun save() {
        val f = form.value
        if (!state.value.canSave) {
            form.update { f -> f.copy(touched = true, fields = f.fields.map { it.copy(touched = true) }) }
            return
        }
        val cost = CostSetup(CostView.of(f).modelFields, f.formula.takeIf { it.items.isNotEmpty() })
        viewModelScope.launch {
            val result =
                if (trackerId == null) {
                    data.createTracker(f.name, f.icon, f.color, cost)
                } else {
                    data.updateTracker(trackerId, f.name, f.icon, f.color, cost)
                }
            form.update {
                when (result) {
                    is TrackerResult.Saved -> {
                        pendingIcon = null
                        it.copy(saved = true, saveError = null)
                    }

                    is TrackerResult.Invalid -> {
                        it.copy(saveError = result.error, touched = true)
                    }
                }
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(
            data: TrackkyData,
            trackerId: String?,
            icons: IconImports? = null,
            currency: StateFlow<String> = MutableStateFlow(Currencies.FALLBACK),
        ) = viewModelFactory { initializer { TrackerEditViewModel(data, trackerId, icons, currency) } }
    }
}
