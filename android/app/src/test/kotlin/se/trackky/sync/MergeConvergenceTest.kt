package se.trackky.sync

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.data.Tracker
import se.trackky.data.event
import se.trackky.data.tracker
import java.time.Instant

/** Two devices that both merge the same duplicate names end with one and the same server state (task 040). */
@RunWith(RobolectricTestRunner::class)
class MergeConvergenceTest {
    private lateinit var a: SyncHarness
    private lateinit var b: SyncHarness
    private lateinit var server: FakeSyncServer

    private val old = Instant.parse("2026-12-01T09:00:00Z").toEpochMilli()
    private val fresh = Instant.parse("2026-12-20T08:00:00Z").toEpochMilli()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        a = SyncHarness(context)
        b = SyncHarness(context)
        server = FakeSyncServer()
        a.server.dispatcher = server
        b.server.dispatcher = server

        fun t(
            id: String,
            name: String,
            at: Long,
            archived: Boolean = false,
        ): Tracker = tracker(id).copy(name = name, createdAt = at, updatedAt = at, archived = archived)
        server.put(t("77ab87a6", "Snus", old))
        server.put(t("42f131f2", "Nicotine-free snus", old))
        server.put(t("0e57-test", "Test", old, archived = true))
        server.put(t("84ce6732", "Snus", fresh))
        server.put(t("994611f9", "Nicotine-free snus", fresh))
        repeat(3) { server.put(event("s-$it", "77ab87a6", 1_000L + it)) }
        repeat(2) { server.put(event("n-$it", "42f131f2", 2_000L + it)) }
        server.put(event("d-snus", "84ce6732", 3_000))
        repeat(2) { server.put(event("d-nfs-$it", "994611f9", 4_000L + it)) }
        // Both devices have already pulled everything, so both see the clash and both will merge it.
        for (h in listOf(a, b)) {
            runBlocking {
                h.db.syncDao().merge(
                    server.trackerRows(),
                    server.eventRows(),
                )
            }
            h.prefs.setCursor(server.cursor())
        }
    }

    @After
    fun tearDown() {
        a.close()
        b.close()
    }

    private fun assertConverged() {
        val snapshot = server.snapshot()
        assertEquals(
            listOf(
                "T 0e57-test Test deleted=false",
                "T 42f131f2 Nicotine-free snus deleted=false",
                "T 77ab87a6 Snus deleted=false",
                "T 84ce6732 Snus deleted=true",
                "T 994611f9 Nicotine-free snus deleted=true",
            ),
            snapshot.filter { it.startsWith("T ") },
        )
        // No event was lost: all 8 are live and sit on the kept trackers.
        val events = server.eventRows()
        assertEquals(8, events.size)
        assertTrue(events.none { it.deleted })
        assertEquals(4, events.count { it.trackerId == "77ab87a6" })
        assertEquals(4, events.count { it.trackerId == "42f131f2" })
    }

    private fun assertDeviceMatchesServer(h: SyncHarness) =
        runBlocking {
            assertEquals(
                listOf("0e57-test", "42f131f2", "77ab87a6"),
                h.db
                    .syncDao()
                    .liveTrackers()
                    .map { it.id }
                    .sorted(),
            )
            for (id in listOf("77ab87a6", "42f131f2")) {
                assertEquals(id, server.eventRows().count { it.trackerId == id }, h.db.eventDao().countForTracker(id))
            }
        }

    private fun syncBoth(
        first: SyncHarness,
        second: SyncHarness,
    ): List<String> {
        // `second` runs completely inside `first`'s second request: both pulled the clash before either pushed.
        server.beforeRequest = { n ->
            if (n == 2) {
                server.beforeRequest = {}
                check(runBlocking { second.engine.run() } is SyncResult.Success)
            }
        }
        check(runBlocking { first.engine.run() } is SyncResult.Success)
        // One more round each so both devices have seen the other's result.
        check(runBlocking { second.engine.run() } is SyncResult.Success)
        check(runBlocking { first.engine.run() } is SyncResult.Success)
        return server.snapshot()
    }

    @Test
    fun deviceAMergesFirst_serverEndsConverged() {
        syncBoth(a, b)
        assertConverged()
        assertDeviceMatchesServer(a)
        assertDeviceMatchesServer(b)
    }

    @Test
    fun deviceBMergesFirst_sameServerStateAsTheOtherOrder() {
        val bFirst = syncBoth(b, a)
        assertConverged()
        assertDeviceMatchesServer(a)
        assertDeviceMatchesServer(b)
        // Same end state in the other order: rebuild from scratch and compare.
        tearDown()
        setUp()
        assertEquals(syncBoth(a, b), bFirst)
    }

    @Test
    fun aThirdSyncChangesNothing() {
        syncBoth(a, b)
        val before = server.snapshot()
        check(runBlocking { a.engine.run() } is SyncResult.Success)
        check(runBlocking { b.engine.run() } is SyncResult.Success)
        assertEquals(before, server.snapshot())
    }
}
