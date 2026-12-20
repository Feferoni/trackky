package se.trackky.cost

/** Limits for fields and formulas. Mirrored in the Go server (`server/internal/model/cost.go`); `contract/cost_cases.json` proves they agree. */
object CostLimits {
    const val MAX_FIELDS = 10
    const val MAX_FIELD_NAME = 40
    const val MAX_TEXT = 200
    const val MAX_DECIMAL_CHARS = 40
    const val MAX_SIG_DIGITS = 18
    const val MAX_OPERANDS = 20
    const val MAX_DEPTH = 4
    const val MAX_COST_MICROS = 1_000_000_000_000L
    const val MICROS_PER_UNIT = 1_000_000L
}

enum class FieldKind(
    val wireName: String,
) {
    MONEY("money"),
    NUMBER("number"),
    TEXT("text"),
    ;

    /** Money and number fields can be used in a formula. */
    val numeric: Boolean get() = this != TEXT

    companion object {
        fun fromWireName(name: String): FieldKind? = entries.firstOrNull { it.wireName == name }
    }
}

/**
 * One user field of a tracker. [value] is a decimal string for money and number (`.` as separator, empty = not
 * set) and free text for text. A rename keeps [id], so formula references survive.
 */
data class TrackerField(
    val id: String,
    val name: String,
    val kind: FieldKind,
    val value: String,
)

enum class FormulaOp(
    val wireName: String,
    val symbol: String,
) {
    ADD("add", "+"),
    SUB("sub", "−"),
    MUL("mul", "×"),
    DIV("div", "÷"),
    ;

    companion object {
        fun fromWireName(name: String): FormulaOp? = entries.firstOrNull { it.wireName == name }
    }
}

/** One chip of a formula row: an operand ([FieldRef], [Const], [Bracket]) or an [Operator]. */
sealed interface FormulaItem {
    sealed interface Operand : FormulaItem

    data class FieldRef(
        val fieldId: String,
    ) : Operand

    /** A fixed number, a non-negative decimal string. */
    data class Const(
        val value: String,
    ) : Operand

    data class Bracket(
        val group: FormulaGroup,
    ) : Operand

    data class Operator(
        val op: FormulaOp,
    ) : FormulaItem
}

/** `operand op operand op operand ...`. A saved formula alternates and starts and ends with an operand; an editor draft may not. */
data class FormulaGroup(
    val items: List<FormulaItem> = emptyList(),
) {
    /** Operands in this group and, recursively, in its brackets (brackets themselves are not counted). */
    fun operandCount(): Int =
        items.sumOf { item ->
            when (item) {
                is FormulaItem.Bracket -> item.group.operandCount()
                is FormulaItem.Operand -> 1
                is FormulaItem.Operator -> 0
            }
        }

    /** The deepest bracket nesting inside this group (a group without brackets is 0). */
    fun depth(): Int = items.maxOfOrNull { if (it is FormulaItem.Bracket) 1 + it.group.depth() else 0 } ?: 0
}

/** The result of the cost formula: the cost in micros, or why it cannot be computed. */
sealed interface CostResult {
    data class Ok(
        val micros: Long,
    ) : CostResult

    /** [path] points at the chip at fault: bracket item indexes down to the item (empty = the whole result). */
    data class Failed(
        val reason: CostFailure,
        val path: List<Int> = emptyList(),
    ) : CostResult
}

enum class CostFailure(
    val wireName: String,
) {
    MISSING_FIELD("missing_field"),
    EMPTY_VALUE("empty_value"),
    DIVISION_BY_ZERO("division_by_zero"),
    NEGATIVE("negative"),
    OVER_CAP("over_cap"),
    INVALID("invalid"),
}

/** A formula with the fields it reads: what the editor saves and the repository stores. */
data class CostSetup(
    val fields: List<TrackerField>,
    val formula: FormulaGroup?,
)

/** An amount of money in [currency], in micros. */
data class Money(
    val micros: Long,
    val currency: String,
)
