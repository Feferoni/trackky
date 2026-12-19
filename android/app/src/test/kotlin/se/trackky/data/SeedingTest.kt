package se.trackky.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import java.time.Instant
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class SeedingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val dbName = "seed-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun open() =
        TrackkyDatabase
            .builder(
                Room.databaseBuilder(context, TrackkyDatabase::class.java, dbName).allowMainThreadQueries(),
                clock,
            ).build()

    @Test
    fun firstRun_createsTheTwoDefaultTrackers() =
        runBlocking {
            val db = inMemoryDbWithSeeds(context, clock)
            val trackers = db.trackerDao().observeActive().first()
            db.close()
            assertEquals(listOf("Snus", "Nicotine-free snus"), trackers.map { it.name })
            assertEquals(listOf(0, 1), trackers.map { it.sortOrder })
            assertEquals(2, trackers.map { it.id }.toSet().size)
            assertTrue(
                trackers.all {
                    TrackerRules.iconError(it.icon) == null &&
                        TrackerRules.colorError(it.color) == null
                },
            )
            assertTrue(
                trackers.all {
                    !it.archived && it.createdAt == clock.now().toEpochMilli() &&
                        it.updatedAt == it.createdAt
                },
            )
        }

    @Test
    fun reopeningTheDatabase_doesNotSeedAgain() =
        runBlocking {
            val first = open()
            val ids =
                first
                    .trackerDao()
                    .observeActive()
                    .first()
                    .map { it.id }
            first.close()

            val second = open()
            assertEquals(
                ids,
                second
                    .trackerDao()
                    .observeActive()
                    .first()
                    .map { it.id },
            )
            assertEquals(2, second.trackerDao().count())
            second.close()
        }

    @Test
    fun archivedDefaults_areNotRecreatedOnReopen() =
        runBlocking {
            val first = open()
            val snus =
                first
                    .trackerDao()
                    .observeActive()
                    .first()
                    .first()
            first.trackerDao().update(snus.copy(archived = true))
            first.close()

            val second = open()
            assertEquals(
                1,
                second
                    .trackerDao()
                    .observeActive()
                    .first()
                    .size,
            )
            assertEquals(2, second.trackerDao().count())
            second.close()
        }
}
