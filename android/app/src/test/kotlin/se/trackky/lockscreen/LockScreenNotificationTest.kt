package se.trackky.lockscreen

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import se.trackky.R
import se.trackky.data.EventSource
import se.trackky.display.TimeFormat
import se.trackky.display.TimeFormatter
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.testTracker
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class LockScreenNotificationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clock = FakeClock(Instant.parse("2026-06-01T12:30:00Z"), ZoneId.of("Europe/Stockholm"))
    private val factory =
        LockScreenNotificationFactory(context, TimeFormatter({ TimeFormat.H24 }, { false }, clock, { Locale.US }))

    private fun button(
        id: String,
        count: Int = 2,
        last: Long? = Instant.parse("2026-06-01T12:32:00Z").toEpochMilli(),
        checked: Boolean = false,
    ) = LockScreenButton(id, "Name $id", "eco", 0xFF1E88E5.toInt(), count, last, checked)

    private fun model(
        n: Int,
        showCounts: Boolean = true,
    ) = LockScreenModel((1..n).map { button("t$it") }, showCounts, ZoneId.of("Europe/Stockholm"))

    private fun apply(views: RemoteViews): ViewGroup = views.apply(context, FrameLayout(context)) as ViewGroup

    private fun row(views: RemoteViews): ViewGroup = apply(views).findViewById(R.id.lockscreen_row)

    private fun texts(root: View): List<TextView> =
        (root as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } }
            ?: listOfNotNull(root as? TextView)

    @Test
    fun channel_isQuietDefaultImportanceWithoutBadge() {
        val manager = context.getSystemService(NotificationManager::class.java)
        factory.ensureChannel(manager)
        val c = manager.getNotificationChannel(LockScreenNotificationFactory.CHANNEL)
        assertEquals("Lock screen buttons", c.name)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, c.importance)
        assertNull(c.sound)
        assertEquals(false, c.shouldVibrate())
        assertEquals(false, c.canShowBadge())
    }

    @Test
    fun notification_isPublicOngoingStatusAndOnlyAlertsOnce() {
        val n = factory.build(model(1))
        assertEquals(Notification.VISIBILITY_PUBLIC, n.visibility)
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals(Notification.CATEGORY_STATUS, n.category)
        assertEquals(LockScreenNotificationFactory.CHANNEL, n.channelId)
        assertNotNull(n.contentIntent)
    }

    @Test
    fun oneAndSixTrackers_makeThatManyButtonsInBothLayouts() {
        for (count in listOf(1, 6)) {
            val m = model(count)
            assertEquals(count, factory.build(m).let { row(factory.views(m, false)).childCount })
            assertEquals(count, row(factory.views(m, true)).childCount)
            val first = row(factory.views(m, false)).getChildAt(0)
            assertEquals("Name t1", first.contentDescription)
        }
    }

    @Test
    fun expandedShowsNameCountAndLastTime_collapsedShowsNoText() {
        val m = model(1)
        assertTrue(texts(row(factory.views(m, false))).isEmpty())
        val shown =
            texts(
                row(factory.views(m, true)),
            ).filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
        assertEquals(listOf("Name t1", "2 today", "last 14:32"), shown)
    }

    @Test
    fun countsHiddenWhenSettingIsOff() {
        val shown =
            texts(row(factory.views(model(2, showCounts = false), true)))
                .filter {
                    it.visibility == View.VISIBLE
                }.map { it.text.toString() }
        assertEquals(listOf("Name t1", "Name t2"), shown)
    }

    @Test
    fun checkedButton_saysItLogged() {
        val m = LockScreenModel(listOf(button("a", checked = true), button("b")), true, ZoneId.of("UTC"))
        val shown = texts(row(factory.views(m, true))).map { it.text.toString() }
        assertTrue("Name a logged" in shown)
    }

    @Test
    fun lastTime_followsTheTimeFormat_inThePhonesZone() {
        val m = model(1)
        val cases =
            listOf(
                Triple(TimeFormat.H24, false, "last 14:32"),
                Triple(TimeFormat.H12, true, "last 2:32 PM"),
                Triple(TimeFormat.PHONE, true, "last 14:32"),
                Triple(TimeFormat.PHONE, false, "last 2:32 PM"),
            )
        for ((setting, phoneIs24, expected) in cases) {
            val f =
                LockScreenNotificationFactory(context, TimeFormatter({ setting }, { phoneIs24 }, clock, { Locale.US }))
            val shown = texts(row(f.views(m, true))).filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
            assertEquals("$setting phone24=$phoneIs24", expected, shown.last())
        }
    }

    @Test
    fun lastTime_usesTheModelsZone() {
        val at = Instant.parse("2026-06-01T12:32:00Z").toEpochMilli()
        val utc = LockScreenModel(listOf(button("a", last = at)), true, ZoneId.of("UTC"))
        assertEquals(
            "last 12:32",
            texts(row(factory.views(utc, true))).last { it.visibility == View.VISIBLE }.text.toString(),
        )
    }

    @Test
    fun model_dropsDeletedAndArchivedTrackers_keepsOrder_andIsNullWhenNoneLeft() =
        runTest {
            val data =
                FakeTrackkyData(
                    clock,
                    listOf(testTracker("a"), testTracker("b", sortOrder = 1), testTracker("c", sortOrder = 2)),
                )
            data.logEvent("b", EventSource.APP)
            val settings = LockScreenSettings(true, listOf("c", "a", "b"))
            assertEquals(
                listOf("c", "a", "b"),
                LockScreenModels.load(data, settings, clock)!!.buttons.map { it.trackerId },
            )
            data.deleteTracker("a")
            data.setArchived("c", true)
            val m = LockScreenModels.load(data, settings, clock)!!
            assertEquals(listOf("b"), m.buttons.map { it.trackerId })
            assertEquals(1, m.buttons.single().count)
            assertNotNull(m.buttons.single().lastMs)
            data.deleteTracker("b")
            assertNull(LockScreenModels.load(data, settings, clock))
        }

    @Test
    fun model_marksTheCheckedButton() =
        runTest {
            val data = FakeTrackkyData(clock, listOf(testTracker("a"), testTracker("b", sortOrder = 1)))
            val m = LockScreenModels.load(data, LockScreenSettings(true, listOf("a", "b")), clock, checkedId = "b")!!
            assertEquals(listOf(false, true), m.buttons.map { it.checked })
        }

    @Test
    fun notifier_postsWhenOn_updatesOnlyWhileShown_andRemovesWhenNoneLeft() =
        runTest {
            val data = FakeTrackkyData(clock, listOf(testTracker("a")))
            val store = InMemoryLockScreenStore(LockScreenSettings(true, listOf("a")))
            val notifier =
                LockScreenNotifier(
                    context,
                    lazy { data },
                    store,
                    clock,
                    TimeFormatter({ TimeFormat.H24 }, { false }),
                    this,
                )
            val manager = context.getSystemService(NotificationManager::class.java)
            val id = LockScreenNotificationFactory.NOTIFICATION_ID

            fun shown() = manager.activeNotifications.any { it.id == id }

            notifier.refreshNow()
            assertTrue("a swiped-away notification is not brought back by a data change", !shown())
            notifier.show()
            testScheduler.advanceUntilIdle()
            assertTrue(shown())
            data.deleteTracker("a")
            notifier.refreshNow()
            assertTrue("none left removes it", !shown())
        }

    @Test
    fun notifier_removesNotificationWhenSwitchedOff() =
        runTest {
            val data = FakeTrackkyData(clock, listOf(testTracker("a")))
            val store = InMemoryLockScreenStore(LockScreenSettings(true, listOf("a")))
            val notifier =
                LockScreenNotifier(
                    context,
                    lazy { data },
                    store,
                    clock,
                    TimeFormatter({ TimeFormat.H24 }, { false }),
                    this,
                )
            val manager = context.getSystemService(NotificationManager::class.java)
            notifier.show()
            testScheduler.advanceUntilIdle()
            assertEquals(1, manager.activeNotifications.size)
            store.update { it.copy(enabled = false) }
            notifier.refreshNow()
            assertEquals(0, manager.activeNotifications.size)
        }
}
