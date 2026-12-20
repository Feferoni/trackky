package se.trackky.cost

import java.math.BigInteger

/** Decimal strings of money and number values and of formula constants. No floats. */
object Decimals {
    /**
     * Valid means: digits, optionally one `.` with digits on both sides; at most 40 characters and at most 18
     * significant digits (the digits left after removing the point and leading zeros). Never negative.
     */
    fun isValid(s: String): Boolean {
        if (s.isEmpty() || s.length > CostLimits.MAX_DECIMAL_CHARS) return false
        val dot = s.indexOf('.')
        if (dot == 0 || dot == s.length - 1) return false
        if (!s.withIndex().all { (i, c) -> c in '0'..'9' || (c == '.' && i == dot) }) return false
        return s.replace(".", "").trimStart('0').length <= CostLimits.MAX_SIG_DIGITS
    }

    /** The exact value of a valid decimal, or null. */
    fun parse(s: String): Fraction? {
        if (!isValid(s)) return null
        val dot = s.indexOf('.')
        val scale = if (dot < 0) 0 else s.length - dot - 1
        return Fraction.of(BigInteger(s.replace(".", "")), BigInteger.TEN.pow(scale))
    }

    /** What the user typed turned into the stored form: trimmed, `,` read as the decimal separator. */
    fun fromInput(raw: String): String = raw.trim().replace(',', '.')
}
