package se.trackky.data

import android.content.Context
import androidx.room.Room
import se.trackky.Clock

fun inMemoryDb(context: Context): TrackkyDatabase =
    Room
        .inMemoryDatabaseBuilder(context, TrackkyDatabase::class.java)
        .allowMainThreadQueries()
        .build()

fun inMemoryDbWithSeeds(
    context: Context,
    clock: Clock,
): TrackkyDatabase =
    TrackkyDatabase
        .builder(
            Room.inMemoryDatabaseBuilder(context, TrackkyDatabase::class.java).allowMainThreadQueries(),
            clock,
        ).build()

fun tracker(
    id: String,
    sortOrder: Int = 0,
    archived: Boolean = false,
) = Tracker(
    id = id,
    name = "t-$id",
    icon = "leaf",
    color = 0,
    sortOrder = sortOrder,
    archived = archived,
    createdAt = 1,
    updatedAt = 1,
)

fun event(
    id: String,
    trackerId: String,
    timestampUtc: Long,
    offsetMinutes: Int = 0,
    deleted: Boolean = false,
    synced: Boolean = false,
    createdAt: Long = timestampUtc,
) = Event(
    id = id,
    trackerId = trackerId,
    timestampUtc = timestampUtc,
    utcOffsetMinutes = offsetMinutes,
    source = EventSource.APP.wireName,
    deleted = deleted,
    synced = synced,
    createdAt = createdAt,
    updatedAt = createdAt,
)
