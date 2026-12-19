package se.trackky.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import se.trackky.Clock
import java.util.UUID

@Database(
    entities = [Tracker::class, Event::class],
    version = 2,
    exportSchema = true,
)
abstract class TrackkyDatabase : RoomDatabase() {
    abstract fun trackerDao(): TrackerDao

    abstract fun eventDao(): EventDao

    abstract fun syncDao(): SyncDao

    companion object {
        const val FILE_NAME = "trackky.db"

        fun create(
            context: Context,
            clock: Clock,
        ): TrackkyDatabase =
            builder(Room.databaseBuilder(context, TrackkyDatabase::class.java, FILE_NAME), clock).build()

        /** Adds the first-run seeding callback. Shared by production and tests. */
        fun builder(
            builder: Builder<TrackkyDatabase>,
            clock: Clock,
        ): Builder<TrackkyDatabase> = builder.addMigrations(*MIGRATIONS).addCallback(DefaultTrackersCallback(clock))

        /** 1 -> 2: tracker tombstones (task 025). Existing trackers stay live. */
        val MIGRATION_1_2: Migration =
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE tracker ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
                }
            }

        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)
    }
}

/**
 * Seeds the default trackers when the database file is first created. Room calls onCreate exactly
 * once per database file, so the seeds are never re-added after the user deletes or archives them.
 */
class DefaultTrackersCallback(
    private val clock: Clock,
) : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) {
        val nowMs = clock.now().toEpochMilli()
        DEFAULT_TRACKERS.forEachIndexed { index, default ->
            db.execSQL(
                "INSERT INTO tracker (id, name, icon, color, sortOrder, archived, createdAt, updatedAt) " +
                    "VALUES (?, ?, ?, ?, ?, 0, ?, ?)",
                arrayOf<Any>(
                    UUID.randomUUID().toString(),
                    default.name,
                    default.icon,
                    default.color,
                    index,
                    nowMs,
                    nowMs,
                ),
            )
        }
    }

    data class Default(
        val name: String,
        val icon: String,
        val color: Int,
    )

    companion object {
        val DEFAULT_TRACKERS =
            listOf(
                Default("Snus", "package_2", 0xFF1E88E5.toInt()),
                Default("Nicotine-free snus", "eco", 0xFF43A047.toInt()),
            )
    }
}
