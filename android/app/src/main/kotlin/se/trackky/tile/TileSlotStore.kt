package se.trackky.tile

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import se.trackky.data.TrackerRedirects

/** The Quick Settings tiles the app offers; slot numbers are 0 until [COUNT]. */
object TileSlots {
    const val COUNT = 3

    val all: List<Int> = (0 until COUNT).toList()

    fun isValid(slot: Int): Boolean = slot in 0 until COUNT
}

/** Which tracker each tile slot logs. A slot without an entry is unmapped. */
interface TileSlotStore {
    /** Slot -> tracker id for every mapped slot; re-emits on change. */
    fun mapping(): Flow<Map<Int, String>>

    suspend fun trackerFor(slot: Int): String?

    /** Maps [slot] to [trackerId], or clears it when null. Invalid slots are ignored. */
    suspend fun set(
        slot: Int,
        trackerId: String?,
    )
}

/** Plain in-memory store, used by tests and as the default for previews. */
class InMemoryTileSlotStore(
    initial: Map<Int, String> = emptyMap(),
) : TileSlotStore {
    private val state = MutableStateFlow(initial.filterKeys(TileSlots::isValid))

    override fun mapping(): Flow<Map<Int, String>> = state

    override suspend fun trackerFor(slot: Int): String? = state.value[slot]

    override suspend fun set(
        slot: Int,
        trackerId: String?,
    ) {
        if (!TileSlots.isValid(slot)) return
        state.value = if (trackerId == null) state.value - slot else state.value + (slot to trackerId)
    }
}

private val Context.tileDataStore: DataStore<Preferences> by preferencesDataStore(name = "tile_slots")

/** Persists the mapping in a Preferences DataStore, one string key per slot. */
class DataStoreTileSlotStore(
    private val store: DataStore<Preferences>,
) : TileSlotStore {
    constructor(context: Context) : this(context.applicationContext.tileDataStore)

    private fun key(slot: Int) = stringPreferencesKey("slot_$slot")

    override fun mapping(): Flow<Map<Int, String>> =
        store.data.map { prefs -> TileSlots.all.mapNotNull { s -> prefs[key(s)]?.let { s to it } }.toMap() }

    override suspend fun trackerFor(slot: Int): String? = if (TileSlots.isValid(slot)) mapping().first()[slot] else null

    override suspend fun set(
        slot: Int,
        trackerId: String?,
    ) {
        if (!TileSlots.isValid(slot)) return
        store.edit { prefs -> if (trackerId == null) prefs.remove(key(slot)) else prefs[key(slot)] = trackerId }
    }
}

/** Points every tile slot that logged [fromId] at [toId] instead (a merged-away duplicate tracker). */
class TileSlotRedirects(
    private val store: TileSlotStore,
) : TrackerRedirects {
    override suspend fun redirect(
        fromId: String,
        toId: String,
    ) {
        for (slot in TileSlots.all) if (store.trackerFor(slot) == fromId) store.set(slot, toId)
    }
}
