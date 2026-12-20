package se.trackky.cost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class MoneyTest {
    @Test
    fun currencyDigits_followTheCurrency() {
        assertEquals(2, MoneyFormat.digits("SEK"))
        assertEquals(0, MoneyFormat.digits("JPY"))
        assertEquals(3, MoneyFormat.digits("KWD"))
    }

    @Test
    fun amounts_useTheCurrencysOwnDigits_andTheLocalesSeparators() {
        assertEquals("2.30", MoneyFormat.plain(2_300_000, "SEK", Locale.US))
        assertEquals("2,30", MoneyFormat.plain(2_300_000, "SEK", Locale.forLanguageTag("sv-SE")))
        assertEquals("3", MoneyFormat.plain(2_700_000, "JPY", Locale.US))
        assertEquals("2.300", MoneyFormat.plain(2_300_000, "KWD", Locale.US))
        assertEquals("1,234.56", MoneyFormat.plain(1_234_565_000, "SEK", Locale.US)) // half to even: 6
        assertEquals("1,234.58", MoneyFormat.plain(1_234_575_000, "SEK", Locale.US)) // half to even: 8
        assertTrue(MoneyFormat.format(6_900_000, "SEK", Locale.forLanguageTag("sv-SE")).startsWith("6,90"))
    }

    @Test
    fun format_alwaysSeparatesCurrencyAndAmountWithOneNoBreakSpace() {
        val nb = "\u00A0"
        val sv = Locale.forLanguageTag("sv-SE")
        // locale, code, micros, expected
        val cases =
            listOf(
                listOf(Locale.US, "SEK", 6_900_000L, "SEK${nb}6.90"),
                listOf(Locale.US, "USD", 6_900_000L, "$${nb}6.90"),
                listOf(Locale.US, "JPY", 2_700_000L, "¥${nb}3"),
                listOf(Locale.US, "SEK", 0L, "SEK${nb}0.00"),
                listOf(Locale.US, "SEK", 1_234_567_890_000L, "SEK${nb}1,234,567.89"),
                listOf(sv, "SEK", 6_900_000L, "6,90${nb}kr"),
                listOf(Locale.GERMANY, "EUR", 6_900_000L, "6,90$nb€"),
                listOf(Locale.GERMANY, "EUR", 0L, "0,00$nb€"),
            )
        for ((locale, code, micros, expected) in cases) {
            val actual = MoneyFormat.format(micros as Long, code as String, locale as Locale)
            assertEquals("$code in $locale", normalize(expected as String), normalize(actual))
            assertFalse("no double space: $actual", normalize(actual).contains("  "))
        }
    }

    private fun normalize(s: String) = s.replace('\u202F', '\u00A0')

    @Test
    fun currencies_defaultToThePhoneLocalesCurrency() {
        assertEquals("SEK", Currencies.defaultFor(Locale.forLanguageTag("sv-SE")))
        assertEquals("JPY", Currencies.defaultFor(Locale.JAPAN))
        assertEquals(Currencies.FALLBACK, Currencies.defaultFor(Locale.forLanguageTag("sv")))
    }

    @Test
    fun currencyList_isSearchableByCodeAndName() {
        val all = Currencies.all(Locale.US)
        assertTrue(all.map { it.code }.containsAll(listOf("SEK", "JPY", "KWD", "EUR")))
        assertEquals(all.map { it.code }.sorted(), all.map { it.code })
        assertTrue(Currencies.search("sek", Locale.US).any { it.code == "SEK" })
        assertTrue(Currencies.search("Swedish", Locale.US).any { it.code == "SEK" })
        assertTrue(Currencies.search("zzzzzz", Locale.US).isEmpty())
        assertEquals(all, Currencies.search("  ", Locale.US))
        assertTrue(Currencies.isKnown("SEK"))
        assertFalse(Currencies.isKnown("sek"))
        assertFalse(Currencies.isKnown("XXQ"))
    }

    @Test
    fun liveLine_showsTheBracketsExactlyAsEvaluated() {
        val fields =
            listOf(
                field("p", "Price", FieldKind.MONEY, "46"),
                field("d", "Deposit", FieldKind.NUMBER, "2"),
                field("c", "Cans", FieldKind.NUMBER, "20"),
            )
        val f = group(bracket(ref("p"), op(FormulaOp.ADD), ref("d")), op(FormulaOp.DIV), ref("c"))
        val live = FormulaText.live(f, fields, "SEK", Locale.US)
        assertEquals("(46 + 2) ÷ 20", live.expression)
        assertEquals("2.40", live.result)
        val broken = FormulaText.live(group(ref("p"), op(FormulaOp.DIV), ref("zzz")), fields, "SEK", Locale.US)
        assertEquals("46 ÷ ?", broken.expression)
        assertEquals(null, broken.result)
        assertEquals(CostFailure.MISSING_FIELD, broken.failure?.reason)
        // A comma locale shows commas in the values too.
        assertEquals("2,40", FormulaText.live(f, fields, "SEK", Locale.forLanguageTag("sv-SE")).result)
    }

    @Test
    fun json_roundTrips_andIsStrict() {
        val fields = listOf(field("a", "A", FieldKind.TEXT, "x"), field("b", "B", FieldKind.MONEY, "1.5"))
        assertEquals(fields, CostJson.fieldsFromText(CostJson.fieldsToText(fields)))
        val f = group(bracket(ref("b"), op(FormulaOp.MUL), const("2")), op(FormulaOp.SUB), const("1"))
        assertEquals(f, CostJson.formulaFromText(CostJson.formulaToText(f)))
        assertEquals(null, CostJson.formulaFromText(null))
        assertEquals(null, CostJson.formulaFromText("not json"))
        assertEquals(null, CostJson.formulaFromText("""{"items":[{"op":"pow"}]}"""))
        assertEquals(null, CostJson.formulaFromText("""{"items":[{"const":"1","field":"a"}]}"""))
        assertEquals(null, CostJson.formulaFromText("""{"items":[{"const":1}]}"""))
        assertEquals(emptyList<TrackerField>(), CostJson.fieldsFromText("garbage"))
    }

    @Test
    fun fieldRules_mirrorTheServer() {
        val u = { n: Int -> "f0000001-0000-4000-8000-%012d".format(n) }

        fun issues(vararg f: TrackerField) = CostRules.fieldIssues(f.toList()).map { it.problem }
        assertEquals(emptyList<FieldProblem>(), issues(field(u(1), "Price", FieldKind.MONEY, "46")))
        assertEquals(
            listOf(FieldProblem.SECOND_MONEY),
            issues(field(u(1), "A", FieldKind.MONEY, "1"), field(u(2), "B", FieldKind.MONEY, "1")),
        )
        assertEquals(
            listOf(FieldProblem.NAME_TAKEN),
            issues(field(u(1), "A", FieldKind.NUMBER, "1"), field(u(2), " a ", FieldKind.NUMBER, "1")),
        )
        assertEquals(listOf(FieldProblem.NAME_LENGTH), issues(field(u(1), "", FieldKind.NUMBER, "1")))
        assertEquals(listOf(FieldProblem.NAME_LENGTH), issues(field(u(1), "x".repeat(41), FieldKind.NUMBER, "1")))
        assertEquals(listOf(FieldProblem.VALUE_INVALID), issues(field(u(1), "A", FieldKind.NUMBER, "12e3")))
        assertEquals(listOf(FieldProblem.VALUE_INVALID), issues(field(u(1), "A", FieldKind.TEXT, "x".repeat(201))))
        assertEquals(listOf(FieldProblem.BAD_ID), issues(field("nope", "A", FieldKind.NUMBER, "")))
        assertEquals(
            listOf(FieldProblem.DUPLICATE_ID),
            issues(field(u(1), "A", FieldKind.NUMBER, ""), field(u(1), "B", FieldKind.NUMBER, "")),
        )
        val eleven = (1..11).map { field(u(it), "f$it", FieldKind.NUMBER, "1") }
        assertEquals(listOf(FieldProblem.TOO_MANY), CostRules.fieldIssues(eleven).map { it.problem })
        assertEquals(emptyList<FieldIssue>(), CostRules.fieldIssues(eleven.take(10)))
    }
}
