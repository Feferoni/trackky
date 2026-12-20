package se.trackky.cost

/**
 * The edits the cost builder offers, as pure functions on a [FormulaGroup]. A group is addressed by a path of
 * item indexes through brackets ([GroupPath]); the empty path is the outer row. The builder only ever lets you
 * add what fits next (an operand first or after an operator, an operator after an operand), so a draft can be
 * incomplete (it ends in an operator or holds an empty bracket) but is always alternating.
 */
typealias GroupPath = List<Int>

object FormulaEditing {
    fun groupAt(
        root: FormulaGroup,
        path: GroupPath,
    ): FormulaGroup? =
        path.fold<Int, FormulaGroup?>(root) { g, i -> (g?.items?.getOrNull(i) as? FormulaItem.Bracket)?.group }

    /** An operand fits first in a group, or right after an operator. */
    fun canAppendOperand(group: FormulaGroup): Boolean =
        group.items.isEmpty() || group.items.last() is FormulaItem.Operator

    /** An operator fits right after an operand. */
    fun canAppendOperator(group: FormulaGroup): Boolean =
        group.items.isNotEmpty() && group.items.last() is FormulaItem.Operand

    /** A bracket nested at [path] is allowed up to depth [CostLimits.MAX_DEPTH]. */
    fun canNestBracket(path: GroupPath): Boolean = path.size < CostLimits.MAX_DEPTH

    private fun update(
        group: FormulaGroup,
        path: GroupPath,
        change: (FormulaGroup) -> FormulaGroup,
    ): FormulaGroup {
        if (path.isEmpty()) return change(group)
        val i = path.first()
        val item = group.items.getOrNull(i) as? FormulaItem.Bracket ?: return group
        val inner = update(item.group, path.drop(1), change)
        return group.copy(items = group.items.toMutableList().also { it[i] = FormulaItem.Bracket(inner) })
    }

    /** Appends [item] to the group at [path] if it fits there and the operand limit is not reached; else returns [root] unchanged. */
    fun append(
        root: FormulaGroup,
        path: GroupPath,
        item: FormulaItem,
    ): FormulaGroup {
        val target = groupAt(root, path) ?: return root
        val fits =
            when (item) {
                is FormulaItem.Operand -> {
                    canAppendOperand(target) &&
                        root.operandCount() + operandsIn(item) <= CostLimits.MAX_OPERANDS
                }

                is FormulaItem.Operator -> {
                    canAppendOperator(target)
                }
            }
        val nestOk = item !is FormulaItem.Bracket || canNestBracket(path)
        if (!fits || !nestOk) return root
        return update(root, path) { it.copy(items = it.items + item) }
    }

    private fun operandsIn(item: FormulaItem): Int =
        when (item) {
            is FormulaItem.Bracket -> item.group.operandCount()
            is FormulaItem.Operand -> 1
            is FormulaItem.Operator -> 0
        }

    /** Replaces the chip at [index] of the group at [path] by one of the same kind (operand for operand, operator for operator). */
    fun replace(
        root: FormulaGroup,
        path: GroupPath,
        index: Int,
        item: FormulaItem,
    ): FormulaGroup {
        val current = groupAt(root, path)?.items?.getOrNull(index) ?: return root
        val sameKind = (current is FormulaItem.Operator) == (item is FormulaItem.Operator)
        if (!sameKind) return root
        return update(root, path) { g -> g.copy(items = g.items.toMutableList().also { it[index] = item }) }
    }

    /**
     * Removes the chip at [index] and keeps the row alternating: an operand takes the operator before it with
     * it (the one after it when it is first), an operator takes the operand after it. A removed bracket takes
     * everything inside it. The rest of the formula is unchanged.
     */
    fun remove(
        root: FormulaGroup,
        path: GroupPath,
        index: Int,
    ): FormulaGroup {
        val items = groupAt(root, path)?.items ?: return root
        val item = items.getOrNull(index) ?: return root
        val drop =
            when {
                item is FormulaItem.Operator -> setOf(index, index + 1)
                index > 0 -> setOf(index - 1, index)
                else -> setOf(index, index + 1)
            }
        return update(root, path) { g -> g.copy(items = g.items.filterIndexed { i, _ -> i !in drop }) }
    }

    /** True when every group is non-empty and alternates operand, operator, operand (brackets recursively). */
    fun isComplete(group: FormulaGroup): Boolean =
        group.items.isNotEmpty() &&
            group.items.size % 2 == 1 &&
            group.items.withIndex().all { (i, item) ->
                (i % 2 == 1) == (item is FormulaItem.Operator) &&
                    (item !is FormulaItem.Bracket || isComplete(item.group))
            }

    /** The chip at [path] (the last index is the chip, the rest are brackets), or null. */
    fun itemAt(
        root: FormulaGroup,
        path: List<Int>,
    ): FormulaItem? {
        if (path.isEmpty()) return null
        return groupAt(root, path.dropLast(1))?.items?.getOrNull(path.last())
    }

    /** Does the formula read the field [fieldId] anywhere (brackets included)? */
    fun references(
        group: FormulaGroup,
        fieldId: String,
    ): Boolean =
        group.items.any {
            when (it) {
                is FormulaItem.FieldRef -> it.fieldId == fieldId
                is FormulaItem.Bracket -> references(it.group, fieldId)
                else -> false
            }
        }
}
