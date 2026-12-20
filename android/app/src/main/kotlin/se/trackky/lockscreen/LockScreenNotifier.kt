package se.trackky.lockscreen

import android.app.NotificationManager
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import se.trackky.Clock
import se.trackky.data.TrackkyData
import se.trackky.data.WidgetUpdater
import se.trackky.display.TimeFormatter
import timber.log.Timber

/** What the tap handler needs from the notification; [LockScreenNotifier] is the real one. */
interface LockScreenPresenter {
    /** Shows the check mark on [trackerId]'s button; returns a token for [clearChecked]. */
    fun markChecked(trackerId: String): Long

    /** Removes the check mark, unless a newer [markChecked] replaced it. Does not redraw. */
    fun clearChecked(token: Long)

    /** Redraws now (counts, last time, check mark) if the notification is showing. */
    suspend fun refreshNow()
}

/**
 * Posts, updates and removes the lock-screen notification. As a [WidgetUpdater] it keeps a notification that is
 * already showing current after any data change; it never brings back one the user swiped away. [show] does that,
 * and is for app start, boot, and the settings screen.
 */
class LockScreenNotifier(
    context: Context,
    private val data: Lazy<TrackkyData>,
    private val store: LockScreenStore,
    private val clock: Clock,
    formatter: TimeFormatter,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : WidgetUpdater,
    LockScreenPresenter {
    private val appContext = context.applicationContext
    private val factory = LockScreenNotificationFactory(appContext, formatter)
    private val manager = appContext.getSystemService(NotificationManager::class.java)
    private val mutex = Mutex()
    private val lock = Any()
    private var checkedId: String? = null
    private var checkedToken = 0L

    /** Data changed: update the notification if it is showing. */
    override fun refresh() {
        scope.launch { post(onlyIfShown = true) }
    }

    /** Post the notification (or remove it when off, or when no chosen tracker is left). */
    fun show() {
        scope.launch { post(onlyIfShown = false) }
    }

    override suspend fun refreshNow() = post(onlyIfShown = true)

    override fun markChecked(trackerId: String): Long =
        synchronized(lock) {
            checkedId = trackerId
            ++checkedToken
        }

    override fun clearChecked(token: Long) {
        synchronized(lock) { if (token == checkedToken) checkedId = null }
    }

    private suspend fun post(onlyIfShown: Boolean) {
        try {
            mutex.withLock {
                val settings = store.settings.value
                if (!settings.enabled) {
                    manager.cancel(LockScreenNotificationFactory.NOTIFICATION_ID)
                    return
                }
                val checked = synchronized(lock) { checkedId }
                val model = LockScreenModels.load(data.value, settings, clock, checked)
                if (model == null || !manager.areNotificationsEnabled()) {
                    manager.cancel(LockScreenNotificationFactory.NOTIFICATION_ID)
                    return
                }
                if (onlyIfShown && !isShown()) return
                factory.ensureChannel(manager)
                manager.notify(LockScreenNotificationFactory.NOTIFICATION_ID, factory.build(model))
            }
        } catch (e: Exception) {
            Timber.w(e, "lock-screen notification update failed")
        }
    }

    private fun isShown(): Boolean =
        manager.activeNotifications.any { it.id == LockScreenNotificationFactory.NOTIFICATION_ID }
}
