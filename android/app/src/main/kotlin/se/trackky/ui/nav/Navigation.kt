package se.trackky.ui.nav

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import se.trackky.AppContainer
import se.trackky.R
import se.trackky.data.TrackkyData
import se.trackky.ui.main.MainRoute
import se.trackky.ui.trackers.TrackerEditRoute
import se.trackky.ui.trackers.TrackerListRoute

object Routes {
    const val MAIN = "main"
    const val TRACKERS = "trackers"
    const val TRACKER_EDIT = "trackers/edit?id={id}"
    const val ID_ARG = "id"

    /** The editor for [trackerId], or for a new tracker when null. */
    fun editTracker(trackerId: String? = null): String =
        if (trackerId == null) "trackers/edit" else "trackers/edit?id=$trackerId"
}

/** A screen reachable from the top bar's overflow menu. */
data class OverflowEntry(
    val route: String,
    @StringRes val label: Int,
)

/**
 * Screens listed in the main screen's overflow menu. Later tasks (settings and sync, diagnostics) add
 * an entry here together with their `composable(...)` in [TrackkyNavHost]. The menu is only shown when
 * this list is not empty, so there are never dead items.
 */
val overflowEntries: List<OverflowEntry> =
    listOf(
        OverflowEntry(Routes.TRACKERS, R.string.trackers_title),
    )

@Composable
fun TrackkyNavHost(container: AppContainer) = TrackkyNavHost(container.repository)

@Composable
fun TrackkyNavHost(
    data: TrackkyData,
    entries: List<OverflowEntry> = overflowEntries,
) {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = Routes.MAIN) {
        composable(Routes.MAIN) {
            MainRoute(
                data = data,
                overflowEntries = entries,
                onNavigate = { route -> nav.navigate(route) },
            )
        }
        composable(Routes.TRACKERS) {
            TrackerListRoute(
                data = data,
                onBack = { nav.popBackStack() },
                onNew = { nav.navigate(Routes.editTracker()) },
                onEdit = { id -> nav.navigate(Routes.editTracker(id)) },
            )
        }
        composable(
            Routes.TRACKER_EDIT,
            arguments =
                listOf(
                    navArgument(Routes.ID_ARG) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue =
                            null
                    },
                ),
        ) { entry ->
            TrackerEditRoute(
                data = data,
                trackerId = entry.arguments?.getString(Routes.ID_ARG),
                onDone = { nav.popBackStack() },
            )
        }
        // Later tasks add their `composable(route) { ... }` destinations here.
    }
}
