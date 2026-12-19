package se.trackky.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Room validates each exported schema (app/schemas) against the entities. Add a migration step here
 * with every schema version bump; version 1 proves the exported schema is usable, 1 -> 2 (tracker tombstones) is migrated.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TrackkyDatabase::class.java)

    @Test
    fun migration1to2_addsTheDeletedColumn_keepingExistingTrackersLive() {
        helper.createDatabase("migration-12.db", 1).apply {
            execSQL(
                "INSERT INTO tracker (id, name, icon, color, sortOrder, archived, createdAt, updatedAt) " +
                    "VALUES ('t1', 'Snus', 'snus', 0, 0, 0, 1, 1)",
            )
            execSQL(
                "INSERT INTO event (id, trackerId, timestampUtc, utcOffsetMinutes, source, deleted, synced, " +
                    "createdAt, updatedAt) VALUES ('e1', 't1', 5, 0, 'app', 0, 0, 5, 5)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("migration-12.db", 2, true, TrackkyDatabase.MIGRATION_1_2)
        db.query("SELECT id, deleted FROM tracker").use {
            assertTrue(it.moveToFirst())
            assertEquals("t1", it.getString(0))
            assertEquals(0, it.getInt(1))
        }
        db.query("SELECT COUNT(*) FROM event").use {
            it.moveToFirst()
            assertEquals(1, it.getInt(0))
        }
        db.close()
    }

    @Test
    fun version1_schemaIsValid_andReopens() {
        helper.createDatabase("migration-test.db", 1).close()
        helper.runMigrationsAndValidate("migration-test.db", 1, true).close()
    }
}
