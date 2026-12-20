package se.trackky.sync

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.cost.CostJson
import se.trackky.cost.FieldKind
import se.trackky.cost.FormulaOp
import se.trackky.cost.field
import se.trackky.cost.group
import se.trackky.cost.op
import se.trackky.cost.ref
import se.trackky.data.event
import se.trackky.data.tracker
import timber.log.Timber

@RunWith(RobolectricTestRunner::class)
class CostSyncTest {
    private lateinit var h: SyncHarness
    private val logged = mutableListOf<String>()

    @Before
    fun setUp() {
        h = SyncHarness(ApplicationProvider.getApplicationContext())
        Timber.plant(
            object : Timber.Tree() {
                override fun log(
                    priority: Int,
                    tag: String?,
                    message: String,
                    t: Throwable?,
                ) {
                    logged += message
                }
            },
        )
    }

    @After
    fun tearDown() {
        Timber.uprootAll()
        h.close()
    }

    private val fields =
        listOf(field("p", "Price", FieldKind.MONEY, "46"), field("n", "Pouches", FieldKind.NUMBER, "20"))
    private val formula = group(ref("p"), op(FormulaOp.DIV), ref("n"))

    @Test
    fun pushedRows_carryFieldsFormulaAndStampedCost() {
        runBlocking {
            h.db.trackerDao().insert(tracker("tr-1").copy(fields = fields, costFormula = formula))
            h.db.eventDao().insert(event("e1", "tr-1", 1_000).copy(costMicros = 2_300_000, currency = "SEK"))
            h.db.eventDao().insert(event("e2", "tr-1", 2_000))
        }
        h.enqueueSync(acceptedEvents = listOf("e1", "e2"))
        runBlocking { h.engine.run() }
        val sent = h.takeSync()
        val t = sent.trackers.single()
        assertEquals(2, t.fields.size)
        assertEquals(formula, CostJson.formulaFromJson(t.costFormula))
        val byId = sent.events.associateBy { it.id }
        assertEquals(2_300_000L, byId.getValue("e1").costMicros)
        assertEquals("SEK", byId.getValue("e1").currency)
        assertNull(byId.getValue("e2").costMicros)
        // The keys are always on the wire, so a cleared formula really clears it on the server.
        val json = Wire.json.encodeToString(WireTracker.serializer(), Wire.toWire(tracker("x")))
        assertTrue(json, json.contains("\"cost_formula\":null") && json.contains("\"fields\":[]"))
        assertTrue(logged.any { it.contains("with_cost=1") })
    }

    @Test
    fun pulledRows_storeFieldsFormulaAndCost() {
        val wt =
            wireTracker("tr-9").copy(
                fields = fields.map { WireField(it.id, it.name, it.kind.wireName, it.value) },
                costFormula = CostJson.formulaToElement(formula),
            )
        val we = wireEvent("ev-9", "tr-9").copy(costMicros = 5_000_000, currency = "EUR")
        h.enqueueSync(trackers = listOf(wt), events = listOf(we))
        runBlocking { h.engine.run() }
        runBlocking {
            val t = h.db.trackerDao().get("tr-9")!!
            assertEquals(fields, t.fields)
            assertEquals(formula, t.costFormula)
            val e = h.db.eventDao().get("ev-9")!!
            assertEquals(5_000_000L, e.costMicros)
            assertEquals("EUR", e.currency)
        }
    }

    @Test
    fun aRowFromAnOldServer_withoutTheKeys_hasNoFieldsAndNoCost() {
        val old =
            Wire.json.decodeFromString(
                WireTracker.serializer(),
                """{"id":"t","name":"n","icon":"i","color":"#112233","created_at":"2026-12-02T09:00:00.000Z","updated_at":"2026-12-02T09:00:00.000Z"}""",
            )
        assertEquals(JsonNull, old.costFormula)
        assertTrue(Wire.toLocal(old).fields.isEmpty())
        val ev =
            Wire.json.decodeFromString(
                WireEvent.serializer(),
                """{"id":"e","tracker_id":"t","timestamp_utc":"2026-12-02T09:00:00.000Z","utc_offset_minutes":0,"source":"app","created_at":"2026-12-02T09:00:00.000Z","updated_at":"2026-12-02T09:00:00.000Z"}""",
            )
        assertNull(Wire.toLocal(ev).costMicros)
    }

    @Test
    fun aMalformedFormulaOrKindFromTheServer_isAMalformedResponse() {
        val bad = wireTracker("t").copy(costFormula = kotlinx.serialization.json.JsonPrimitive("nope"))
        assertThrows(MalformedResponseException::class.java) { Wire.toLocal(bad) }
        val badKind = wireTracker("t").copy(fields = listOf(WireField("a", "A", "bool", "")))
        assertThrows(MalformedResponseException::class.java) { Wire.toLocal(badKind) }
    }
}
