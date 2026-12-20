package se.trackky.cost

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File

fun field(
    id: String,
    name: String,
    kind: FieldKind,
    value: String,
) = TrackerField(id, name, kind, value)

fun ref(id: String) = FormulaItem.FieldRef(id)

fun const(value: String) = FormulaItem.Const(value)

fun op(o: FormulaOp) = FormulaItem.Operator(o)

fun bracket(vararg items: FormulaItem) = FormulaItem.Bracket(FormulaGroup(items.toList()))

fun group(vararg items: FormulaItem) = FormulaGroup(items.toList())

/** The fixtures of `contract/`, found through the `trackky.contractDir` test property. */
object Contract {
    val dir = File(checkNotNull(System.getProperty("trackky.contractDir")) { "contractDir not set" })

    fun costCases(): JsonObject =
        kotlinx.serialization.json.Json
            .parseToJsonElement(File(dir, "cost_cases.json").readText())
            .jsonObject

    fun strings(array: JsonArray): List<String> = array.map { (it as JsonPrimitive).content }

    fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    fun JsonObject.list(key: String): JsonArray = getValue(key).jsonArray
}
