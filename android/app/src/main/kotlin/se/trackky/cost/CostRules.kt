package se.trackky.cost

import java.util.Locale

/** Why a field list was refused. [index] is the field's position. */
enum class FieldProblem {
    TOO_MANY,
    BAD_ID,
    DUPLICATE_ID,
    NAME_LENGTH,
    NAME_BLANK,
    NAME_CONTROL,
    NAME_TAKEN,
    SECOND_MONEY,
    VALUE_INVALID,
}

data class FieldIssue(
    val index: Int,
    val problem: FieldProblem,
)

/** Validation of fields and the shape of formulas; the same rules as the server (`model/cost.go`). */
object CostRules {
    private val UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    /** What two field names are compared by: trimmed and lower-cased, like tracker names (task 040). */
    fun nameKey(raw: String): String = raw.trim().lowercase(Locale.ROOT)

    private fun hasControl(s: String) = s.any { Character.isISOControl(it) }

    fun fieldIssues(fields: List<TrackerField>): List<FieldIssue> {
        if (fields.size > CostLimits.MAX_FIELDS) return listOf(FieldIssue(-1, FieldProblem.TOO_MANY))
        val issues = mutableListOf<FieldIssue>()
        val ids = mutableSetOf<String>()
        val names = mutableSetOf<String>()
        var money = 0
        fields.forEachIndexed { i, f ->
            fun add(p: FieldProblem) = issues.add(FieldIssue(i, p))
            when {
                !UUID.matches(f.id) -> add(FieldProblem.BAD_ID)
                f.id in ids -> add(FieldProblem.DUPLICATE_ID)
            }
            ids += f.id
            val len = f.name.codePointCount(0, f.name.length)
            when {
                len < 1 || len > CostLimits.MAX_FIELD_NAME -> add(FieldProblem.NAME_LENGTH)
                hasControl(f.name) -> add(FieldProblem.NAME_CONTROL)
                f.name.isBlank() -> add(FieldProblem.NAME_BLANK)
                nameKey(f.name) in names -> add(FieldProblem.NAME_TAKEN)
            }
            names += nameKey(f.name)
            when (f.kind) {
                FieldKind.MONEY, FieldKind.NUMBER -> {
                    if (f.kind == FieldKind.MONEY && ++money == 2) add(FieldProblem.SECOND_MONEY)
                    if (f.value.isNotEmpty() && !Decimals.isValid(f.value)) add(FieldProblem.VALUE_INVALID)
                }

                FieldKind.TEXT -> {
                    val n = f.value.codePointCount(0, f.value.length)
                    if (n > CostLimits.MAX_TEXT || hasControl(f.value)) add(FieldProblem.VALUE_INVALID)
                }
            }
        }
        return issues
    }

    /**
     * Shape problems of a saved formula: alternation, brackets, depth, operand count, constants and field
     * references (a `FieldRef` must name a money or number field in [fields]). Empty when the shape is valid.
     * Whether it can be computed with the current values is [CostEvaluator]'s job.
     */
    fun shapeProblems(
        group: FormulaGroup,
        fields: List<TrackerField>,
    ): List<List<Int>> {
        val numeric = fields.filter { it.kind.numeric }.map { it.id }.toSet()
        val problems = mutableListOf<List<Int>>()

        fun walk(
            g: FormulaGroup,
            path: List<Int>,
            depth: Int,
        ) {
            if (depth > CostLimits.MAX_DEPTH || g.items.isEmpty() || g.items.size % 2 == 0) {
                problems.add(path)
                return
            }
            g.items.forEachIndexed { i, item ->
                val here = path + i
                val shouldBeOp = i % 2 == 1
                if (shouldBeOp != (item is FormulaItem.Operator)) {
                    problems.add(here)
                    return@forEachIndexed
                }
                when (item) {
                    is FormulaItem.Operator -> {}

                    is FormulaItem.FieldRef -> {
                        if (item.fieldId !in numeric) problems.add(here)
                    }

                    is FormulaItem.Const -> {
                        if (!Decimals.isValid(item.value)) problems.add(here)
                    }

                    is FormulaItem.Bracket -> {
                        walk(item.group, here, depth + 1)
                    }
                }
            }
        }
        walk(group, emptyList(), 0)
        if (group.operandCount() > CostLimits.MAX_OPERANDS) problems.add(emptyList())
        return problems
    }

    fun isShapeValid(
        group: FormulaGroup,
        fields: List<TrackerField>,
    ): Boolean = shapeProblems(group, fields).isEmpty()
}
