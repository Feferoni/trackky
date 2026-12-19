package se.trackky.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import se.trackky.Clock
import se.trackky.TrackkyApp
import java.time.Duration

/**
 * Makes the widget redraw just after local midnight so "today" counts reset. Uses WorkManager, which
 * is inexact, survives reboots and needs no exact-alarm permission. Each run schedules the next one.
 */
object MidnightScheduler {
    const val WORK_NAME = "widget-midnight"

    /** Slack after midnight so the new local day has certainly started. */
    private val GRACE: Duration = Duration.ofSeconds(5)

    /** Time from now until the next local midnight in the clock's zone, plus a small grace. */
    fun delayUntilNextMidnight(clock: Clock): Duration {
        val zone = clock.zone()
        val now = clock.now()
        val next =
            now
                .atZone(zone)
                .toLocalDate()
                .plusDays(1)
                .atStartOfDay(zone)
                .toInstant()
        return Duration.between(now, next).plus(GRACE)
    }

    fun schedule(
        context: Context,
        clock: Clock,
    ) {
        val request =
            OneTimeWorkRequestBuilder<MidnightWorker>()
                .setInitialDelay(delayUntilNextMidnight(clock))
                .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }
}

class MidnightWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as TrackkyApp).container
        TrackkyWidget().updateAll(applicationContext)
        MidnightScheduler.schedule(applicationContext, container.clock)
        return Result.success()
    }
}
