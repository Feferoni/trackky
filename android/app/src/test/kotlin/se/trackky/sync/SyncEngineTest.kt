package se.trackky.sync

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.diagnostics.SyncOutcome
import timber.log.Timber

@RunWith(RobolectricTestRunner::class)
class SyncEngineTest {
    private lateinit var h: SyncHarness
    private val logged = mutableListOf<String>()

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
                    logged += message + (t?.let { " " + it.stackTraceToString() }.orEmpty())
                }
            },
        )
    }

    @After
    fun tearDown() {
        Timber.uprootAll()
        h.close()
    }

    private fun run() = runBlocking { h.engine.run() }

    private fun failure(r: SyncResult) = r as SyncResult.Failure

    @Test
    fun success_pushesMarksSyncedMergesAndStoresTheCursor() {
        runBlocking { h.seed(events = 2) }
        h.enqueueSync(
            acceptedEvents = listOf("e-00000", "e-00001"),
            trackers = listOf(wireTracker("tr-2")),
            events = listOf(wireEvent("remote-1", "tr-2")),
            cursor = "cur-9",
        )
        val result = run()
        assertEquals(SyncResult.Success(pushedEvents = 2, pulledEvents = 1, pulledTrackers = 1), result)

        val recorded = h.server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS)!!
        assertEquals("POST", recorded.method)
        assertEquals("/api/sync", recorded.url.encodedPath)
        assertEquals("Bearer $TEST_TOKEN", recorded.headers["Authorization"])
        assertEquals("00000000-0000-4000-8000-000000000001", recorded.headers["X-Request-ID"])
        assertEquals("0.1.0", recorded.headers["X-Client-Version"])
        val sent = Wire.json.decodeFromString(SyncRequest.serializer(), recorded.body!!.utf8())
        assertEquals("5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70", sent.deviceId)
        assertEquals(2, sent.events.size)
        assertEquals(listOf("tr-1"), sent.trackers.map { it.id })
        assertNull(sent.since)

        runBlocking {
            assertTrue(h.unsynced().isEmpty())
            assertNotNull(h.db.eventDao().get("remote-1"))
            assertTrue(
                h.db
                    .eventDao()
                    .get("remote-1")!!
                    .synced,
            )
        }
        assertEquals("cur-9", h.prefs.state.value.cursor)
        assertEquals(h.clock.now().toEpochMilli(), h.prefs.state.value.lastSuccessEpochMs)
        val rec = h.last.last.value!!
        assertEquals(SyncOutcome.SUCCESS, rec.outcome)
        assertEquals("00000000-0000-4000-8000-000000000001", rec.requestId)
        assertEquals(2, rec.pushedEvents)
        assertEquals(1, rec.pulledEvents)
        assertEquals(1, rec.pulledTrackers)
    }

    @Test
    fun mergeThatChangedRows_refreshesSurfacesOnce_andNothingChangedDoesNot() {
        h.enqueueSync(
            trackers = listOf(wireTracker("tr-2")),
            events = listOf(wireEvent("r1", "tr-2"), wireEvent("r2", "tr-2")),
        )
        run()
        assertEquals(1, h.refreshes.get())

        // The same rows again: nothing is newer, so nothing changed and nothing is redrawn.
        h.enqueueSync(trackers = listOf(wireTracker("tr-2")), events = listOf(wireEvent("r1", "tr-2")))
        run()
        assertEquals(1, h.refreshes.get())

        h.enqueueSync()
        run()
        assertEquals(1, h.refreshes.get())
    }

    @Test
    fun alreadySyncedEvents_areNotResent_andTheCursorIsSentBack() {
        runBlocking { h.seed(events = 1) }
        h.enqueueSync(acceptedEvents = listOf("e-00000"), cursor = "cur-1")
        run()
        h.takeSync()
        // Retry after the first success: nothing to push, `since` is the stored cursor.
        h.enqueueSync(cursor = "cur-2")
        assertTrue(run() is SyncResult.Success)
        val second = h.takeSync()
        assertTrue(second.events.isEmpty())
        assertEquals("cur-1", second.since)
    }

    @Test
    fun resendAfterALostResponse_isSafe() {
        runBlocking { h.seed(events = 1) }
        h.server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        assertEquals(ErrorKind.NETWORK, failure(run()).kind)
        runBlocking { assertEquals(1, h.unsynced().size) }
        h.enqueueSync(acceptedEvents = listOf("e-00000"))
        assertTrue(run() is SyncResult.Success)
        runBlocking { assertTrue(h.unsynced().isEmpty()) }
    }

    @Test
    fun unauthorized_isAuthError_blocksRetries_andIsLogged() {
        runBlocking { h.seed(events = 1) }
        h.enqueue(401, """{"error":"missing or invalid API token","code":"unauthorized","request_id":"srv-req-1"}""")
        val f = failure(run())
        assertEquals(ErrorKind.AUTH, f.kind)
        assertEquals(401, f.httpStatus)
        assertEquals("auth", h.prefs.state.value.blockedReason)
        val rec = h.last.last.value!!
        assertEquals(SyncOutcome.UNAUTHORIZED, rec.outcome)
        assertEquals("srv-req-1", rec.requestId)
        assertEquals("auth:unauthorized", rec.errorClass)
        assertEquals(401, rec.httpStatus)
        runBlocking { assertEquals(1, h.unsynced().size) }
    }

    @Test
    fun rateLimited_isRetryableServerError_notBlocked() {
        h.enqueue(429, """{"error":"too many failed attempts","code":"rate_limited","request_id":"r"}""")
        val f = failure(run())
        assertEquals(ErrorKind.SERVER, f.kind)
        assertTrue(f.kind.retryable)
        assertEquals("rate_limited", f.detail)
        assertNull(h.prefs.state.value.blockedReason)
        assertEquals(
            SyncOutcome.SERVER_ERROR,
            h.last.last.value!!
                .outcome,
        )
    }

    @Test
    fun serverError500_isRetryable_andKeepsEventsUnsynced() {
        runBlocking { h.seed(events = 3) }
        h.enqueue(500, """{"error":"internal error","code":"internal","request_id":"r"}""")
        val f = failure(run())
        assertEquals(ErrorKind.SERVER, f.kind)
        assertEquals(500, f.httpStatus)
        assertNull(h.prefs.state.value.blockedReason)
        runBlocking { assertEquals(3, h.unsynced().size) }
        assertNull(h.prefs.state.value.cursor)
    }

    @Test
    fun validationError422_isBadRequest_notRetried_notBlocked() {
        runBlocking { h.seed(events = 1) }
        h.enqueue(
            422,
            """{"error":"request failed validation","code":"validation_failed","request_id":"r","details":[{"field":"events[0].source","message":"bad"}]}""",
        )
        val f = failure(run())
        assertEquals(ErrorKind.BAD_REQUEST, f.kind)
        assertFalse(f.kind.retryable)
        assertFalse(f.kind.blocksUntilSettingsChange)
        assertEquals(
            SyncOutcome.REJECTED,
            h.last.last.value!!
                .outcome,
        )
    }

    @Test
    fun timeout_isNetworkError() {
        val slow =
            SyncHarness(
                ApplicationProvider.getApplicationContext(),
                ApiTimeouts(connectMs = 500, readMs = 300, callMs = 2_000),
            )
        try {
            slow.server.enqueue(MockResponse.Builder().onRequestStart(SocketEffect.Stall).build())
            val f = failure(runBlocking { slow.engine.run() })
            assertEquals(ErrorKind.NETWORK, f.kind)
            assertEquals(
                SyncOutcome.OFFLINE,
                slow.last.last.value!!
                    .outcome,
            )
            assertTrue(f.detail, f.detail.contains("Timeout"))
        } finally {
            slow.close()
        }
    }

    @Test
    fun serverDown_isNetworkError() {
        h.server.close()
        val f = failure(run())
        assertEquals(ErrorKind.NETWORK, f.kind)
        assertEquals(
            SyncOutcome.OFFLINE,
            h.last.last.value!!
                .outcome,
        )
    }

    @Test
    fun malformedBody_isServerError_andChangesNothing() {
        runBlocking { h.seed(events = 1) }
        h.enqueue(200, "{ this is not json")
        val f = failure(run())
        assertEquals(ErrorKind.SERVER, f.kind)
        assertEquals("malformed_response", f.detail)
        runBlocking { assertEquals(1, h.unsynced().size) }
        assertNull(h.prefs.state.value.cursor)
    }

    @Test
    fun responseWithABadRow_isRejectedWholesale() {
        h.enqueueSync(
            trackers = listOf(wireTracker("tr-2")),
            events = listOf(wireEvent("r1", "tr-2").copy(timestampUtc = "not a time")),
        )
        val f = failure(run())
        assertEquals("malformed_response", f.detail)
        runBlocking { assertNull(h.db.trackerDao().get("tr-2")) }
        assertEquals(0, h.refreshes.get())
    }

    @Test
    fun pushesInBatchesOfAtMost500() {
        runBlocking { h.seed(events = 1201) }
        h.enqueueSync(acceptedEvents = (0 until 500).map { "e-%05d".format(it) })
        h.enqueueSync(acceptedEvents = (500 until 1000).map { "e-%05d".format(it) })
        h.enqueueSync(acceptedEvents = (1000 until 1201).map { "e-%05d".format(it) })
        val r = run() as SyncResult.Success
        assertEquals(1201, r.pushedEvents)
        assertEquals(listOf(500, 500, 201), List(3) { h.takeSync().events.size })
        runBlocking { assertTrue(h.unsynced().isEmpty()) }
    }

    @Test
    fun hasMore_loopsUntilFalse_withTheNewCursor() {
        h.enqueueSync(
            cursor = "p1",
            hasMore = true,
            trackers = listOf(wireTracker("tr-2")),
            events = listOf(wireEvent("r1", "tr-2")),
        )
        h.enqueueSync(cursor = "p2", hasMore = true, events = listOf(wireEvent("r2", "tr-2")))
        h.enqueueSync(cursor = "p3", hasMore = false)
        val r = run() as SyncResult.Success
        assertEquals(2, r.pulledEvents)
        assertEquals(listOf(null, "p1", "p2"), List(3) { h.takeSync().since })
        assertEquals("p3", h.prefs.state.value.cursor)
        assertEquals(2, h.refreshes.get())
    }

    @Test
    fun hasMoreForever_isBounded() {
        repeat(150) { h.enqueueSync(hasMore = true) }
        val f = failure(run())
        assertEquals("sync_aborted", f.detail)
        assertTrue(h.server.requestCount <= 101)
    }

    @Test
    fun missingToken_isConfigError_withoutAnyRequest() {
        h.tokens.clear()
        val f = failure(run())
        assertEquals(ErrorKind.CONFIG, f.kind)
        assertEquals(0, h.server.requestCount)
        assertNotNull(h.prefs.state.value.blockedReason)
    }

    @Test
    fun plainHttp_isRefusedAtRequestTime_evenIfTheSettingsSayOtherwise() {
        // The toggle is off but an http address got into the prefs (bypassing the UI check).
        h.prefs.updateSettings(
            h.prefs.state.value.settings
                .copy(allowPlainHttp = false),
        )
        assertEquals(ErrorKind.CONFIG, failure(run()).kind)
        assertEquals(0, h.server.requestCount)
    }

    @Test
    fun plainHttp_toAPublicHost_isRefusedBeforeAnyNetworkAccess() {
        val client = DefaultApiFactory.client(null, { true }, h.clock)
        val api =
            SyncApi(
                client,
                okhttp3.HttpUrl
                    .Builder()
                    .scheme("http")
                    .host("8.8.8.8")
                    .build(),
                "0.1.0",
            )
        try {
            runBlocking { api.health("r") }
            org.junit.Assert.fail("expected a rejection")
        } catch (e: ApiFailure) {
            assertEquals(ErrorKind.CONFIG, e.kind)
        }
    }

    @Test
    fun redirects_areNotFollowed_soTheTokenCannotLeave() {
        h.server.enqueue(
            MockResponse
                .Builder()
                .code(307)
                .addHeader("Location", "http://10.1.2.3/api/sync")
                .build(),
        )
        val f = failure(run())
        assertEquals(ErrorKind.BAD_REQUEST, f.kind)
        assertEquals(1, h.server.requestCount)
    }

    @Test
    fun https_withoutAPin_isATlsError_withoutAnyRequest() {
        h.prefs.updateSettings(SyncSettings("https://127.0.0.1:${h.server.port}", false, true))
        val f = failure(run())
        assertEquals(ErrorKind.TLS, f.kind)
        assertEquals("not_pinned", f.detail)
        assertEquals(0, h.server.requestCount)
        assertNotNull(h.prefs.state.value.blockedReason)
    }

    @Test
    fun theTokenNeverAppearsInLogsOrRecords() {
        runBlocking { h.seed(events = 1) }
        h.enqueue(
            401,
            """{"error":"missing or invalid API token $TEST_TOKEN","code":"unauthorized","request_id":"r"}""",
        )
        run()
        h.enqueue(500, """{"error":"internal error","code":"internal","request_id":"r"}""")
        run()
        h.enqueue(200, "garbage $TEST_TOKEN")
        run()
        h.enqueueSync(acceptedEvents = listOf("e-00000"))
        run()
        val everything =
            logged.joinToString("\n") +
                h.last.last.value!!
                    .toDisplayText() +
                h.last.last.value!!
                    .toLogLine()
        assertFalse(everything.contains(TEST_TOKEN))
        assertFalse(everything.contains("Bearer"))
        assertTrue(logged.any { it.startsWith("sync req=") })
    }

    @Test
    fun anAcceptedEventEditedDuringTheSync_staysUnsynced() {
        runBlocking {
            h.seed(events = 1)
            val sent = h.db.eventDao().get("e-00000")!!
            // The user deletes the event after it was read for sending but before the response arrives.
            h.db.eventDao().markDeleted("e-00000", sent.updatedAt + 5)
            h.local.markPushed(listOf(sent))
            assertEquals(1, h.unsynced().size)
        }
    }

    @Test
    fun localTombstone_isPushed_hiddenMeanwhile_andPurgedOnceAccepted() {
        runBlocking {
            h.seed(events = 2)
            h.db.trackerDao().deleteChecked("tr-1", h.clock.now().toEpochMilli())
            assertTrue(h.unsynced().isEmpty())
        }
        h.enqueueSync(acceptedTrackers = listOf("tr-1"))
        assertTrue(run() is SyncResult.Success)

        val sent = h.takeSync()
        assertEquals(listOf("tr-1"), sent.trackers.map { it.id })
        assertTrue(sent.trackers.single().deleted)
        assertTrue(sent.events.isEmpty())
        runBlocking {
            assertNull(h.db.syncDao().tracker("tr-1"))
            assertNull(h.db.eventDao().get("e-00000"))
            assertEquals(
                0,
                h.db
                    .syncDao()
                    .allTrackers()
                    .size,
            )
        }
        assertTrue(logged.contains("sync: pushing tombstone tracker=tr-1"))
        assertTrue(logged.contains("sync: tombstone acknowledged, purged tracker=tr-1 events=2"))

        // The next sync no longer mentions the tracker at all.
        h.enqueueSync()
        run()
        assertTrue(h.takeSync().trackers.isEmpty())
    }

    @Test
    fun localTombstone_notAccepted_isKeptAndPushedAgain() {
        runBlocking {
            h.seed(events = 0)
            h.db.trackerDao().deleteChecked("tr-1", h.clock.now().toEpochMilli())
        }
        h.enqueueSync()
        run()
        h.takeSync()
        runBlocking {
            assertTrue(
                h.db
                    .syncDao()
                    .tracker("tr-1")!!
                    .deleted,
            )
        }
        h.enqueueSync(acceptedTrackers = listOf("tr-1"))
        run()
        assertTrue(
            h
                .takeSync()
                .trackers
                .single()
                .deleted,
        )
        runBlocking { assertNull(h.db.syncDao().tracker("tr-1")) }
    }

    @Test
    fun pulledTombstone_wipesTrackerAndEvents_refreshesOnce_andIsNeverSentBack() {
        runBlocking { h.seed(events = 3, synced = true) }
        h.enqueueSync(trackers = listOf(wireTracker("tr-1", "2026-12-19T09:00:00.000Z", deleted = true)))
        val result = run()
        assertEquals(SyncResult.Success(pushedEvents = 0, pulledEvents = 0, pulledTrackers = 1), result)
        h.takeSync()
        runBlocking {
            assertNull(h.db.syncDao().tracker("tr-1"))
            assertNull(h.db.eventDao().get("e-00000"))
        }
        assertEquals(1, h.refreshes.get())
        assertTrue(logged.contains("sync: tombstone received, wiped tracker=tr-1 events=3"))

        // A stale live copy of it arriving later cannot be told apart from new data by the app, but the
        // server never sends one; what matters is that nothing is pushed for the wiped id.
        h.enqueueSync()
        run()
        val next = h.takeSync()
        assertTrue(next.trackers.none { it.id == "tr-1" })
        assertTrue(next.trackers.none { !it.deleted && it.id == "tr-1" })
    }

    @Test
    fun aLocallyDeletedTracker_isNeverSentAsLive_evenIfTheServerReturnsALiveRow() {
        runBlocking {
            h.seed(events = 0)
            h.db.trackerDao().deleteChecked("tr-1", 5_000_000_000_000)
        }
        h.enqueueSync(trackers = listOf(wireTracker("tr-1", "2099-01-01T00:00:00.000Z")))
        run()
        assertTrue(
            h
                .takeSync()
                .trackers
                .single()
                .deleted,
        )
        h.enqueueSync()
        run()
        val second = h.takeSync()
        assertTrue(second.trackers.single().deleted)
        assertTrue(second.trackers.single().updatedAt > "2099-01-01T00:00:00.000Z")
    }

    @Test
    fun aPulledTrackerWithAClashingName_isMerged_andTheMoveIsPushedInTheNextPass() {
        runBlocking { h.seed(events = 2, synced = true) }
        h.enqueueSync(
            trackers = listOf(wireTracker("tr-2", name = " T-TR-1 ")),
            events = listOf(wireEvent("r1", "tr-2")),
            cursor = "c1",
        )
        h.enqueueSync(acceptedEvents = listOf("r1"), acceptedTrackers = listOf("tr-1", "tr-2"), cursor = "c2")
        assertTrue(run() is SyncResult.Success)

        h.takeSync()
        val second = h.takeSync()
        val tombstone = second.trackers.single { it.id == "tr-2" }
        assertTrue(tombstone.deleted)
        val moved = second.events.single()
        assertEquals("r1", moved.id)
        assertEquals("tr-1", moved.trackerId)
        assertTrue(moved.updatedAt > tombstone.updatedAt)
        assertEquals("c2", h.prefs.state.value.cursor)
        runBlocking {
            assertTrue(h.unsynced().isEmpty())
            assertEquals(
                listOf("tr-1"),
                h.db
                    .syncDao()
                    .liveTrackers()
                    .map { it.id },
            )
        }
        // The merge is logged with the request that brought the clash in.
        assertTrue(
            logged.toString(),
            logged.any { "removed=tr-2 kept=tr-1 events=1 request=00000000-0000-4000-8000-000000000001" in it },
        )
    }

    @Test
    fun noClash_noExtraRequest() {
        runBlocking { h.seed(events = 0, synced = true) }
        h.enqueueSync(trackers = listOf(wireTracker("tr-2", name = "Other")))
        assertTrue(run() is SyncResult.Success)
        h.takeSync()
        assertEquals(1, h.server.requestCount)
    }
}
