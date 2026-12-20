package se.trackky.ui.nav

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import se.trackky.AppContainer
import se.trackky.Clock
import se.trackky.R
import se.trackky.SystemClock
import se.trackky.data.TrackkyData
import se.trackky.diagnostics.DiagnosticsSource
import se.trackky.diagnostics.EmptyDiagnostics
import se.trackky.display.DisplayServices
import se.trackky.display.InMemoryTimeFormatStore
import se.trackky.display.LocalTimeFormatter
import se.trackky.display.TimeFormatter
import se.trackky.lockscreen.FakeNotificationPermission
import se.trackky.lockscreen.InMemoryLockScreenStore
import se.trackky.lockscreen.LockScreenServices
import se.trackky.lockscreen.LockScreenSettingsRoute
import se.trackky.sync.SyncServices
import se.trackky.tile.InMemoryTileSlotStore
import se.trackky.tile.TileSettingsRoute
import se.trackky.tile.TileSlotStore
import se.trackky.ui.diagnostics.DiagnosticsRoute
import se.trackky.ui.history.HistoryRoute
import se.trackky.ui.main.MainRoute
import se.trackky.ui.settings.DisplaySettingsRoute
import se.trackky.ui.settings.SettingsRoute
import se.trackky.ui.settings.SettingsTab
import se.trackky.ui.settings.SettingsTabs
import se.trackky.ui.trackers.TrackerEditRoute
import se.trackky.ui.trackers.TrackerListRoute
import timber.log.Timber

object Routes {
    const val MAIN = "main"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
    const val SETTINGS_PATTERN = "settings?tab={tab}"
    const val TRACKER_EDIT = "trackers/edit?id={id}"
    const val ID_ARG = "id"
    const val TAB_ARG = "tab"

    /** Accepted from outside (the tile's "open tile settings"): lands on Settings -> Tiles. */
    const val TILES = "tiles"

    /** The editor for [trackerId], or for a new tracker when null. */
    fun editTracker(trackerId: String? = null): String =
        if (trackerId == null) "trackers/edit" else "trackers/edit?id=$trackerId"

    fun settings(tab: SettingsTab): String = "settings?tab=${tab.key}"
}

/** Routes an external caller (a tile) may ask MainActivity to open, and the Settings tab each one lands on. */
internal val knownRoutes: Map<String, SettingsTab> = mapOf(Routes.TILES to SettingsTab.TILES)

/** An entry of the bottom navigation bar. */
data class BottomDestination(
    val route: String,
    @StringRes val label: Int,
    @DrawableRes val icon: Int,
)

val bottomDestinations: List<BottomDestination> =
    listOf(
        BottomDestination(Routes.MAIN, R.string.nav_home, R.drawable.ic_ui_home),
        BottomDestination(Routes.HISTORY, R.string.nav_history, R.drawable.ic_ui_history),
        BottomDestination(Routes.SETTINGS, R.string.nav_settings, R.drawable.ic_ui_settings),
    )

@Composable
fun TrackkyNavHost(
    container: AppContainer,
    openRoute: String? = null,
    onRouteHandled: () -> Unit = {},
) = TrackkyNavHost(
    container.repository,
    container.tileSlots,
    { container.widgetUpdater.refresh() },
    openRoute,
    onRouteHandled,
    container.diagnostics,
    container.sync,
    container.clock,
    container.lockScreenServices,
    container.displayServices,
)

@Composable
fun TrackkyNavHost(
    data: TrackkyData,
    tileSlots: TileSlotStore = remember { InMemoryTileSlotStore() },
    onTilesChanged: () -> Unit = {},
    openRoute: String? = null,
    onRouteHandled: () -> Unit = {},
    diagnostics: DiagnosticsSource = remember { EmptyDiagnostics },
    sync: SyncServices? = null,
    clock: Clock = SystemClock,
    lockScreen: LockScreenServices =
        remember { LockScreenServices(InMemoryLockScreenStore(), FakeNotificationPermission()) },
    display: DisplayServices = remember { DisplayServices(InMemoryTimeFormatStore(), { false }) },
) {
    val timeFormat by display.timeFormats.format.collectAsState()
    // Bumped when the app comes back, so a change of Android's 24-hour switch shows without a restart.
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumes++ }
    val timeFormatter =
        remember(timeFormat, resumes, display, clock) { TimeFormatter({ timeFormat }, display.phoneIs24, clock) }
    CompositionLocalProvider(LocalTimeFormatter provides timeFormatter) {
        TrackkyNavGraph(
            data,
            tileSlots,
            onTilesChanged,
            openRoute,
            onRouteHandled,
            diagnostics,
            sync,
            clock,
            lockScreen,
            display,
            timeFormatter,
        )
    }
}

