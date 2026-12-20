package se.trackky.cost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class CostEvaluatorTest {
    private val price = field(U1, "Price per box", FieldKind.MONEY, "46")
    private val pouches = field(U2, "Pouches per box", FieldKind.NUMBER, "20")
    private val spoiled = field(U3, "Spoiled per box", FieldKind.NUMBER, "2")
    private val deposit = field(U4, "Deposit", FieldKind.NUMBER, "2")
    private val cans = field(U5, "Cans per pack", FieldKind.NUMBER, "20")
    private val note = field(U6, "Note", FieldKind.TEXT, "x")
    private val fields = listOf(price, pouches, spoiled, deposit, cans, note)

    private fun eval(formula: FormulaGroup) = CostEvaluator.evaluate(formula, fields)

    private fun micros(formula: FormulaGroup): Long = (eval(formula) as CostResult.Ok).micros

    private fun fails(
        formula: FormulaGroup,
        reason: CostFailure,
    ) = assertEquals(reason, (eval(formula) as CostResult.Failed).reason)

    private val add = op(FormulaOp.ADD)
    private val sub = op(FormulaOp.SUB)
    private val mul = op(FormulaOp.MUL)
    private val div = op(FormulaOp.DIV)

    @Test
    fun priceOverPouches_is2point30() = assertEquals(2_300_000, micros(group(ref(U1), div, ref(U2))))

    @Test
    fun theMoneyFieldAlone() = assertEquals(46_000_000, micros(group(ref(U1))))

    @Test
    fun tenOverThree_isRoundedOnceAtTheEnd() = assertEquals(3_333_333, micros(group(const("10"), div, const("3"))))

    @Test
    fun roundingIsHalfEven() {
        assertEquals(0, micros(group(const("1"), div, const("2000000")))) // 0.5 micro -> 0
        assertEquals(2, micros(group(const("3"), div, const("2000000")))) // 1.5 micro -> 2
        assertEquals(2, micros(group(const("5"), div, const("2000000")))) // 2.5 micro -> 2
        assertEquals(4, micros(group(const("7"), div, const("2000000")))) // 3.5 micro -> 4
    }

    @Test
    fun precedence_multiplicationBeforeAddition() =
        assertEquals(14_000_000, micros(group(const("2"), add, const("3"), mul, const("4"))))

    @Test
    fun brackets_changeTheOrder() {
        assertEquals(20_000_000, micros(group(bracket(const("2"), add, const("3")), mul, const("4"))))
        assertEquals(2_400_000, micros(group(bracket(ref(U1), add, ref(U4)), div, ref(U5))))
        assertEquals(2_555_556, micros(group(ref(U1), div, bracket(ref(U2), sub, ref(U3)))))
    }

    @Test
    fun bracketsThreeDeep() {
        val f =
            group(
                bracket(bracket(bracket(const("1"), add, const("2")), mul, const("3")), add, const("1")),
                mul,
                const("2"),
            )
        assertEquals(20_000_000, micros(f))
    }

    @Test
    fun aConstantAlone() = assertEquals(2_300_000, micros(group(const("2.30"))))

    @Test
    fun equalPrecedence_isLeftToRight() {
        assertEquals(3_000_000, micros(group(const("8"), sub, const("3"), sub, const("2"))))
        assertEquals(1_000_000, micros(group(const("8"), div, const("4"), div, const("2"))))
    }

    @Test
    fun aResultAtTheCap_isAccepted_andOneMicroOverIsNot() {
        assertEquals(1_000_000_000_000, micros(group(const("1000000"))))
        fails(group(const("1000000.000001")), CostFailure.OVER_CAP)
    }

    @Test
    fun divisionByZero_isRefused_alsoThroughABracket() {
        val r = eval(group(const("1"), div, bracket(const("2"), sub, const("2")))) as CostResult.Failed
        assertEquals(CostFailure.DIVISION_BY_ZERO, r.reason)
        assertEquals(listOf(2), r.path) // the bracket chip is the one at fault
        fails(group(const("1"), div, const("0")), CostFailure.DIVISION_BY_ZERO)
    }

    @Test
    fun negativeResult_isRefused_butANegativeMiddleStepIsFine() {
        fails(group(const("2"), sub, const("3")), CostFailure.NEGATIVE)
        assertEquals(1_000_000, micros(group(const("2"), sub, const("3"), add, const("2"))))
    }

    @Test
    fun aMissingFieldAndAnEmptyValue_andATextField_areRefused() {
        val missing = eval(group(const("1"), add, ref("nope"))) as CostResult.Failed
        assertEquals(CostFailure.MISSING_FIELD, missing.reason)
        assertEquals(listOf(2), missing.path)
        fails(group(ref(U6)), CostFailure.MISSING_FIELD)
        val cleared = fields.map { if (it.id == U1) it.copy(value = "") else it }
        assertEquals(
            CostFailure.EMPTY_VALUE,
            (CostEvaluator.evaluate(group(ref(U1)), cleared) as CostResult.Failed).reason,
        )
    }

    @Test
    fun malformedFormulas_areRefused() {
        fails(group(bracket(), add, const("1")), CostFailure.INVALID) // empty bracket
        fails(group(const("1"), add, add, const("1"), add), CostFailure.INVALID) // two operators in a row
        fails(FormulaGroup(), CostFailure.INVALID)
        fails(group(const("1"), add), CostFailure.INVALID)
        var deep: FormulaItem = const("1")
        repeat(5) { deep = bracket(deep, add, const("1")) } // depth 5
        fails(group(deep), CostFailure.INVALID)
        val twentyOne = group(*(List(20) { listOf(const("1"), add) }.flatten() + const("1")).toTypedArray())
        fails(twentyOne, CostFailure.INVALID)
        val twenty = group(*(List(19) { listOf(const("1"), add) }.flatten() + const("1")).toTypedArray())
        assertEquals(20_000_000, micros(twenty))
    }

    @Test
    fun theSamePriceTwoWays_neverDiffersByARoundingStep() {
        // (a / b) * b is exactly a, because nothing is rounded until the end.
        assertEquals(10_000_000, micros(group(bracket(const("10"), div, const("3")), mul, const("3"))))
    }

    @Test
    fun fraction_isExactAndNormalised() {
        val third = Fraction.of(BigInteger.ONE, BigInteger.valueOf(3))
        assertEquals(Fraction.of(BigInteger.ONE), third + third + third)
        assertEquals(
            Fraction.of(BigInteger.valueOf(-1), BigInteger.valueOf(2)),
            Fraction.of(BigInteger.ONE, BigInteger.valueOf(-2)),
        )
        assertTrue(third < Fraction.of(BigInteger.valueOf(1), BigInteger.valueOf(2)))
        assertEquals(Fraction.ZERO, Fraction.of(BigInteger.ZERO, BigInteger.TEN))
    }

    @Test
    fun decimals_acceptDotAndCommaFromInput_butStoreOnlyDots() {
        assertEquals("2.30", Decimals.fromInput("2,30"))
        assertEquals("2.30", Decimals.fromInput(" 2.30 "))
        assertEquals(Decimals.parse("2.30"), Decimals.parse(Decimals.fromInput("2,30")))
        assertTrue(Decimals.isValid("2.30"))
        assertFalse(Decimals.isValid("2,30")) // the stored form has no comma
        assertNull(Decimals.parse("1e3"))
        assertNull(Decimals.parse("-1"))
    }

    private companion object {
        const val U1 = "f0000001-0000-4000-8000-000000000001"
        const val U2 = "f0000001-0000-4000-8000-000000000002"
        const val U3 = "f0000001-0000-4000-8000-000000000003"
        const val U4 = "f0000001-0000-4000-8000-000000000004"
        const val U5 = "f0000001-0000-4000-8000-000000000005"
        const val U6 = "f0000001-0000-4000-8000-000000000006"
    }
}
