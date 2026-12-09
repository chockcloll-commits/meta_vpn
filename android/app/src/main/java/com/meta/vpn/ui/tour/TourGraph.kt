package com.meta.vpn.ui.tour

import androidx.compose.runtime.collectAsState
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.navigation.Routes

/**
 * Navigation wiring for the first-run tour (SPEC §2.11).
 *
 * The tour itself is an overlay ([TourOverlayHost], placed above the
 * NavHost by the coordinator — see its KDoc for the exact wiring,
 * including the [LocalTourAnchors] provider and the single shared
 * [TourViewModel] created with [rememberTourViewModel]). This graph
 * only registers the `tour` route, the first-run entry point from the
 * scaffold's splash routing (maintenance → tour → login → forced
 * update → home): the route redirects — logged-in users start the
 * overlay and land on Home, logged-out users go to Login and the host
 * auto-starts the tour after sign-in.
 *
 * Replay from Settings («تور راهنما» row) does NOT use this route:
 * the Settings agent calls `tourViewModel.startTour()` directly on
 * the shared instance.
 */
fun NavGraphBuilder.tourGraph(
    navController: NavController,
    viewModel: TourViewModel,
    appViewModel: AppViewModel,
) {
    composable(Routes.TOUR) {
        val loggedIn = appViewModel.loggedIn.collectAsState().value
        TourRoute(
            viewModel = viewModel,
            loggedIn = loggedIn,
            onEnterHome = {
                navController.navigate(Routes.HOME) {
                    popUpTo(Routes.TOUR) { inclusive = true }
                }
            },
            onEnterLogin = {
                navController.navigate(Routes.LOGIN) {
                    popUpTo(Routes.TOUR) { inclusive = true }
                }
            },
        )
    }
}
