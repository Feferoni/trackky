package se.trackky.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.data.Event
import java.io.File
import java.time.Instant
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
class SyncAndZipTest {
    @get:Rule val tmp = TemporaryFolder()

    private val at = Instant.parse("2026-12-19T12:00:00Z")
    private val token = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
    private val record =
        SyncRecord(
            at = at,
            requestId = "3f2b8c1e-5a47-4d0e-9c1a-7b6e2d9f4a10",
            outcome = SyncOutcome.UNAUTHORIZED,
            errorClass = "unauthorized",
            httpStatus = 401,
            pushedEvents = 3,
            durationMs = 42,
            message = "rejected token=$token",
        )

    @Test
    fun syncLog_storesRedactedRecord_andPersistsIt() {
        val file = File(tmp.newFolder("logs"), "last_sync.properties")
        val log = SyncLog(FileLastSyncStore(file))
        assertNull(log.last.value)
        log.record(record)
        val saved = log.last.value!!
        assertFalse(saved.message!!.contains(token))
        assertEquals(saved, FileLastSyncStore(file).last.value)
        assertTrue(saved.toDisplayText().contains("http status: 401"))
    }

    @Test
    fun syncRecord_logLine_hasStructuredFields() {
        assertEquals(
            "sync req=3f2b8c1e-5a47-4d0e-9c1a-7b6e2d9f4a10 outcome=unauthorized status=401 error=unauthorized " +
                "pushed=3 pulled_events=0 pulled_trackers=0 ms=42 msg=rejected token=$token",
            record.toLogLine(),
        )
        val offline = SyncRecord(at, null, SyncOutcome.OFFLINE, "UnknownHostException")
        assertTrue(offline.toLogLine().startsWith("sync req=- outcome=offline status=-"))
    }

    @Test
    fun corruptLastSyncFile_isIgnored() {
        val f = tmp.newFile("bad.properties").apply { writeText("garbage") }
        assertNull(FileLastSyncStore(f).last.value)
    }

    @Test
    fun deviceId_isCreatedOnce() {
        val file = File(tmp.newFolder("nb"), "device_id")
        var n = 0
        val id = DeviceId(file) { "id-${n++}" }
        assertEquals("id-0", id.get())
        assertEquals("id-0", DeviceId(file) { "other" }.get())
    }

    private fun snapshot(sync: SyncRecord?) =
        DiagnosticsSnapshot(
            AppInfo("0.1.0 (1)", "debug", "14 (API 34)", "Google Pixel"),
            "dev-1",
            DbCounts(2, 10, 3),
            emptyList<Event>(),
            sync,
            timeFormat = "h12",
            settingsLayout = "list",
            currency = "SEK",
        )

    @Test
    fun zip_containsLogsAndInfo_withoutSecrets() {
        val logs = tmp.newFolder("logs")
        val log = RollingLogFile(logs)
        log.append("2026-12-19T12:00:00.000Z I/Net Authorization: Bearer q3J8xk2Vn0Zt_wP9aLm4Yc7DfEhGbR1uSoIjKX6TvNA")
        File(logs, RollingLogFile.PREVIOUS_NAME).writeText("old line token=$token\n")
        val info = InfoText.format(snapshot(record), at)
        val dir = File(tmp.newFolder("cache"), "diag").apply { mkdirs() }
        File(dir, "stale.zip").writeText("x")

        val zip = DiagnosticsZip.build(dir, log.files(), info, at)

        assertEquals(listOf(zip.name), dir.list()!!.toList())
        ZipFile(zip).use { z ->
            val names =
                z
                    .entries()
                    .toList()
                    .map { it.name }
                    .sorted()
            assertEquals(listOf("info.txt", "trackky.1.log", "trackky.log"), names)
            val all = names.joinToString("\n") { n -> z.getInputStream(z.getEntry(n)).readBytes().decodeToString() }
            assertFalse(all.contains(token))
            assertFalse(all.contains("q3J8xk2Vn0Zt"))
            val infoText = z.getInputStream(z.getEntry("info.txt")).readBytes().decodeToString()
            assertTrue(infoText.contains("app version: 0.1.0 (1) (debug)"))
            assertTrue(infoText.contains("device id: dev-1"))
            assertTrue(infoText.contains("unsynced events: 3"))
            assertTrue(infoText.contains("time format: h12"))
            assertTrue(infoText.contains("settings layout: list"))
            assertTrue(infoText.contains("currency: SEK"))
            assertTrue(infoText.contains("http status: 401"))
            assertTrue(infoText.contains("request id: 3f2b8c1e-5a47-4d0e-9c1a-7b6e2d9f4a10"))
        }
    }

    @Test
    fun logReader_tailsAcrossFiles() {
        val a = tmp.newFile("a.log").apply { writeText("1\n2\n3\n") }
        val b = tmp.newFile("b.log").apply { writeText("4\n5\n") }
        assertEquals(listOf("3", "4", "5"), LogReader.tail(listOf(a, b), 3))
    }
}
