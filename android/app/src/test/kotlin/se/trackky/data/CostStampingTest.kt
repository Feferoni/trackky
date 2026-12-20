package se.trackky.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import se.trackky.cost.CostSetup
import se.trackky.cost.FieldKind
import se.trackky.cost.FormulaGroup
import se.trackky.cost.FormulaOp
import se.trackky.cost.bracket
import se.trackky.cost.const
import se.trackky.cost.field
import se.trackky.cost.group
import se.trackky.cost.op
import se.trackky.cost.ref
import java.time.Instant
import java.time.ZoneOffset

/** Every tap is stamped with its cost (task 043), whatever the source, and a stamped cost never changes. */
@RunWith(RobolectricTestRunner::class)
class CostStampingTest {
    private lateinit var db: TrackkyDatabase
    private val clock = FakeClock(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC)
    private var currency = "SEK"
    private lateinit var repo: TrackkyRepository
    private var ids = 0

    @Before
    fun setUp() {
        db = inMemoryDb(ApplicationProvider.getApplicationContext())
        repo = TrackkyRepository(db.trackerDao(), db.eventDao(), clock, currencyCode = { currency }) { "id-${ids++}" }
    }

    @After
    fun tearDown() = db.close()

    private val price = field(U1, "Price per box", FieldKind.MONEY, "46")
    private val pouches = field(U2, "Pouches per box", FieldKind.NUMBER, "20")
    private val snus = CostSetup(listOf(price, pouches), group(ref(U1), op(FormulaOp.DIV), ref(U2)))

    private fun createSnus(cost: CostSetup? = snus): String =
        runBlocking {
            (repo.createTracker("Snus", "star", TrackerColors.palette.first(), cost) as TrackerResult.Saved).tracker.id
        }

    @Test
    fun aTapFromEachSource_stampsTheCostAndTheCurrency() =
        runBlocking {
            val id = createSnus()
            for (source in EventSource.entries) {
                val e = repo.logEvent(id, source)
                assertEquals(source.wireName, 2_300_000L, e.costMicros)
                assertEquals("SEK", e.currency)
                assertEquals(e, db.eventDao().get(e.id))
            }
        }

    @Test
    fun aTrackerWithoutAFormula_hasNoCost() =
        runBlocking {
            val e = repo.logEvent(createSnus(cost = null), EventSource.APP)
            assertNull(e.costMicros)
            assertNull(e.currency)
        }

    @Test
    fun changingThePriceLater_leavesOldEventsAlone() =
        runBlocking {
            val id = createSnus()
            val before = repo.logEvent(id, EventSource.APP)
            val dearer = snus.copy(fields = listOf(price.copy(value = "60"), pouches))
            val saved = repo.updateTracker(id, "Snus", "star", TrackerColors.palette.first(), dearer)
            assertTrue(saved is TrackerResult.Saved)
            val after = repo.logEvent(id, EventSource.WIDGET)
            assertEquals(3_000_000L, after.costMicros)
            assertEquals(2_300_000L, db.eventDao().get(before.id)!!.costMicros)
        }

    @Test
    fun changingTheCurrency_stampsTheNewCodeOnNewEventsOnly() =
        runBlocking {
            val id = createSnus()
            val sek = repo.logEvent(id, EventSource.APP)
            currency = "EUR"
            val eur = repo.logEvent(id, EventSource.APP)
            assertEquals("EUR", eur.currency)
            assertEquals("SEK", db.eventDao().get(sek.id)!!.currency)
            assertEquals(sek.costMicros, eur.costMicros) // the number is not converted, only the code differs
        }

    @Test
    fun aValueClearedOnAnotherDevice_stillLogsTheTap_withNullCost() =
        runBlocking {
            val id = createSnus()
            // A pulled update cleared the price.
            val current = db.trackerDao().get(id)!!
            db.trackerDao().update(current.copy(fields = listOf(price.copy(value = ""), pouches), updatedAt = 99))
            val e = repo.logEvent(id, EventSource.TILE)
            assertNull(e.costMicros)
            assertNull(e.currency)
            assertEquals(e, db.eventDao().get(e.id))
        }

