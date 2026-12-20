package se.trackky.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SettingsAreasTest {
    @Test
    fun theFourAreas_areInOrder_andTheDefaultIsTrackers() {
        assertEquals(listOf("trackers", "display", "connection", "info"), SettingsArea.entries.map { it.key })
        assertEquals(SettingsArea.TRACKERS, SettingsArea.DEFAULT)
    }

    @Test
    fun sections_areGroupedInTheAgreedOrder() {
        val byArea = SettingsSection.entries.groupBy({ it.area }, { it.key })
        assertEquals(listOf("active", "hidden"), byArea[SettingsArea.TRACKERS])
        assertEquals(listOf("general", "lockscreen", "tiles"), byArea[SettingsArea.DISPLAY])
        assertEquals(listOf("connection_info", "connection_sync"), byArea[SettingsArea.CONNECTION])
        assertEquals(listOf("app_info", "logs"), byArea[SettingsArea.INFO])
        assertEquals(
            listOf("active", "general", "connection_info", "app_info"),
            SettingsSection.entries.filter { it.isFirst }.map { it.key },
        )
    }

    @Test
    fun everyKnownKey_resolvesToItsAreaAndSection() {
        val table =
            mapOf(
                // The six old tab keys.
                "trackers" to SettingsTarget(SettingsArea.TRACKERS, null),
                "tiles" to SettingsTarget(SettingsArea.DISPLAY, SettingsSection.TILES),
                "lockscreen" to SettingsTarget(SettingsArea.DISPLAY, SettingsSection.LOCKSCREEN),
                "display" to SettingsTarget(SettingsArea.DISPLAY, SettingsSection.GENERAL),
                "sync" to SettingsTarget(SettingsArea.CONNECTION, SettingsSection.CONNECTION_INFO),
                "diagnostics" to SettingsTarget(SettingsArea.INFO, null),
                // The new area keys.
                "connection" to SettingsTarget(SettingsArea.CONNECTION, null),
                "info" to SettingsTarget(SettingsArea.INFO, null),
                // The new section keys (what setup sends, among others).
                "connection_info" to SettingsTarget(SettingsArea.CONNECTION, SettingsSection.CONNECTION_INFO),
                "connection_sync" to SettingsTarget(SettingsArea.CONNECTION, SettingsSection.SYNC),
                "app_info" to SettingsTarget(SettingsArea.INFO, SettingsSection.APP_INFO),
                "logs" to SettingsTarget(SettingsArea.INFO, SettingsSection.LOGS),
                "hidden" to SettingsTarget(SettingsArea.TRACKERS, SettingsSection.HIDDEN),
            )
        table.forEach { (key, target) -> assertEquals(key, target, SettingsLinks.resolve(key)) }
        assertTrue(SettingsLinks.keys.containsAll(table.keys))
    }

    @Test
    fun unknownOrMissingKeys_resolveToNothing() {
        assertNull(SettingsLinks.resolve("diagnostics-evil"))
        assertNull(SettingsLinks.resolve(""))
        assertNull(SettingsLinks.resolve(null))
        assertFalse("diagnostics-evil" in SettingsLinks.keys)
    }

    private val now = Instant.parse("2026-12-19T12:00:00Z")

    @Test
    fun connectionSummary_saysNotSetUpFirst_thenOff_thenHowLongAgo() {
        fun at(secondsAgo: Long) = now.minusSeconds(secondsAgo)
        assertEquals(ConnectionSummary.NotSetUp, connectionSummary("", true, at(10), now))
        assertEquals(ConnectionSummary.NotSetUp, connectionSummary("  ", false, null, now))
        assertEquals(ConnectionSummary.SyncOff, connectionSummary("https://h", false, at(10), now))
        assertEquals(ConnectionSummary.NotSyncedYet, connectionSummary("https://h", true, null, now))
        assertEquals(ConnectionSummary.JustNow, connectionSummary("https://h", true, at(59), now))
        assertEquals(ConnectionSummary.Minutes(1), connectionSummary("https://h", true, at(60), now))
        assertEquals(ConnectionSummary.Minutes(2), connectionSummary("https://h", true, at(150), now))
        assertEquals(ConnectionSummary.Hours(1), connectionSummary("https://h", true, at(3_600), now))
        assertEquals(ConnectionSummary.Hours(23), connectionSummary("https://h", true, at(23 * 3_600L + 5), now))
        assertEquals(ConnectionSummary.Days(1), connectionSummary("https://h", true, at(86_400), now))
        // A clock that went backwards must not crash or show a negative age.
        assertEquals(ConnectionSummary.JustNow, connectionSummary("https://h", true, now.plusSeconds(500), now))
    }
}
