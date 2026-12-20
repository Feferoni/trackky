package se.trackky.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [Tracker::class, Event::class],
    version = 3,
    exportSchema = true,
)
@TypeConverters(CostConverters::class)
abstract class TrackkyDatabase : RoomDatabase() {
    abstract fun trackerDao(): TrackerDao

    abstract fun eventDao(): EventDao

    abstract fun syncDao(): SyncDao

    companion object {
        const val FILE_NAME = "trackky.db"

        /**
         * A fresh database is empty: the app ships no default trackers, and neither a migration nor an app
         * start inserts any (task 040).
         */
        fun create(context: Context): TrackkyDatabase =
            builder(Room.databaseBuilder(context, TrackkyDatabase::class.java, FILE_NAME)).build()

        /** Adds the migrations. Shared by production and tests. */
        fun builder(builder: Builder<TrackkyDatabase>): Builder<TrackkyDatabase> = builder.addMigrations(*MIGRATIONS)

        /** 1 -> 2: tracker tombstones (task 025). Existing trackers stay live. */
        val MIGRATION_1_2: Migration =
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE tracker ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
                }
            }

        /**
         * 2 -> 3: tracker fields and per-tap cost (task 043). Existing trackers get no fields and no formula,
         * existing events no cost.
         */
        val MIGRATION_2_3: Migration =
            object : Migration(2, 3) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE tracker ADD COLUMN fields TEXT NOT NULL DEFAULT '[]'")
                    db.execSQL("ALTER TABLE tracker ADD COLUMN costFormula TEXT")
                    db.execSQL("ALTER TABLE event ADD COLUMN costMicros INTEGER")
                    db.execSQL("ALTER TABLE event ADD COLUMN currency TEXT")
                }
            }

        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
    }
}