@Composable
private fun TrackkyNavGraph(
    data: TrackkyData,
    tileSlots: TileSlotStore,
    onTilesChanged: () -> Unit,
    openRoute: String?,
    onRouteHandled: () -> Unit,
    diagnostics: DiagnosticsSource,
    sync: SyncServices?,
    clock: Clock,
    lockScreen: LockScreenServices,
    display: DisplayServices,
    timeFormatter: TimeFormatter,
) {
    val nav = rememberNavController()
    LaunchedEffect(openRoute) {
        val tab = knownRoutes[openRoute]
        if (tab != null) {
            Timber.d("Open route: %s", openRoute)
            nav.navigate(Routes.settings(tab)) {
                popUpTo(nav.graph.findStartDestination().id)
                launchSingleTop = true
            }
        } else if (openRoute != null) {
            Timber.d("Ignored unknown route")
        }
        if (openRoute != null) onRouteHandled()
    }
    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val showBar =
        currentRoute == Routes.MAIN || currentRoute == Routes.HISTORY || currentRoute == Routes.SETTINGS_PATTERN
    Scaffold(
        bottomBar = { if (showBar) TrackkyBottomBar(currentRoute) { navigateTopLevel(nav, it) } },
    ) { inner ->
        NavHost(
            navController = nav,
            startDestination = Routes.MAIN,
            modifier = Modifier.padding(inner).consumeWindowInsets(inner),
        ) {
            composable(Routes.MAIN) {
                MainRoute(data = data, onNavigate = { route -> nav.navigate(route) })
            }
            composable(Routes.HISTORY) { HistoryRoute(data, clock) }
            composable(
                Routes.SETTINGS_PATTERN,
                arguments =
                    listOf(
                        navArgument(Routes.TAB_ARG) {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    ),
            ) { entry ->
                val initial = SettingsTab.fromKey(entry.arguments?.getString(Routes.TAB_ARG))
                SettingsTabs(initial) { tab ->
                    when (tab) {
                        SettingsTab.TRACKERS -> {
                            TrackerListRoute(
                                data = data,
                                onEdit = { id -> nav.navigate(Routes.editTracker(id)) },
                            )
                        }

                        SettingsTab.TILES -> {
                            TileSettingsRoute(data, tileSlots, onChanged = onTilesChanged)
                        }

                        SettingsTab.LOCKSCREEN -> {
                            LockScreenSettingsRoute(data, lockScreen)
                        }

                        SettingsTab.DISPLAY -> {
                            DisplaySettingsRoute(display)
                        }

                        SettingsTab.SYNC -> {
                            if (sync != null) {
                                SettingsRoute(sync, timeFormatter)
                            } else {
                                Text(stringResource(R.string.settings_sync_unavailable), Modifier.padding(16.dp))
                            }
                        }

                        SettingsTab.DIAGNOSTICS -> {
                            DiagnosticsRoute(diagnostics)
                        }
                    }
                }
            }
            composable(
                Routes.TRACKER_EDIT,
                arguments =
                    listOf(
                        navArgument(Routes.ID_ARG) {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    ),
            ) { entry ->
                TrackerEditRoute(
                    data = data,
                    trackerId = entry.arguments?.getString(Routes.ID_ARG),
                    onDone = { nav.popBackStack() },
                )
            }
        }
    }
}

private fun navigateTopLevel(
    nav: NavController,
    route: String,
) {
    Timber.d("Navigate: %s", route)
    nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
private fun TrackkyBottomBar(
    currentRoute: String?,
    onSelect: (String) -> Unit,
) {
    NavigationBar {
        bottomDestinations.forEach { dest ->
            val selectedRoute = if (dest.route == Routes.SETTINGS) Routes.SETTINGS_PATTERN else dest.route
            NavigationBarItem(
                selected = currentRoute == selectedRoute,
                onClick = { onSelect(dest.route) },
                icon = { Icon(painterResource(dest.icon), contentDescription = null) },
                label = { Text(stringResource(dest.label)) },
                modifier = Modifier.testTag("nav_${dest.route}"),
            )
        }
    }
}