    @Test
    fun editingTheTime_orDeleting_keepsTheStampedCost() =
        runBlocking {
            val id = createSnus()
            val e = repo.logEvent(id, EventSource.APP)
            repo.deleteEvent(e.id)
            val stored = db.eventDao().get(e.id)!!
            assertTrue(stored.deleted)
            assertEquals(2_300_000L, stored.costMicros)
            assertEquals("SEK", stored.currency)
        }

    @Test
    fun theRepository_refusesAnInvalidOrUncomputableCost() =
        runBlocking {
            suspend fun invalid(cost: CostSetup) =
                (
                    repo.createTracker(
                        "X${ids++}",
                        "star",
                        TrackerColors.palette.first(),
                        cost,
                    ) as TrackerResult.Invalid
                ).error
            // division by zero
            assertEquals(
                TrackerError.COST_INVALID,
                invalid(CostSetup(listOf(price.copy(value = "0")), group(const("1"), op(FormulaOp.DIV), ref(U1)))),
            )
            // an empty bracket, a second money field, a formula pointing at a missing field
            assertEquals(TrackerError.COST_INVALID, invalid(CostSetup(listOf(price), group(bracket()))))
            assertEquals(
                TrackerError.COST_INVALID,
                invalid(CostSetup(listOf(price, field(U2, "B", FieldKind.MONEY, "1")), null)),
            )
            assertEquals(TrackerError.COST_INVALID, invalid(CostSetup(listOf(price), group(ref(U9)))))
            assertEquals(0, db.trackerDao().count())
        }

    @Test
    fun updateWithoutACostSetup_leavesFieldsAndFormulaAsTheyAre() =
        runBlocking {
            val id = createSnus()
            repo.updateTracker(id, "Snus 2", "star", TrackerColors.palette.first())
            val t = db.trackerDao().get(id)!!
            assertEquals("Snus 2", t.name)
            assertEquals(snus.fields, t.fields)
            assertEquals(snus.formula, t.costFormula)
            // And an explicit "no formula" clears only the formula.
            repo.updateTracker(id, "Snus 2", "star", TrackerColors.palette.first(), CostSetup(snus.fields, null))
            assertNull(db.trackerDao().get(id)!!.costFormula)
            assertEquals(snus.fields, db.trackerDao().get(id)!!.fields)
        }

    @Test
    fun theFieldsAndFormula_surviveTheDatabaseRoundTrip() =
        runBlocking {
            val formula = group(bracket(ref(U1), op(FormulaOp.ADD), const("2")), op(FormulaOp.DIV), ref(U2))
            val id = createSnus(CostSetup(snus.fields, formula))
            val t = db.trackerDao().get(id)!!
            assertEquals(snus.fields, t.fields)
            assertEquals(formula, t.costFormula)
            assertEquals(FormulaGroup(), FormulaGroup())
        }

    @Test
    fun mergingDuplicates_keepsTheKeptTrackersFields_andMovedEventsKeepTheirCost() =
        runBlocking {
            val keptFields = listOf(price)
            val dupFields = listOf(price.copy(value = "99"))
            val kept = tracker("a").copy(name = "Snus", createdAt = 1, updatedAt = 1, fields = keptFields)
            val dup =
                tracker(
                    "b",
                ).copy(name = "snus", createdAt = 2, updatedAt = 2, fields = dupFields, costFormula = group(ref(U1)))
            db.trackerDao().insert(kept)
            db.trackerDao().insert(dup)
            db.eventDao().insert(event("e1", "b", 5_000).copy(costMicros = 7_000_000, currency = "EUR"))
            DuplicateMerger(db.syncDao(), clock).run()
            assertEquals(keptFields, db.trackerDao().get("a")!!.fields)
            assertNull(db.trackerDao().get("a")!!.costFormula)
            val moved = db.eventDao().get("e1")!!
            assertEquals("a", moved.trackerId)
            assertEquals(7_000_000L, moved.costMicros)
            assertEquals("EUR", moved.currency)
        }

    private companion object {
        const val U1 = "f0000001-0000-4000-8000-000000000001"
        const val U2 = "f0000001-0000-4000-8000-000000000002"
        const val U9 = "f0000001-0000-4000-8000-000000000009"
    }
}
