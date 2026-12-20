package se.trackky.sync

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import se.trackky.data.Event
import se.trackky.data.Tracker

/**
 * A tiny in-memory sync server with the real rules of backlog/docs/api.md: last-write-wins on `updatedAt` (a tie keeps
 * the stored row), a tracker tombstone is final and tombstones all of the tracker's events, a client's own writes
 * are not echoed. Several devices can share one instance (each MockWebServer gets it as its dispatcher).
 */
class FakeSyncServer : Dispatcher() {
    private val lock = Any()
    private val trackers = LinkedHashMap<String, Tracker>()
    private val trackerSeq = HashMap<String, Long>()
    private val events = LinkedHashMap<String, Event>()
    private val eventSeq = HashMap<String, Long>()
    private var seq = 0L
    private var requests = 0

    /** Called (outside the lock) before request number n (1-based) is handled; lets a test interleave devices. */
    var beforeRequest: (Int) -> Unit = {}

    fun put(tracker: Tracker) =
        synchronized(lock) {
            trackers[tracker.id] = tracker
            trackerSeq[tracker.id] = ++seq
        }

    fun put(event: Event) =
        synchronized(lock) {
            events[event.id] = event.copy(synced = true)
            eventSeq[event.id] = ++seq
        }

    fun cursor(): String = synchronized(lock) { seq.toString() }

    fun trackerRows(): List<Tracker> = synchronized(lock) { trackers.values.sortedBy { it.id } }

    fun eventRows(): List<Event> = synchronized(lock) { events.values.sortedBy { it.id } }

    /** What the server holds, without timestamps: comparable between runs that happened at different times. */
    fun snapshot(): List<String> =
        synchronized(lock) {
            trackers.values.sortedBy { it.id }.map { "T ${it.id} ${it.name} deleted=${it.deleted}" } +
                events.values.sortedBy { it.id }.map { "E ${it.id} ${it.trackerId} deleted=${it.deleted}" }
        }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val n = synchronized(lock) { ++requests }
        beforeRequest(n)
        val body = Wire.json.decodeFromString(SyncRequest.serializer(), request.body!!.utf8())
        val response = synchronized(lock) { handle(body) }
        return MockResponse
            .Builder()
            .code(200)
            .body(Wire.json.encodeToString(SyncResponse.serializer(), response))
            .build()
    }

    private fun handle(req: SyncRequest): SyncResponse {
        val before = seq
        val since = req.since?.toLongOrNull() ?: 0L
        val stale = LinkedHashSet<String>()
        val staleEvents = LinkedHashSet<String>()
        for (w in req.trackers) {
            val t = Wire.toLocal(w)
            val current = trackers[t.id]
            when {
                current == null -> {
                    trackers[t.id] = t
                    trackerSeq[t.id] = ++seq
                    if (t.deleted) cascade(t)
                }

                current.deleted -> {
                    if (!t.deleted || t.updatedAt < current.updatedAt) stale += t.id
                }

                t.updatedAt > current.updatedAt -> {
                    trackers[t.id] = t
                    trackerSeq[t.id] = ++seq
                    if (t.deleted) cascade(t)
                }

                t.updatedAt < current.updatedAt -> {
                    stale += t.id
                }
            }
        }
        for (w in req.events) {
            var e = Wire.toLocal(w)
            val owner = checkNotNull(trackers[e.trackerId]) { "unknown tracker ${e.trackerId}" }
            if (owner.deleted) e = e.copy(deleted = true)
            val current = events[e.id]
            when {
                current == null || e.updatedAt > current.updatedAt -> {
                    events[e.id] = e
                    eventSeq[e.id] = ++seq
                }

                e.updatedAt < current.updatedAt -> {
                    staleEvents += e.id
                }
            }
        }
        val pulledTrackers = trackers.keys.filter { trackerSeq.getValue(it) in (since + 1)..before }
        val pulledEvents = events.keys.filter { eventSeq.getValue(it) in (since + 1)..before }
        return SyncResponse(
            acceptedEventIds = req.events.map { it.id },
            acceptedTrackerIds = req.trackers.map { it.id },
            changes =
                Changes(
                    (pulledTrackers + stale).distinct().map { Wire.toWire(trackers.getValue(it)) },
                    (pulledEvents + staleEvents).distinct().map { Wire.toWire(events.getValue(it)) },
                ),
            cursor = seq.toString(),
            hasMore = false,
            serverTime = "2026-12-20T12:00:00.000Z",
            requestId = "00000000-0000-4000-8000-000000000000",
        )
    }

    private fun cascade(t: Tracker) {
        for (e in events.values.toList().filter { it.trackerId == t.id }) {
            events[e.id] = e.copy(deleted = true, updatedAt = maxOf(e.updatedAt, t.updatedAt))
            eventSeq[e.id] = ++seq
        }
    }
}
