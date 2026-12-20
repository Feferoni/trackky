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
import se.trackky.sync.SyncServices
import se.trackky.tile.InMemoryTileSlotStore
import se.trackky.tile.TileSlotStore
import se.trackky.ui.history.HistoryRoute
import se.trackky.ui.main.MainRoute
import se.trackky.ui.settings.SettingsDeps
import se.trackky.ui.settings.SettingsLinks
import se.trackky.ui.settings.SettingsRequest
import se.trackky.ui.settings.SettingsRoot
import se.trackky.ui.trackers.TrackerEditRoute
import timber.log.Timber

object Routes {
    const val MAIN = "main"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
    const val SETTINGS_PATTERN = "settings?tab={tab}"
    const val TRACKER_EDIT = "trackers/edit?id={id}"
    const val ID_ARG = "id"
    const val TAB_ARG = "tab"

    /** Accepted from outside (the tile's "open tile settings"): lands on Settings → Display → Tiles. */
    const val TILES = "tiles"

    /** The editor for [trackerId], or for a new tracker when null. */
    fun editTracker(trackerId: String? = null): String =
        if (trackerId == null) "trackers/edit" else "trackers/edit?id=$trackerId"

    /** Settings opened at [key]: an area, a section or an old tab key (see [SettingsLinks]). */
    fun settings(key: String): String = "settings?tab=$key"
}

/** Routes an external caller (a tile, the setup wizard) may ask MainActivity to open: the Settings link keys. */
internal val knownRoutes: Set<String> = SettingsLinks.keys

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
    val settingsDeps =
        remember(data, tileSlots, onTilesChanged, diagnostics, sync, clock, lockScreen, display, timeFormatter) {
            SettingsDeps(
                data,
                tileSlots,
                onTilesChanged,
                diagnostics,
                sync,
                clock,
                lockScreen,
                display,
                timeFormatter,
            ) { id -> nav.navigate(Routes.editTracker(id)) }
        }
    LaunchedEffect(openRoute) {
        if (openRoute != null && openRoute in knownRoutes) {
            Timber.d("Open route: %s", openRoute)
            nav.navigate(Routes.settings(openRoute)) {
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
                val key = entry.arguments?.getString(Routes.TAB_ARG)
                val request = key?.let { k -> SettingsLinks.resolve(k)?.let { SettingsRequest(k, it) } }
                SettingsRoot(settingsDeps, request)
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
                    currency = display.timeFormats.currency,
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
