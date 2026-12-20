package se.trackky.cost

import java.math.BigInteger

/**
 * Works out the cost per tap from a formula and the tracker's fields: exact fractions, usual precedence
 * (brackets, then × ÷, then + −, left to right within a level), one half-even rounding to micros at the end.
 * The Go server has the same evaluator; `contract/cost_cases.json` pins identical results.
 */
object CostEvaluator {
    private class Fail(
        val reason: CostFailure,
        val path: List<Int>,
    ) : Exception(null, null, false, false)

    fun evaluate(
        group: FormulaGroup,
        fields: List<TrackerField>,
    ): CostResult =
        try {
            val byId = fields.associateBy { it.id }
            val value = evalGroup(group, byId, emptyList(), 0)
            when {
                group.operandCount() > CostLimits.MAX_OPERANDS -> {
                    CostResult.Failed(CostFailure.INVALID)
                }

                value.signum < 0 -> {
                    CostResult.Failed(CostFailure.NEGATIVE)
                }

                else -> {
                    val micros = value.toMicrosHalfEven()
                    if (micros > BigInteger.valueOf(CostLimits.MAX_COST_MICROS)) {
                        CostResult.Failed(CostFailure.OVER_CAP)
                    } else {
                        CostResult.Ok(micros.toLong())
                    }
                }
            }
        } catch (e: Fail) {
            CostResult.Failed(e.reason, e.path)
        }

    private fun evalGroup(
        g: FormulaGroup,
        byId: Map<String, TrackerField>,
        path: List<Int>,
        depth: Int,
    ): Fraction {
        if (depth > CostLimits.MAX_DEPTH || g.items.isEmpty() || g.items.size % 2 == 0) {
            throw Fail(CostFailure.INVALID, path)
        }
        val values = mutableListOf<Fraction>()
        val ops = mutableListOf<FormulaOp>()
        g.items.forEachIndexed { i, item ->
            if (i % 2 == 1) {
                ops += (item as? FormulaItem.Operator)?.op ?: throw Fail(CostFailure.INVALID, path + i)
            } else {
                values += evalOperand(item, byId, path + i, depth)
            }
        }
        val terms = mutableListOf(values[0])
        val termOps = mutableListOf<FormulaOp>()
        ops.forEachIndexed { i, op ->
            val rhs = values[i + 1]
            when (op) {
                FormulaOp.MUL -> {
                    terms[terms.lastIndex] = terms.last() * rhs
                }

                FormulaOp.DIV -> {
                    if (rhs.signum == 0) throw Fail(CostFailure.DIVISION_BY_ZERO, path + (2 * i + 2))
                    terms[terms.lastIndex] = terms.last() / rhs
                }

                FormulaOp.ADD, FormulaOp.SUB -> {
                    termOps += op
                    terms += rhs
                }
            }
        }
        var acc = terms[0]
        termOps.forEachIndexed { i, op -> acc = if (op == FormulaOp.ADD) acc + terms[i + 1] else acc - terms[i + 1] }
        return acc
    }

    private fun evalOperand(
        item: FormulaItem,
        byId: Map<String, TrackerField>,
        path: List<Int>,
        depth: Int,
    ): Fraction =
        when (item) {
            is FormulaItem.FieldRef -> {
                val field = byId[item.fieldId]
                when {
                    field == null || !field.kind.numeric -> throw Fail(CostFailure.MISSING_FIELD, path)
                    field.value.isEmpty() -> throw Fail(CostFailure.EMPTY_VALUE, path)
                    else -> Decimals.parse(field.value) ?: throw Fail(CostFailure.INVALID, path)
                }
            }

            is FormulaItem.Const -> {
                Decimals.parse(item.value) ?: throw Fail(CostFailure.INVALID, path)
            }

            is FormulaItem.Bracket -> {
                evalGroup(item.group, byId, path, depth + 1)
            }

            is FormulaItem.Operator -> {
                throw Fail(CostFailure.INVALID, path)
            }
        }
}
