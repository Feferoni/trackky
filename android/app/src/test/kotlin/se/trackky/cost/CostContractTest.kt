package se.trackky.cost

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.trackky.cost.Contract.list
import se.trackky.cost.Contract.str

/** `contract/cost_cases.json` is evaluated by Go and by this test: they must agree on every case. */
class CostContractTest {
    private val cases = Contract.costCases()

    @Test
    fun everyCase_hasTheSameResultAsTheServer() {
        val all = cases.list("cases")
        assertTrue(all.size >= 30)
        for (element in all) {
            val case = element.jsonObject
            val name = case.str("name")!!
            val fields = checkNotNull(CostJson.fieldsFromJson(case.getValue("fields"))) { name }
            val formula = CostJson.formulaFromJson(case.getValue("formula"))
            val shapeValid =
                case
                    .getValue("shape_valid")
                    .jsonPrimitive.content
                    .toBoolean()
            val error = case.str("error")
            if (formula == null) {
                // A shape the model cannot even represent (unknown operator): invalid everywhere.
                assertFalse(name, shapeValid)
                assertEquals(name, "invalid", error)
                continue
            }
            assertEquals("$name: shape", shapeValid, CostRules.isShapeValid(formula, fields))
            when (val result = CostEvaluator.evaluate(formula, fields)) {
                is CostResult.Ok -> {
                    assertNull("$name: expected an error", error)
                    assertEquals(
                        name,
                        case
                            .getValue("cost_micros")
                            .jsonPrimitive.content
                            .toLong(),
                        result.micros,
                    )
                }

                is CostResult.Failed -> {
                    assertEquals(name, error, result.reason.wireName)
                }
            }
        }
    }

    @Test
    fun decimalRule_matchesTheServer() {
        val decimals = cases.getValue("decimals").jsonObject
        for (s in Contract.strings(decimals.list("valid"))) assertTrue("'$s' should be valid", Decimals.isValid(s))
        for (s in Contract.strings(decimals.list("invalid"))) assertFalse("'$s' should be invalid", Decimals.isValid(s))
    }

    @Test
    fun syncFixtures_carryFieldsFormulaAndCost() {
        val request =
            kotlinx.serialization.json.Json
                .parseToJsonElement(java.io.File(Contract.dir, "sync_request.json").readText())
                .jsonObject
        val snus = request.list("trackers")[0].jsonObject
        val fields = checkNotNull(CostJson.fieldsFromJson(snus.getValue("fields")))
        val formula = checkNotNull(CostJson.formulaFromJson(snus.getValue("cost_formula")))
        assertEquals(CostResult.Ok(2_300_000), CostEvaluator.evaluate(formula, fields))
        assertTrue(CostRules.isShapeValid(formula, fields))
        assertEquals(JsonNull, request.list("trackers")[1].jsonObject.getValue("cost_formula"))
        val events = request.list("events").map { it.jsonObject }
        assertEquals(
            2_300_000L,
            events[0]
                .getValue("cost_micros")
                .jsonPrimitive.content
                .toLong(),
        )
        assertEquals("SEK", events[0].str("currency"))
        assertTrue(events[2].getValue("cost_micros") is JsonNull)
        assertNotNull(events[2].getValue("currency") as? JsonPrimitive)
    }

    @Test
    fun kotlinFixtureEncodingMatches() {
        // What CostJson writes is what the fixtures hold.
        val case = cases.list("cases")[0].jsonObject
        val fields = checkNotNull(CostJson.fieldsFromJson(case.getValue("fields")))
        assertEquals(case.getValue("fields"), CostJson.fieldsToJson(fields))
        val formula = checkNotNull(CostJson.formulaFromJson(case.getValue("formula")))
        assertEquals(case.getValue("formula") as JsonObject, CostJson.formulaToJson(formula))
    }
}
