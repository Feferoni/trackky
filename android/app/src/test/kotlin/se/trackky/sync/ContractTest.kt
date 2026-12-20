package se.trackky.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import se.trackky.icons.CustomIcons
import java.io.File

/** Parses every fixture of `contract/` (read in place, via the `trackky.contractDir` test property). */
class ContractTest {
    private val dir = File(checkNotNull(System.getProperty("trackky.contractDir")) { "contractDir not set" })

    private fun fixture(name: String): String = File(dir, name).readText()

    private fun element(name: String) = Json.parseToJsonElement(fixture(name))

    @Test
    fun fixturesExist() {
        assertTrue(dir.isDirectory)
        assertTrue(dir.listFiles { f -> f.extension == "json" }.orEmpty().size >= 12)
    }

    @Test
    fun syncRequest_roundTripsWithExactFieldNames() {
        val parsed = Wire.json.decodeFromString(SyncRequest.serializer(), fixture("sync_request.json"))
        assertEquals(3, parsed.events.size)
        assertEquals(listOf(false, true), parsed.trackers.map { it.deleted })
        assertEquals("djE6MQ", parsed.since)
        assertEquals(element("sync_request.json"), Wire.json.encodeToJsonElement(SyncRequest.serializer(), parsed))
    }

    @Test
    fun syncResponse_roundTripsWithExactFieldNames() {
        val parsed = Wire.json.decodeFromString(SyncResponse.serializer(), fixture("sync_response.json"))
        assertEquals(false, parsed.hasMore)
        assertEquals("djE6OA", parsed.cursor)
        assertEquals(2, parsed.changes.trackers.size)
        assertEquals(listOf(false, true), parsed.changes.trackers.map { it.deleted })
        assertEquals(element("sync_response.json"), Wire.json.encodeToJsonElement(SyncResponse.serializer(), parsed))
    }

    @Test
    fun health_roundTrips() {
        val parsed = Wire.json.decodeFromString(Health.serializer(), fixture("health_response.json"))
        assertEquals("ok", parsed.status)
        assertEquals(5, parsed.schemaVersion)
        assertEquals(element("health_response.json"), Wire.json.encodeToJsonElement(Health.serializer(), parsed))
    }

    @Test
    fun everyErrorFixtureParses() {
        val errors = dir.listFiles { f -> f.name.startsWith("error_") }.orEmpty()
        assertTrue(errors.size >= 8)
        for (f in errors) {
            val parsed = Wire.json.decodeFromString(ApiError.serializer(), f.readText())
            assertTrue(f.name, parsed.code.isNotEmpty() && parsed.requestId.isNotEmpty())
            val original = Json.parseToJsonElement(f.readText()).jsonObject
            assertEquals(f.name, original, Wire.json.encodeToJsonElement(ApiError.serializer(), parsed) as JsonObject)
        }
    }

    @Test
    fun pulledFixtureRowsMapToLocalRows() {
        val response = Wire.json.decodeFromString(SyncResponse.serializer(), fixture("sync_response.json"))
        val tracker = Wire.toLocal(response.changes.trackers.first())
        assertEquals(0xFF6D4C41.toInt(), tracker.color)
        assertEquals(false, tracker.deleted)
        assertEquals(true, Wire.toLocal(response.changes.trackers.last()).deleted)
        val event = Wire.toLocal(response.changes.events.single())
        assertEquals(true, event.synced)
        assertEquals("2026-12-19T08:00:00.100Z", Wire.formatTime(event.createdAt))
        assertEquals("tile", event.source)
    }

    @Test
    fun localRowsMapBackToTheRequestFixture() {
        val request = Wire.json.decodeFromString(SyncRequest.serializer(), fixture("sync_request.json"))
        assertEquals(request.trackers, request.trackers.map { Wire.toWire(Wire.toLocal(it)) })
        val events = request.events.map { Wire.toLocal(it) }
        assertEquals(request.events, events.map { Wire.toWire(it) })
    }

    @Test
    fun trackerDeleted_isOmittedWhenFalse_andSentWhenTrue() {
        val live = Wire.json.encodeToString(WireTracker.serializer(), wireTracker("a"))
        assertTrue(!live.contains("deleted"))
        val dead = Wire.json.encodeToString(WireTracker.serializer(), wireTracker("a", deleted = true))
        assertTrue(dead.contains("\"deleted\":true"))
    }

    @Test
    fun timestamps_alwaysHaveThreeFractionDigitsAndZ() {
        assertEquals("2026-12-18T07:15:30.000Z", Wire.formatTime(Wire.parseTime("2026-12-18T07:15:30Z")))
        assertEquals("2026-12-18T07:15:30.120Z", Wire.formatTime(Wire.parseTime("2026-12-18T07:15:30.12Z")))
    }

    @Test(expected = MalformedResponseException::class)
    fun badTimestamp_isMalformed() {
        Wire.parseTime("yesterday")
    }

    @Test(expected = MalformedResponseException::class)
    fun badColor_isMalformed() {
        Wire.parseColor("green")
    }

    @Test
    fun iconFixture_keyIsTheContentHash_andIsAValidIcon() {
        val png = File(dir, "icon_192.png").readBytes()
        val response = Json.parseToJsonElement(fixture("icon_put_response.json")).jsonObject
        assertEquals(CustomIcons.keyFor(png), (response["key"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertTrue(CustomIcons.isCustomKey(CustomIcons.keyFor(png)))
        assertTrue(IconSync.looksLikeIcon(png))
        assertTrue(png.size <= IconSync.MAX_ICON_BYTES)
    }
}
