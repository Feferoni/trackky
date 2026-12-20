package se.trackky.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import se.trackky.R
import se.trackky.TrackkyApp
import timber.log.Timber
import java.util.concurrent.TimeUnit

/**
 * Schedules sync. Two unique work names (periodic, one-off); the [SyncRunner] mutex covers the overlap
 * between the two.
 */
class SyncScheduler(
    private val workManager: Lazy<WorkManager>,
) {
    /** Settings changed: schedule the periodic sync when on, cancel everything when off. */
    fun settingsChanged(
        enabled: Boolean,
        interval: SyncInterval = SyncInterval.DEFAULT,
    ) {
        if (enabled) {
            applyInterval(interval)
            requestSync(ExistingWorkPolicy.REPLACE)
        } else {
            workManager.value.cancelUniqueWork(PERIODIC)
            workManager.value.cancelUniqueWork(ONE_OFF)
        }
    }

    /** Process start: only touches WorkManager when sync is on. */
    fun onAppStart(
        enabled: Boolean,
        interval: SyncInterval = SyncInterval.DEFAULT,
    ) {
        if (enabled) {
            applyInterval(interval)
            requestSync(ExistingWorkPolicy.KEEP)
        }
    }

    /** After a local write: expedited, runs as normal work if the expedited quota is used up. */
    fun requestSync(policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val request =
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
        workManager.value.enqueueUniqueWork(ONE_OFF, policy, request)
    }

    /** The interval changed: only the periodic work is touched (no extra sync). Does nothing while sync is off. */
    fun intervalChanged(
        enabled: Boolean,
        interval: SyncInterval,
    ) {
        if (enabled) applyInterval(interval)
    }

    /** Manual only cancels the periodic work; any other choice (re)schedules it, replacing the old period. */
    private fun applyInterval(interval: SyncInterval) {
        val minutes = interval.minutes
        if (minutes == null) workManager.value.cancelUniqueWork(PERIODIC) else ensurePeriodic(minutes)
    }

    private fun ensurePeriodic(minutes: Long) {
        val request =
            PeriodicWorkRequestBuilder<SyncWorker>(minutes, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
        workManager.value.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    companion object {
        const val PERIODIC = "trackky-sync-periodic"
        const val ONE_OFF = "trackky-sync-now"
        const val BACKOFF_SECONDS = 30L
    }
}

/**
 * Runs one scheduled sync. Transient failures (network, 5xx, 429) retry with exponential backoff, up to
 * [MAX_ATTEMPTS] runs of the same request; auth, TLS, config and bad-request errors do not retry (the
 * first three also block later scheduled runs until the settings change, see [SyncRunner]).
 */
class SyncWorker internal constructor(
    context: Context,
    params: WorkerParameters,
    private val runnerOverride: SyncRunner?,
) : CoroutineWorker(context, params) {
    constructor(context: Context, params: WorkerParameters) : this(context, params, null)

    override suspend fun doWork(): Result {
        val runner = runnerOverride ?: (applicationContext as TrackkyApp).container.sync.runner
        return when (val outcome = runner.runScheduled()) {
            is RunOutcome.Skipped -> {
                Timber.i("sync skipped: %s", outcome.reason)
                Result.success()
            }

            is RunOutcome.Done -> {
                when (val r = outcome.result) {
                    is SyncResult.Success -> {
                        Result.success()
                    }

                    is SyncResult.Failure -> {
                        if (r.kind.retryable && runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
                    }
                }
            }
        }
    }

    /** Needed for expedited work below Android 12. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                applicationContext.getString(R.string.sync_channel_name),
                NotificationManager.IMPORTANCE_MIN,
            ),
        )
        val notification =
            NotificationCompat
                .Builder(applicationContext, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(applicationContext.getString(R.string.sync_notification_title))
                .setOngoing(true)
                .build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private companion object {
        const val MAX_ATTEMPTS = 5
        const val CHANNEL = "sync"
        const val NOTIFICATION_ID = 4010
    }
}
