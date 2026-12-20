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
    fun migration2to3_addsFieldsAndCost_keepingEveryRow_withNullCost() {
        helper.createDatabase("migration-23.db", 2).apply {
            execSQL(
                "INSERT INTO tracker (id, name, icon, color, sortOrder, archived, createdAt, updatedAt, deleted) " +
                    "VALUES ('t1', 'Snus', 'snus', 0, 0, 0, 1, 1, 0)",
            )
            execSQL(
                "INSERT INTO event (id, trackerId, timestampUtc, utcOffsetMinutes, source, deleted, synced, " +
                    "createdAt, updatedAt) VALUES ('e1', 't1', 5, 60, 'app', 0, 1, 5, 5)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("migration-23.db", 3, true, TrackkyDatabase.MIGRATION_2_3)
        db.query("SELECT name, fields, costFormula FROM tracker").use {
            assertTrue(it.moveToFirst())
            assertEquals("Snus", it.getString(0))
            assertEquals("[]", it.getString(1))
            assertTrue(it.isNull(2))
        }
        db.query("SELECT id, timestampUtc, utcOffsetMinutes, costMicros, currency FROM event").use {
            assertTrue(it.moveToFirst())
            assertEquals("e1", it.getString(0))
            assertEquals(5L, it.getLong(1))
            assertEquals(60, it.getInt(2))
            assertTrue(it.isNull(3))
            assertTrue(it.isNull(4))
        }
        db.close()
    }

    @Test
    fun version1_schemaIsValid_andReopens() {
        helper.createDatabase("migration-test.db", 1).close()
        helper.runMigrationsAndValidate("migration-test.db", 1, true).close()
    }

    private val userTrackers =
        listOf(
            "('t1', 'Snus', 'package_2', -14575885, 0, 0, 100, 200%s)",
            "('t2', 'Nicotine-free snus', 'eco', -12535261, 1, 0, 101, 201%s)",
            "('t3', 'Test', 'coffee', -1, 2, 1, 102, 202%s)",
        )

    private fun insertUserData(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        withDeleted: Boolean,
    ) {
        val cols =
            "id, name, icon, color, sortOrder, archived, createdAt, updatedAt" + if (withDeleted) ", deleted" else ""
        userTrackers.forEachIndexed { i, row ->
            db.execSQL("INSERT INTO tracker ($cols) VALUES " + row.format(if (withDeleted) ", ${i % 2}" else ""))
        }
        repeat(5) { i ->
            db.execSQL(
                "INSERT INTO event (id, trackerId, timestampUtc, utcOffsetMinutes, source, deleted, synced, " +
                    "createdAt, updatedAt) VALUES ('e$i', 't${i % 2 + 1}', ${1_000 + i}, 60, 'widget', " +
                    "${i % 2}, ${i % 2}, ${5 + i}, ${6 + i})",
            )
        }
    }

    private fun dump(db: androidx.sqlite.db.SupportSQLiteDatabase): Pair<List<String>, List<String>> {
        fun rows(sql: String) =
            db.query(sql).use { c ->
                generateSequence { if (c.moveToNext()) c else null }
                    .map { (0 until c.columnCount).joinToString("|") { i -> c.getString(i) ?: "null" } }
                    .toList()
            }
        return rows(
            "SELECT id, name, icon, color, sortOrder, archived, createdAt, updatedAt FROM tracker ORDER BY id",
        ) to
            rows(
                "SELECT id, trackerId, timestampUtc, utcOffsetMinutes, source, deleted, synced, createdAt, updatedAt " +
                    "FROM event ORDER BY id",
            )
    }

    /** Every exported version that can hold rows is migrated to the current one: nothing is added, removed or changed. */
    @Test
    fun updatingFromEveryVersion_keepsEveryTrackerAndEventUnchanged_andSeedsNothing() {
        for (from in listOf(1, 2, 3)) {
            val name = "keep-v$from.db"
            val before =
                helper.createDatabase(name, from).let { db ->
                    insertUserData(db, withDeleted = from >= 2)
                    dump(db).also { db.close() }
                }
            val migrated = helper.runMigrationsAndValidate(name, 3, true, *TrackkyDatabase.MIGRATIONS)
            // The tracker table is unchanged, tombstone flags aside (the 1 -> 2 column defaults to live).
            assertEquals("v$from trackers", before.first, dump(migrated).first)
            assertEquals("v$from events", before.second, dump(migrated).second)
            migrated.close()

            // And the real builder opens the same file: still the same rows, and nothing seeded.
            val context =
                androidx.test.core.app.ApplicationProvider
                    .getApplicationContext<android.content.Context>()
            val room =
                TrackkyDatabase
                    .builder(
                        androidx.room.Room
                            .databaseBuilder(
                                context,
                                TrackkyDatabase::class.java,
                                name,
                            ).allowMainThreadQueries(),
                    ).build()
            val trackers = kotlinx.coroutines.runBlocking { room.syncDao().allTrackers() }
            assertEquals(listOf("t1", "t2", "t3"), trackers.map { it.id })
            room.close()
        }
    }
}
