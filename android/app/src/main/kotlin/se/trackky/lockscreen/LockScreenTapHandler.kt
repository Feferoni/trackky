package se.trackky.lockscreen

import kotlinx.coroutines.delay
import se.trackky.data.EventSource
import se.trackky.data.TrackkyData
import timber.log.Timber

/** Logs a lock-screen button tap through the same repository path as tile and widget taps. */
class LockScreenTapHandler(
    private val data: TrackkyData,
    private val presenter: LockScreenPresenter,
    private val checkMs: Long = CHECK_MS,
) {
    /**
     * Logs one event with source `notification` for a live tracker, shows the check mark on its button for
     * [checkMs], then removes it. An unknown, archived or deleted id logs nothing and only refreshes.
     * Returns whether an event was logged. Repeated taps are separate events; there is no debounce.
     */
    suspend fun onTap(trackerId: String): Boolean {
        val tracker = data.tracker(trackerId)
        if (tracker == null || tracker.archived) {
            Timber.w("lock-screen tap ignored, tracker removed tracker=%s", trackerId)
            presenter.refreshNow()
            return false
        }
        val token = presenter.markChecked(trackerId)
        try {
            data.logEvent(trackerId, EventSource.NOTIFICATION)
        } catch (e: IllegalArgumentException) {
            Timber.w(e, "lock-screen tap for unknown tracker=%s", trackerId)
            presenter.clearChecked(token)
            presenter.refreshNow()
            return false
        }
        Timber.i("lock-screen tap logged tracker=%s source=notification", trackerId)
        presenter.refreshNow()
        delay(checkMs)
        presenter.clearChecked(token)
        presenter.refreshNow()
        return true
    }

    companion object {
        const val CHECK_MS = 2_000L
    }
}
