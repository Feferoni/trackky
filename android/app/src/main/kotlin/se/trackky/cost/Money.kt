package se.trackky.cost

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** An ISO 4217 currency as the settings list shows it. */
data class CurrencyInfo(
    val code: String,
    val name: String,
)

/** Currencies from `java.util.Currency`, and which one is the default. */
object Currencies {
    /** Used when the phone locale has no currency (no country in it, say). */
    const val FALLBACK = "EUR"

    /** The currency of the phone's locale (SEK in Sweden), or [FALLBACK]. */
    fun defaultFor(locale: Locale): String =
        try {
            Currency.getInstance(locale)?.currencyCode ?: FALLBACK
        } catch (e: IllegalArgumentException) {
            FALLBACK
        }

    fun isKnown(code: String): Boolean = ValidCode.matches(code) && javaCurrency(code) != null

    /** The `java.util.Currency` for [code], or null when Java does not know it. */
    fun javaCurrency(code: String): Currency? =
        try {
            Currency.getInstance(code)
        } catch (e: IllegalArgumentException) {
            null
        }

    /** Every currency Java knows, by code, named in [locale]'s language. */
    fun all(locale: Locale): List<CurrencyInfo> =
        Currency
            .getAvailableCurrencies()
            .map { CurrencyInfo(it.currencyCode, it.getDisplayName(locale)) }
            .sortedBy { it.code }

    /** [all] filtered by [query] (matches the code or the name, ignoring case); blank returns everything. */
    fun search(
        query: String,
        locale: Locale,
    ): List<CurrencyInfo> {
        val q = query.trim()
        if (q.isEmpty()) return all(locale)
        return all(locale).filter { it.code.contains(q, ignoreCase = true) || it.name.contains(q, ignoreCase = true) }
    }

    fun nameOf(
        code: String,
        locale: Locale,
    ): String = javaCurrency(code)?.getDisplayName(locale) ?: code

    private val ValidCode = Regex("[A-Z]{3}")
}

/** Money is shown with the locale's formatting and the currency's own digits (SEK 2, JPY 0, KWD 3). No floats. */
object MoneyFormat {
    /** The currency's own number of decimals (2 for SEK, 0 for JPY, 3 for KWD); 2 for a code Java does not know. */
    fun digits(code: String): Int = Currencies.javaCurrency(code)?.defaultFractionDigits?.takeIf { it >= 0 } ?: 2

    private fun amount(
        micros: Long,
        code: String,
    ): BigDecimal = BigDecimal.valueOf(micros, 6).setScale(digits(code), RoundingMode.HALF_EVEN)

    /** The number only, e.g. "2.30": the locale's separators and the currency's digits. */
    fun plain(
        micros: Long,
        code: String,
        locale: Locale,
    ): String =
        NumberFormat
            .getNumberInstance(locale)
            .apply {
                minimumFractionDigits = digits(code)
                maximumFractionDigits = digits(code)
            }.format(amount(micros, code))

    /** With the currency symbol in the locale's style, e.g. "2,30 kr"; always one no-break space between symbol and amount. */
    fun format(
        micros: Long,
        code: String,
        locale: Locale,
    ): String {
        val nf = NumberFormat.getCurrencyInstance(locale)
        nf.apply {
            Currencies.javaCurrency(code)?.let { currency = it }
            minimumFractionDigits = digits(code)
            maximumFractionDigits = digits(code)
        }
        (nf as? DecimalFormat)?.apply {
            if (positivePrefix.needsSpaceAfter()) positivePrefix += NBSP
            if (negativePrefix.needsSpaceAfter()) negativePrefix += NBSP
            if (positiveSuffix.needsSpaceBefore()) positiveSuffix = NBSP + positiveSuffix
            if (negativeSuffix.needsSpaceBefore()) negativeSuffix = NBSP + negativeSuffix
        }
        return nf.format(amount(micros, code))
    }

    private const val NBSP = "\u00A0"

    private fun String.needsSpaceAfter() = isNotEmpty() && !last().isWhitespace()

    private fun String.needsSpaceBefore() = isNotEmpty() && !first().isWhitespace()
}

/** A formula written out with the current values filled in, for the editor's live line. */
data class LiveLine(
    val expression: String,
    /** The computed cost as a plain number in the currency's digits, or null when it cannot be computed. */
    val result: String?,
    val failure: CostResult.Failed?,
)

object FormulaText {
    private fun localize(
        value: String,
        locale: Locale,
    ): String = value.replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)

    /** The formula with each field replaced by its value ("?" when missing or empty) and the brackets shown. */
    fun expression(
        group: FormulaGroup,
        fields: List<TrackerField>,
        locale: Locale,
    ): String {
        val byId = fields.associateBy { it.id }

        fun render(g: FormulaGroup): String =
            g.items.joinToString(" ") { item ->
                when (item) {
                    is FormulaItem.FieldRef -> {
                        byId[item.fieldId]
                            ?.takeIf { it.kind.numeric && it.value.isNotEmpty() }
                            ?.let { localize(it.value, locale) } ?: "?"
                    }

                    is FormulaItem.Const -> {
                        localize(item.value, locale)
                    }

                    is FormulaItem.Bracket -> {
                        "(" + render(item.group) + ")"
                    }

                    is FormulaItem.Operator -> {
                        item.op.symbol
                    }
                }
            }
        return render(group)
    }

    /** "(46 + 2) ÷ 20" and "2.40" (or the failure) for [group] with the current [fields]. */
    fun live(
        group: FormulaGroup,
        fields: List<TrackerField>,
        currency: String,
        locale: Locale,
    ): LiveLine {
        val expression = expression(group, fields, locale)
        return when (val r = CostEvaluator.evaluate(group, fields)) {
            is CostResult.Ok -> LiveLine(expression, MoneyFormat.plain(r.micros, currency, locale), null)
            is CostResult.Failed -> LiveLine(expression, null, r)
        }
    }
}
