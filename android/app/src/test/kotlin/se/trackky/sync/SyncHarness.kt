package se.trackky.sync

import android.content.Context
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import se.trackky.FakeClock
import se.trackky.data.Event
import se.trackky.data.TrackkyDatabase
import se.trackky.data.WidgetUpdater
import se.trackky.data.inMemoryDb
import se.trackky.diagnostics.InMemoryLastSyncStore
import se.trackky.diagnostics.SyncLog
import java.net.InetAddress
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class MemoryTokenStore(
    private var token: String? = null,
) : TokenStore {
    override fun get() = token

    override fun set(token: String) {
        this.token = token
    }

    override fun clear() {
        token = null
    }
}

class MemoryPinStore(
    private var cert: X509Certificate? = null,
    private var fallback: Boolean = false,
) : PinStore {
    override fun get() = cert

    override fun set(
        cert: X509Certificate,
        fallback: Boolean,
    ) {
        this.cert = cert
        this.fallback = fallback
    }

    override fun isFallback() = cert != null && fallback

    override fun clear() {
        cert = null
        fallback = false
    }
}

class FakeLocalNetwork(
    var granted: Boolean = true,
) : LocalNetworkAccess {
    override fun isGranted() = granted
}

const val TEST_TOKEN = "Zx9Qp4Lm7Vb2Nc8Ka5Rt1Wy6Hd3Jf0Gs-TOKEN"

/** An engine wired to an in-memory database and a MockWebServer on 127.0.0.1 (plain HTTP). */
class SyncHarness(
    context: Context,
    timeouts: ApiTimeouts = ApiTimeouts(readMs = 2_000, connectMs = 2_000, callMs = 5_000),
) {
    val clock = FakeClock(Instant.parse("2026-12-19T12:00:00Z"), ZoneOffset.UTC)
    val db: TrackkyDatabase = inMemoryDb(context)
    val prefs = SyncPrefs(context.getSharedPreferences("sync-test-" + UUID.randomUUID(), Context.MODE_PRIVATE))
    val tokens = MemoryTokenStore(TEST_TOKEN)
    val pins = MemoryPinStore()
    val last = InMemoryLastSyncStore()
    val syncLog = SyncLog(last)
    val refreshes = AtomicInteger()
    val local = RoomSyncLocal(db.syncDao(), WidgetUpdater { refreshes.incrementAndGet() }, clock)
    val network = FakeLocalNetwork()
    val server = MockWebServer()
    val iconDir: java.io.File =
        java.nio.file.Files
            .createTempDirectory("icons-test")
            .toFile()
    val iconFiles = se.trackky.icons.IconFiles(iconDir)
    private var ids = 0
    val engine: SyncEngine

    init {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        prefs.updateSettings(SyncSettings("http://127.0.0.1:${server.port}", allowPlainHttp = true, enabled = true))
        engine =
            SyncEngine(
                local,
                prefs,
                tokens,
                pins,
                DefaultApiFactory(clock, "0.1.0", timeouts),
                { "5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70" },
                syncLog,
                clock,
                network,
                iconFiles,
            ) { "00000000-0000-4000-8000-%012d".format(++ids) }
    }

    fun close() {
        db.close()
        server.close()
        iconDir.deleteRecursively()
    }

    fun enqueue(
        status: Int,
        body: String,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(status)
            .body(body)
            .build(),
    )

    fun enqueueSync(
        acceptedEvents: List<String> = emptyList(),
        acceptedTrackers: List<String> = emptyList(),
        trackers: List<WireTracker> = emptyList(),
        events: List<WireEvent> = emptyList(),
        cursor: String = "c1",
        hasMore: Boolean = false,
    ) {
        val body =
            SyncResponse(
                acceptedEvents,
                acceptedTrackers,
                Changes(trackers, events),
                cursor,
                hasMore,
                "2026-12-19T12:00:00.000Z",
                "00000000-0000-4000-8000-000000000000",
            )
        enqueue(200, Wire.json.encodeToString(SyncResponse.serializer(), body))
    }

    /** The first request another MockWebServer received, within 2 s. */
    fun extraRequest(other: MockWebServer): mockwebserver3.RecordedRequest =
        checkNotNull(other.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS)) { "no request" }

    fun takeSync(): SyncRequest {
        val request = checkNotNull(server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS)) { "no request" }
        return Wire.json.decodeFromString(SyncRequest.serializer(), request.body!!.utf8())
    }

    suspend fun seed(
        trackerId: String = "tr-1",
        events: Int,
        synced: Boolean = false,
    ) {
        db.trackerDao().insert(se.trackky.data.tracker(trackerId))
        repeat(events) { i ->
            db.eventDao().insert(se.trackky.data.event("e-%05d".format(i), trackerId, 1_000L + i, synced = synced))
        }
    }

    suspend fun unsynced(): List<Event> = db.eventDao().unsynced()
}

fun wireTracker(
    id: String,
    updatedAt: String = "2026-12-02T09:00:00.000Z",
    name: String = "Coffee",
    deleted: Boolean = false,
) = WireTracker(id, name, "coffee", "#6D4C41", 1, false, deleted, "2026-12-02T09:00:00.000Z", updatedAt, "dev-2")

fun wireEvent(
    id: String,
    trackerId: String,
    updatedAt: String = "2026-12-19T08:00:00.100Z",
    deleted: Boolean = false,
) = WireEvent(
    id,
    trackerId,
    "2026-12-19T08:00:00.000Z",
    120,
    "tile",
    deleted,
    "2026-12-19T08:00:00.100Z",
    updatedAt,
    "dev-2",
)
