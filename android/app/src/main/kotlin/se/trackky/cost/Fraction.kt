package se.trackky.cost

import java.math.BigInteger

/**
 * An exact fraction of two [BigInteger]s, always in lowest terms with a positive denominator. Money maths
 * never touches a float: every operation here is exact, and [toMicrosHalfEven] rounds once, at the end.
 */
class Fraction private constructor(
    val num: BigInteger,
    val den: BigInteger,
) : Comparable<Fraction> {
    val signum: Int get() = num.signum()

    operator fun plus(o: Fraction): Fraction = of(num * o.den + o.num * den, den * o.den)

    operator fun minus(o: Fraction): Fraction = of(num * o.den - o.num * den, den * o.den)

    operator fun times(o: Fraction): Fraction = of(num * o.num, den * o.den)

    /** Throws [ArithmeticException] when [o] is zero. */
    operator fun div(o: Fraction): Fraction {
        if (o.signum == 0) throw ArithmeticException("division by zero")
        return of(num * o.den, den * o.num)
    }

    override fun compareTo(other: Fraction): Int = (num * other.den).compareTo(other.num * den)

    override fun equals(other: Any?): Boolean = other is Fraction && num == other.num && den == other.den

    override fun hashCode(): Int = 31 * num.hashCode() + den.hashCode()

    override fun toString(): String = "$num/$den"

    /**
     * This value in micros (1/1,000,000), rounded half to even. Only for a non-negative value, which is
     * the only kind a cost can have.
     */
    fun toMicrosHalfEven(): BigInteger {
        require(signum >= 0) { "negative" }
        val (q, rem) = (num * MICROS).divideAndRemainder(den)
        val c = (rem * TWO).compareTo(den)
        return if (c > 0 || (c == 0 && q.testBit(0))) q + BigInteger.ONE else q
    }

    companion object {
        private val MICROS = BigInteger.valueOf(1_000_000L)
        private val TWO = BigInteger.valueOf(2)

        val ZERO = Fraction(BigInteger.ZERO, BigInteger.ONE)

        fun of(
            num: BigInteger,
            den: BigInteger = BigInteger.ONE,
        ): Fraction {
            if (den.signum() == 0) throw ArithmeticException("zero denominator")
            if (num.signum() == 0) return ZERO
            val g = num.gcd(den)
            val sign = if (den.signum() < 0) BigInteger.ONE.negate() else BigInteger.ONE
            return Fraction(num / g * sign, den.abs() / g)
        }
    }
}
