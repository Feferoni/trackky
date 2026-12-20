package se.trackky.lockscreen

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import se.trackky.FakeClock
import se.trackky.data.EventSource
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.testTracker
import java.time.Instant
import java.time.ZoneId

private class FakePresenter : LockScreenPresenter {
    val calls = mutableListOf<String>()
    private var token = 0L
    var checked: String? = null

    override fun markChecked(trackerId: String): Long {
        calls += "check:$trackerId"
        checked = trackerId
        return ++token
    }

    override fun clearChecked(token: Long) {
        calls += "clear"
        if (token == this.token) checked = null
    }

    override suspend fun refreshNow() {
        calls += "refresh:${checked ?: "-"}"
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LockScreenTapHandlerTest {
    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val data = FakeTrackkyData(clock, listOf(testTracker("a"), testTracker("b", sortOrder = 1)))
    private val presenter = FakePresenter()
    private val handler = LockScreenTapHandler(data, presenter)

    @Test
    fun tap_logsOneEventWithSourceNotification_showsCheckThenClearsIt() =
        runTest {
            assertTrue(handler.onTap("a"))
            assertEquals(listOf("notification"), data.events.value.map { it.source })
            assertEquals(
                EventSource.NOTIFICATION.wireName,
                data.events.value
                    .single()
                    .source,
            )
            assertEquals(listOf("check:a", "refresh:a", "clear", "refresh:-"), presenter.calls)
            assertEquals(LockScreenTapHandler.CHECK_MS, currentTime)
        }

    @Test
    fun doubleTap_logsTwoEvents() =
        runTest {
            handler.onTap("a")
            handler.onTap("a")
            assertEquals(2, data.events.value.size)
        }

    @Test
    fun unknownOrDeletedId_logsNothing_andOnlyRefreshes() =
        runTest {
            assertFalse(handler.onTap("nope"))
            data.deleteTracker("b")
            assertFalse(handler.onTap("b"))
            assertTrue(data.events.value.isEmpty())
            assertEquals(listOf("refresh:-", "refresh:-"), presenter.calls)
        }

    @Test
    fun archivedId_logsNothing() =
        runTest {
            data.setArchived("a", true)
            assertFalse(handler.onTap("a"))
            assertTrue(data.events.value.isEmpty())
        }
}

@RunWith(RobolectricTestRunner::class)
class LockScreenIntentsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun tapIntent_isExplicit_notExportedAction_andCarriesTheId() {
        val i = LockScreenIntents.tapIntent(context, "abc")
        assertEquals(LockScreenTapReceiver::class.java.name, i.component!!.className)
        assertEquals(context.packageName, i.component!!.packageName)
        assertEquals("abc", i.getStringExtra(LockScreenIntents.EXTRA_TRACKER_ID))
        assertEquals(LockScreenIntents.ACTION_TAP, i.action)
    }

    @Test
    fun pendingIntents_areImmutableAndDistinctPerTracker() {
        val a = LockScreenIntents.tapPendingIntent(context, "a")
        val b = LockScreenIntents.tapPendingIntent(context, "b")
        for (pi in listOf(a, b, LockScreenIntents.openAppPendingIntent(context))) {
            assertTrue(shadowOf(pi).flags and PendingIntent.FLAG_IMMUTABLE != 0)
        }
        assertTrue(shadowOf(a).isBroadcast)
        assertEquals("a", shadowOf(a).savedIntent.getStringExtra(LockScreenIntents.EXTRA_TRACKER_ID))
        assertEquals("b", shadowOf(b).savedIntent.getStringExtra(LockScreenIntents.EXTRA_TRACKER_ID))
        assertTrue(a != b)
        assertNotNull(shadowOf(a).savedIntent.component)
    }
}

class LockScreenBootTest {
    private fun run(
        action: String?,
        enabled: Boolean,
    ): Int {
        var shown = 0
        LockScreenBoot.handle(action, InMemoryLockScreenStore(LockScreenSettings(enabled, listOf("a"))), { shown++ })
        return shown
    }

    @Test
    fun bootAndUpdate_repostWhenOn() {
        assertEquals(1, run(Intent.ACTION_BOOT_COMPLETED, true))
        assertEquals(1, run(Intent.ACTION_MY_PACKAGE_REPLACED, true))
    }

    @Test
    fun doesNothingWhenOff() {
        assertEquals(0, run(Intent.ACTION_BOOT_COMPLETED, false))
        assertEquals(0, run(Intent.ACTION_MY_PACKAGE_REPLACED, false))
    }

    @Test
    fun ignoresOtherActions() {
        assertEquals(0, run(Intent.ACTION_USER_PRESENT, true))
        assertEquals(0, run(null, true))
    }
}
