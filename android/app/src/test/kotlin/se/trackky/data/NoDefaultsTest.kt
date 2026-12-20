package se.trackky.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A new install has no trackers; the app never creates any by itself (task 040). */
@RunWith(RobolectricTestRunner::class)
class NoDefaultsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "no-defaults-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun open() =
        TrackkyDatabase
            .builder(Room.databaseBuilder(context, TrackkyDatabase::class.java, dbName).allowMainThreadQueries())
            .build()

    @Test
    fun freshDatabase_hasNoTrackers_andStaysEmptyOnReopen() =
        runBlocking {
            val first = open()
            assertEquals(0, first.trackerDao().count())
            assertEquals(emptyList<Tracker>(), first.syncDao().allTrackers())
            assertEquals(emptyList<Tracker>(), first.trackerDao().observeAll().first())
            first.close()

            val second = open()
            assertEquals(0, second.trackerDao().count())
            second.close()
        }

    @Test
    fun deletingEveryTracker_doesNotBringDefaultsBack() =
        runBlocking {
            val first = open()
            first.trackerDao().insert(tracker("a"))
            first.trackerDao().deleteChecked("a", 10)
            first.close()
            val second = open()
            assertEquals(emptyList<String>(), second.trackerDao().active().map { it.id })
            second.close()
        }
}
