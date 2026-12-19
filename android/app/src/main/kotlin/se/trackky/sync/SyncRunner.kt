package se.trackky.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import se.trackky.data.WidgetUpdater

sealed interface RunOutcome {
    data class Skipped(
        val reason: String,
    ) : RunOutcome

    data class Done(
        val result: SyncResult,
    ) : RunOutcome
}

/**
 * The one entry point for running a sync. A mutex guarantees that scheduled work, "Sync now" and a
 * one-off after a tap never overlap, on top of WorkManager's unique work names.
 */
class SyncRunner(
    private val engine: SyncEngine,
    private val prefs: SyncPrefs,
    private val localNetwork: LocalNetworkAccess,
) {
    private val mutex = Mutex()

    /** Lifts a block caused by the missing local network permission once it is granted. True if it lifted one. */
    fun liftPermissionBlock(): Boolean {
        if (prefs.state.value.blockedReason != ErrorKind.PERMISSION.wireName || !localNetwork.isGranted()) return false
        prefs.setBlocked(null)
        return true
    }

    /** For WorkManager: does nothing while sync is off or blocked by an auth/TLS/config/permission error. */
    suspend fun runScheduled(): RunOutcome =
        mutex.withLock {
            liftPermissionBlock()
            val state = prefs.state.value
            when {
                !state.settings.enabled -> RunOutcome.Skipped("sync is off")
                state.blockedReason != null -> RunOutcome.Skipped("blocked: ${state.blockedReason}")
                else -> RunOutcome.Done(engine.run())
            }
        }

    /** For the "Sync now" button: tries even when blocked (the user may have fixed the cause). */
    suspend fun runManual(): RunOutcome =
        mutex.withLock {
            if (!prefs.state.value.settings.enabled) {
                RunOutcome.Skipped(
                    "sync is off",
                )
            } else {
                RunOutcome.Done(engine.run())
            }
        }
}

/** Asks for a sync after a local write; [WidgetUpdater] is the hook the repository already calls. */
class SyncTrigger(
    private val prefs: SyncPrefs,
    private val scheduler: SyncScheduler,
) : WidgetUpdater {
    override fun refresh() {
        val state = prefs.state.value
        if (state.settings.enabled && state.blockedReason == null) scheduler.requestSync()
    }
}
