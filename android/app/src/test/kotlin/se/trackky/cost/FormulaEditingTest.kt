package se.trackky.cost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormulaEditingTest {
    private val add = op(FormulaOp.ADD)
    private val mul = op(FormulaOp.MUL)

    @Test
    fun onlyWhatFitsNextCanBeAdded() {
        var f = FormulaGroup()
        assertTrue(FormulaEditing.canAppendOperand(f))
        assertFalse(FormulaEditing.canAppendOperator(f))
        f = FormulaEditing.append(f, emptyList(), add) // an operator first does not fit
        assertEquals(FormulaGroup(), f)
        f = FormulaEditing.append(f, emptyList(), const("1"))
        assertFalse(FormulaEditing.canAppendOperand(f))
        assertEquals(f, FormulaEditing.append(f, emptyList(), const("2"))) // two operands in a row: refused
        f = FormulaEditing.append(f, emptyList(), add)
        assertTrue(FormulaEditing.canAppendOperand(f))
        assertFalse(FormulaEditing.isComplete(f)) // ends in an operator
        assertTrue(FormulaEditing.isComplete(FormulaEditing.append(f, emptyList(), const("2"))))
    }

    @Test
    fun bracketsNestUpToFourDeep_andCanBeFilled() {
        var f = FormulaGroup()
        var path = emptyList<Int>()
        repeat(CostLimits.MAX_DEPTH) {
            f = FormulaEditing.append(f, path, FormulaItem.Bracket(FormulaGroup()))
            path = path + 0
        }
        val tooDeep = FormulaEditing.append(f, path, FormulaItem.Bracket(FormulaGroup()))
        assertEquals(f, tooDeep)
        f = FormulaEditing.append(f, path, const("5"))
        assertEquals(CostLimits.MAX_DEPTH, f.depth())
        assertTrue(FormulaEditing.isComplete(f))
        assertEquals(const("5"), FormulaEditing.itemAt(f, path + 0))
    }

    @Test
    fun theOperandLimitIsEnforced() {
        var f = FormulaGroup()
        repeat(CostLimits.MAX_OPERANDS) {
            if (it > 0) f = FormulaEditing.append(f, emptyList(), add)
            f = FormulaEditing.append(f, emptyList(), const("1"))
        }
        assertEquals(CostLimits.MAX_OPERANDS, f.operandCount())
        val more = FormulaEditing.append(FormulaEditing.append(f, emptyList(), add), emptyList(), const("1"))
        assertEquals(CostLimits.MAX_OPERANDS, more.operandCount())
    }

    @Test
    fun addingAndRemovingABracket_keepsTheRest() {
        val before = group(const("1"), add, const("2"))
        val withBracket =
            FormulaEditing.append(
                FormulaEditing.append(before, emptyList(), mul),
                emptyList(),
                FormulaItem.Bracket(FormulaGroup()),
            )
        assertEquals(5, withBracket.items.size)
        val filled = FormulaEditing.append(withBracket, listOf(4), const("3"))
        assertEquals(group(const("1"), add, const("2"), mul, bracket(const("3"))), filled)
        // Removing the bracket takes its operator with it and leaves the first part exactly as it was.
        assertEquals(before, FormulaEditing.remove(filled, emptyList(), 4))
    }

    @Test
    fun removingAChip_keepsTheRowAlternating() {
        val f = group(const("1"), add, const("2"), mul, const("3"))
        assertEquals(group(const("1"), mul, const("3")), FormulaEditing.remove(f, emptyList(), 2)) // the middle operand
        assertEquals(group(const("2"), mul, const("3")), FormulaEditing.remove(f, emptyList(), 0)) // the first operand
        assertEquals(group(const("1"), add, const("2")), FormulaEditing.remove(f, emptyList(), 4)) // the last operand
        assertEquals(group(const("1"), mul, const("3")), FormulaEditing.remove(f, emptyList(), 1))
        val nested = group(bracket(const("1"), add, const("2")))
        assertEquals(group(bracket(const("1"))), FormulaEditing.remove(nested, listOf(0), 2))
        assertEquals(FormulaGroup(), FormulaEditing.remove(group(const("1")), emptyList(), 0))
    }

    @Test
    fun replace_changesAnOperandForAnOperand_andAnOperatorForAnOperator() {
        val f = group(const("1"), add, const("2"))
        assertEquals(group(ref("x"), add, const("2")), FormulaEditing.replace(f, emptyList(), 0, ref("x")))
        assertEquals(group(const("1"), mul, const("2")), FormulaEditing.replace(f, emptyList(), 1, mul))
        assertEquals(f, FormulaEditing.replace(f, emptyList(), 1, const("9")))
    }

    @Test
    fun references_findsFieldsInsideBrackets() {
        val f = group(bracket(ref("a"), add, const("1")), mul, const("2"))
        assertTrue(FormulaEditing.references(f, "a"))
        assertFalse(FormulaEditing.references(f, "b"))
    }
}
