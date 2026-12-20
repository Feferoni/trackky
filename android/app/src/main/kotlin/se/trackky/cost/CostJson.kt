package se.trackky.cost

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The JSON of fields and cost formulas, exactly as in `backlog/docs/api.md`: used on the wire and, as text, in Room.
 * Parsing is strict and returns null for anything that is not that shape.
 */
object CostJson {
    /** Parsing stops here; deeper nesting is returned as null (the rules would refuse it anyway). */
    private const val PARSE_DEPTH_LIMIT = 12

    fun fieldsToJson(fields: List<TrackerField>): JsonArray =
        JsonArray(
            fields.map {
                JsonObject(
                    mapOf(
                        "id" to JsonPrimitive(it.id),
                        "name" to JsonPrimitive(it.name),
                        "kind" to JsonPrimitive(it.kind.wireName),
                        "value" to JsonPrimitive(it.value),
                    ),
                )
            },
        )

    fun fieldsFromJson(element: JsonElement?): List<TrackerField>? {
        val array = element as? JsonArray ?: return null
        return array.map { e ->
            val o = e as? JsonObject ?: return null
            TrackerField(
                id = o.string("id") ?: return null,
                name = o.string("name") ?: return null,
                kind = FieldKind.fromWireName(o.string("kind") ?: return null) ?: return null,
                value = o.string("value") ?: return null,
            )
        }
    }

    fun formulaToJson(group: FormulaGroup): JsonObject =
        JsonObject(
            mapOf(
                "items" to
                    JsonArray(
                        group.items.map { item ->
                            when (item) {
                                is FormulaItem.FieldRef -> JsonObject(mapOf("field" to JsonPrimitive(item.fieldId)))
                                is FormulaItem.Const -> JsonObject(mapOf("const" to JsonPrimitive(item.value)))
                                is FormulaItem.Bracket -> JsonObject(mapOf("group" to formulaToJson(item.group)))
                                is FormulaItem.Operator -> JsonObject(mapOf("op" to JsonPrimitive(item.op.wireName)))
                            }
                        },
                    ),
            ),
        )

    /** A formula group, or null when [element] is JSON null or not the documented shape. */
    fun formulaFromJson(element: JsonElement?): FormulaGroup? = parseGroup(element, 0)

    private fun parseGroup(
        element: JsonElement?,
        depth: Int,
    ): FormulaGroup? {
        if (depth > PARSE_DEPTH_LIMIT) return null
        val items = (element as? JsonObject)?.get("items") as? JsonArray ?: return null
        return FormulaGroup(
            items.map { e ->
                val o = e as? JsonObject ?: return null
                if (o.size != 1) return null
                val (key, value) = o.entries.first()
                when (key) {
                    "field" -> FormulaItem.FieldRef(stringOf(value) ?: return null)
                    "const" -> FormulaItem.Const(stringOf(value) ?: return null)
                    "group" -> FormulaItem.Bracket(parseGroup(value, depth + 1) ?: return null)
                    "op" -> FormulaItem.Operator(FormulaOp.fromWireName(stringOf(value) ?: return null) ?: return null)
                    else -> return null
                }
            },
        )
    }

    private fun stringOf(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.string(key: String): String? = stringOf(get(key))

    // Text forms for Room.

    fun fieldsToText(fields: List<TrackerField>): String = fieldsToJson(fields).toString()

    fun fieldsFromText(text: String): List<TrackerField> =
        fieldsFromJson(runCatching { Json.parseToJsonElement(text) }.getOrNull()) ?: emptyList()

    fun formulaToText(group: FormulaGroup?): String? = group?.let { formulaToJson(it).toString() }

    fun formulaFromText(text: String?): FormulaGroup? =
        text?.let { formulaFromJson(runCatching { Json.parseToJsonElement(it) }.getOrNull()) }

    /** For a wire field that is explicitly `null` or absent. */
    fun formulaToElement(group: FormulaGroup?): JsonElement = group?.let { formulaToJson(it) } ?: JsonNull
}
