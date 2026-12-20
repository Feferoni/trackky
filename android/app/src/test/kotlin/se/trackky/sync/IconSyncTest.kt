package se.trackky.sync

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.data.tracker
import se.trackky.icons.CustomIcons
import timber.log.Timber
import java.io.File

/** Icon upload/download after a sync, against a MockWebServer that behaves like the server's icon endpoints. */
@RunWith(RobolectricTestRunner::class)
class IconSyncTest {
    private lateinit var h: SyncHarness
    private val logged = mutableListOf<String>()
    private val serverIcons = mutableMapOf<String, ByteArray>()
    private val requests = mutableListOf<String>()
    private val seenAuth = mutableListOf<String?>()

    /** Status the fake server answers with for every icon request, when set. */
    private var forcedStatus: Int? = null

    private val png = File(checkNotNull(System.getProperty("trackky.contractDir")), "icon_192.png").readBytes()
    private val key = CustomIcons.keyFor(png)
    private val other = png + byteArrayOf(0)
    private val otherKey = CustomIcons.keyFor(other)

    @Before
    fun setUp() {
        h = SyncHarness(ApplicationProvider.getApplicationContext())
        Timber.plant(
            object : Timber.Tree() {
                override fun log(
                    priority: Int,
                    tag: String?,
                    message: String,
                    t: Throwable?,
                ) {
                    logged += message
                }
            },
        )
        h.server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.url.encodedPath
                    if (path == "/api/sync") {
                        return MockResponse
                            .Builder()
                            .code(200)
                            .body(
                                Wire.json.encodeToString(
                                    SyncResponse.serializer(),
                                    SyncResponse(
                                        emptyList(),
                                        emptyList(),
                                        Changes(emptyList(), emptyList()),
                                        "c1",
                                        false,
                                        "2026-12-19T12:00:00.000Z",
                                        "00000000-0000-4000-8000-000000000000",
                                    ),
                                ),
                            ).build()
                    }
                    requests += "${request.method} ${path.removePrefix("/api/icons/")}"
                    seenAuth += request.headers["Authorization"]
                    forcedStatus?.let {
                        return MockResponse
                            .Builder()
                            .code(
                                it,
                            ).body("""{"error":"x","code":"internal","request_id":"r"}""")
                            .build()
                    }
                    val k = path.removePrefix("/api/icons/")
                    val stored = serverIcons[k]
                    return when (request.method) {
                        "HEAD" -> {
                            MockResponse.Builder().code(if (stored != null) 200 else 404).build()
                        }

                        "GET" -> {
                            if (stored ==
                                null
                            ) {
                                MockResponse
                                    .Builder()
                                    .code(
                                        404,
                                    ).body("""{"error":"no such icon","code":"not_found","request_id":"r"}""")
                                    .build()
                            } else {
                                MockResponse
                                    .Builder()
                                    .code(200)
                                    .body(Buffer().write(stored))
                                    .build()
                            }
                        }

                        "PUT" -> {
                            val body = request.body!!.toByteArray()
                            if (CustomIcons.keyFor(body) != k) {
                                MockResponse
                                    .Builder()
                                    .code(
                                        422,
                                    ).body("""{"error":"x","code":"validation_failed","request_id":"r"}""")
                                    .build()
                            } else {
                                val created = serverIcons.put(k, body) == null
                                MockResponse
                                    .Builder()
                                    .code(if (created) 201 else 200)
                                    .body("{}")
                                    .build()
                            }
                        }

                        else -> {
                            MockResponse.Builder().code(405).build()
                        }
                    }
                }
            }
    }

    @After
    fun tearDown() {
        Timber.uprootAll()
        h.close()
    }

    private fun run() = runBlocking { h.engine.run() }

    private fun seedTracker(
        id: String,
        icon: String,
        deleted: Boolean = false,
    ) = runBlocking { h.db.trackerDao().insert(tracker(id).copy(icon = icon, deleted = deleted)) }

    private fun iconRequests() = requests.toList()

    @Test
    fun localIconTheServerLacks_isUploaded_once() {
        h.iconFiles.write(key, png)
        seedTracker("t1", key)
        assertTrue(run() is SyncResult.Success)
        assertEquals(listOf("HEAD $key", "PUT $key"), iconRequests())
        assertArrayEquals(png, serverIcons[key])
        assertTrue(seenAuth.all { it == "Bearer $TEST_TOKEN" })
        // The next sync finds it on the server and sends nothing more than the HEAD.
        requests.clear()
        assertTrue(run() is SyncResult.Success)
        assertEquals(listOf("HEAD $key"), iconRequests())
    }

    @Test
    fun missingLocalIcon_isDownloadedAndStored_andSurfacesRefresh() {
        serverIcons[key] = png
        seedTracker("t1", key)
        val before = h.refreshes.get()
        assertTrue(run() is SyncResult.Success)
        assertEquals(listOf("GET $key"), iconRequests())
        assertArrayEquals(png, h.iconFiles.read(key))
        assertEquals(before + 1, h.refreshes.get())
        // Present now: no more downloads.
        requests.clear()
        run()
        assertFalse(iconRequests().any { it.startsWith("GET") })
    }

    @Test
    fun iconTheServerDoesNotHaveEither_staysMissingAndIsRetriedNextSync() {
        seedTracker("t1", key)
        assertTrue(run() is SyncResult.Success)
        assertNull(h.iconFiles.read(key))
        serverIcons[key] = png
        assertTrue(run() is SyncResult.Success)
        assertArrayEquals(png, h.iconFiles.read(key))
    }

    @Test
    fun deletedTrackersAndBundledIcons_areIgnored() {
        h.iconFiles.write(key, png)
        seedTracker("t1", key, deleted = true)
        seedTracker("t2", "coffee")
        assertTrue(run() is SyncResult.Success)
        assertEquals(emptyList<String>(), iconRequests())
    }

    @Test
    fun serverError_doesNotFailTheSync_andIsRetriedNextTime() {
        h.iconFiles.write(key, png)
        seedTracker("t1", key)
        forcedStatus = 500
        assertTrue(run() is SyncResult.Success)
        assertTrue(logged.any { it.contains("icon sync") && it.contains("failed") })
        forcedStatus = null
        requests.clear()
        assertTrue(run() is SyncResult.Success)
        assertEquals(listOf("HEAD $key", "PUT $key"), iconRequests())
    }

    @Test
    fun networkFailure_stopsTheIconPass_butTheSyncSucceeds() {
        h.iconFiles.write(key, png)
        h.iconFiles.write(otherKey, other)
        seedTracker("t1", key)
        seedTracker("t2", otherKey)
        h.server.dispatcher =
            object : Dispatcher() {
                var syncs = 0

                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.url.encodedPath != "/api/sync") {
                        return MockResponse
                            .Builder()
                            .onResponseStart(mockwebserver3.SocketEffect.CloseSocket())
                            .build()
                    }
                    return MockResponse
                        .Builder()
                        .code(200)
                        .body(
                            """{"accepted_event_ids":[],"accepted_tracker_ids":[],"changes":{"trackers":[],"events":[]},"cursor":"c","has_more":false,"server_time":"2026-12-19T12:00:00.000Z","request_id":"r"}""",
                        ).build()
                }
            }
        assertTrue(run() is SyncResult.Success)
        assertTrue(logged.any { it.contains("icon sync") && it.contains("kind=network") })
        assertEquals(1, logged.count { it.contains("icon sync:") && it.contains("failed kind=") })
    }

    @Test
    fun unauthorizedIconRequest_isLoggedAndDoesNotCrashTheSync() {
        h.iconFiles.write(key, png)
        seedTracker("t1", key)
        forcedStatus = 401
        assertTrue(run() is SyncResult.Success)
        assertTrue(logged.any { it.contains("kind=auth") })
    }

    @Test
    fun iconNotNamedAfterItsContent_isNotUploaded() {
        val wrong = "custom_" + "ab".repeat(16)
        h.iconFiles.write(wrong, png)
        seedTracker("t1", wrong)
        assertTrue(run() is SyncResult.Success)
        assertEquals(emptyList<String>(), iconRequests())
        assertTrue(logged.any { it.contains("not named after its content") })
    }

    @Test
    fun oversizedLocalIcon_isNotUploaded() {
        val big = ByteArray(IconSync.MAX_ICON_BYTES + 1) { 1 }
        val bigKey = CustomIcons.keyFor(big)
        h.iconFiles.write(bigKey, big)
        seedTracker("t1", bigKey)
        assertTrue(run() is SyncResult.Success)
        assertEquals(emptyList<String>(), iconRequests())
    }

    @Test
    fun downloadedGarbage_isRefusedAndNeverStored() {
        serverIcons[key] = "<html>not a png</html>".toByteArray()
        seedTracker("t1", key)
        assertTrue(run() is SyncResult.Success)
        assertNull(h.iconFiles.read(key))
        assertTrue(logged.any { it.contains("not a 192x192 PNG") })
    }

    @Test
    fun downloadedPngOfTheWrongSize_isRefused() {
        val small = png.copyOf()
        small[19] = 64 // IHDR width low byte
        serverIcons[key] = small
        seedTracker("t1", key)
        run()
        assertNull(h.iconFiles.read(key))
    }

    @Test
    fun looksLikeIcon_checksMagicSizeAndLimit() {
        assertTrue(IconSync.looksLikeIcon(png))
        assertFalse(IconSync.looksLikeIcon(ByteArray(0)))
        assertFalse(IconSync.looksLikeIcon(png.copyOf(10)))
        assertFalse(IconSync.looksLikeIcon(ByteArray(IconSync.MAX_ICON_BYTES + 1)))
    }

    @Test
    fun logsNeverContainTheTokenOrImageBytes() {
        h.iconFiles.write(key, png)
        seedTracker("t1", key)
        forcedStatus = 500
        run()
        assertFalse(logged.any { it.contains(TEST_TOKEN) || it.contains("PNG") })
    }
}
