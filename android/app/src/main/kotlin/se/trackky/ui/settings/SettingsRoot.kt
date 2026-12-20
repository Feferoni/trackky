package se.trackky.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import se.trackky.BuildConfig
import se.trackky.Clock
import se.trackky.R
import se.trackky.data.TrackkyData
import se.trackky.diagnostics.DiagnosticsSource
import se.trackky.display.DisplayServices
import se.trackky.display.TimeFormatter
import se.trackky.lockscreen.LockScreenServices
import se.trackky.sync.SyncServices
import se.trackky.tile.TileSlotStore
import se.trackky.ui.diagnostics.DiagnosticsRoute
import se.trackky.ui.trackers.TrackerListRoute
import java.time.Duration
import java.time.Instant

/** Everything the Settings areas work with, wired once by the navigation host. */
class SettingsDeps(
    val data: TrackkyData,
    val tileSlots: TileSlotStore,
    val onTilesChanged: () -> Unit,
    val diagnostics: DiagnosticsSource,
    val sync: SyncServices?,
    val clock: Clock,
    val lockScreen: LockScreenServices,
    val display: DisplayServices,
    val timeFormatter: TimeFormatter,
    val onEditTracker: (String?) -> Unit,
)

/** The Settings screen: the host with the four areas' pages. */
@Composable
fun SettingsRoot(
    deps: SettingsDeps,
    request: SettingsRequest?,
) {
    val layout by deps.display.timeFormats.layout
        .collectAsState()
    SettingsHost(
        layout = layout,
        request = request,
        summary = { area -> areaSummary(area, deps) },
        content = { area ->
            when (area) {
                SettingsArea.TRACKERS -> {
                    TrackerListRoute(
                        data = deps.data,
                        onEdit = { id -> deps.onEditTracker(id) },
                        onNew = { deps.onEditTracker(null) },
                    )
                }

                SettingsArea.DISPLAY -> {
                    DisplayArea(deps.data, deps.tileSlots, deps.onTilesChanged, deps.lockScreen, deps.display)
                }

                SettingsArea.CONNECTION -> {
                    if (deps.sync != null) {
                        SettingsRoute(deps.sync, deps.timeFormatter)
                    } else {
                        SettingsPage(SettingsArea.CONNECTION) {
                            Text(stringResource(R.string.settings_sync_unavailable), Modifier.padding(vertical = 16.dp))
                        }
                    }
                }

                SettingsArea.INFO -> {
                    DiagnosticsRoute(deps.diagnostics)
                }
            }
        },
    )
}

@Composable
private fun areaSummary(
    area: SettingsArea,
    deps: SettingsDeps,
): String =
    when (area) {
        SettingsArea.TRACKERS -> {
            val all by deps.data.allTrackers().collectAsState(emptyList())
            val hidden = all.count { it.archived }
            val active = all.size - hidden
            stringResource(
                R.string.settings_summary_trackers,
                pluralStringResource(R.plurals.settings_summary_active, active, active),
                pluralStringResource(R.plurals.settings_summary_hidden, hidden, hidden),
            )
        }

        SettingsArea.DISPLAY -> {
            stringResource(R.string.settings_summary_display)
        }

        SettingsArea.CONNECTION -> {
            val sync = deps.sync
            if (sync == null) {
                stringResource(R.string.settings_summary_not_set_up)
            } else {
                val prefs by sync.prefs.state.collectAsState()
                val summary =
                    connectionSummary(
                        prefs.settings.address,
                        prefs.settings.enabled,
                        prefs.lastSuccessEpochMs?.let { Instant.ofEpochMilli(it) },
                        deps.clock.now(),
                    )
                when (summary) {
                    ConnectionSummary.NotSetUp -> stringResource(R.string.settings_summary_not_set_up)
                    ConnectionSummary.SyncOff -> stringResource(R.string.settings_summary_sync_off)
                    ConnectionSummary.NotSyncedYet -> stringResource(R.string.settings_summary_not_synced)
                    ConnectionSummary.JustNow -> stringResource(R.string.settings_summary_synced_now)
                    is ConnectionSummary.Minutes -> stringResource(R.string.settings_summary_synced_min, summary.count)
                    is ConnectionSummary.Hours -> stringResource(R.string.settings_summary_synced_hours, summary.count)
                    is ConnectionSummary.Days -> stringResource(R.string.settings_summary_synced_days, summary.count)
                }
            }
        }

        SettingsArea.INFO -> {
            stringResource(R.string.settings_summary_info, BuildConfig.VERSION_NAME)
        }
    }

/** What the Connection row of the list says. */
sealed interface ConnectionSummary {
    data object NotSetUp : ConnectionSummary

    data object SyncOff : ConnectionSummary

    data object NotSyncedYet : ConnectionSummary

    data object JustNow : ConnectionSummary

    data class Minutes(
        val count: Long,
    ) : ConnectionSummary

    data class Hours(
        val count: Long,
    ) : ConnectionSummary

    data class Days(
        val count: Long,
    ) : ConnectionSummary
}

/** "Not set up" without an address, "Sync off" when switched off, otherwise how long ago the last sync worked. */
fun connectionSummary(
    address: String,
    enabled: Boolean,
    lastSuccess: Instant?,
    now: Instant,
): ConnectionSummary {
    if (address.isBlank()) return ConnectionSummary.NotSetUp
    if (!enabled) return ConnectionSummary.SyncOff
    if (lastSuccess == null) return ConnectionSummary.NotSyncedYet
    val ago = Duration.between(lastSuccess, now)
    return when {
        ago < Duration.ofMinutes(1) -> ConnectionSummary.JustNow
        ago < Duration.ofHours(1) -> ConnectionSummary.Minutes(ago.toMinutes())
        ago < Duration.ofDays(1) -> ConnectionSummary.Hours(ago.toHours())
        else -> ConnectionSummary.Days(ago.toDays())
    }
}
