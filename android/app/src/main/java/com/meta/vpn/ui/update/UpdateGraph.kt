package com.meta.vpn.ui.update

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.navigation.Routes

/**
 * Navigation wiring for the forced-update + maintenance screens
 * (SPEC §2.9). Both are full-screen routes; the coordinator calls
 * [updateGraph] inside the NavHost with ONE shared [UpdateViewModel]
 * created at NavHost scope ([rememberUpdateViewModel]).
 *
 * Routing rules (the graph, not the screens, owns them):
 * - `forcedUpdate` with policy `None` → Home (the panel no longer
 *   requires an update). With `Maintenance` → the maintenance route.
 * - Forced mode blocks the system back button (non-bypassable); the
 *   optional prompt dismisses («بعداً» or back) to Home.
 * - `maintenance` with policy `None` → Home; with `Forced`/`Optional`
 *   → the forced-update route. The «تلاش دوباره» button forces a
 *   fresh splash fetch; while maintenance is still on, this route stays.
 * - While the policy is still unevaluated (null, splash not yet
 *   arrived) both routes show a loader — never a wrong redirect.
 */
@Composable
fun rememberUpdateViewModel(appViewModel: AppViewModel): UpdateViewModel {
    return viewModel(factory = UpdateViewModelFactory(appViewModel))
}

fun NavGraphBuilder.updateGraph(
    navController: NavController,
    viewModel: UpdateViewModel,
) {
    composable(Routes.FORCED_UPDATE) {
        val policy by viewModel.policy.collectAsState()
        val uriHandler = LocalUriHandler.current
        when (val p = policy) {
            null -> UpdateRouteLoading()
            UpdatePolicy.None -> {
                LaunchedEffect(Unit) {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.FORCED_UPDATE) { inclusive = true }
                    }
                }
            }
            is UpdatePolicy.Maintenance -> {
                LaunchedEffect(Unit) {
                    navController.navigate(Routes.MAINTENANCE) {
                        popUpTo(Routes.FORCED_UPDATE) { inclusive = true }
                    }
                }
            }
            is UpdatePolicy.Forced -> {
                // Blocking: no dismiss, no way around it.
                BackHandler(enabled = true) {}
                ForcedUpdateScreen(
                    forced = true,
                    minVersion = p.minVersion,
                    link = p.link,
                    onDownloadClick = { url -> uriHandler.openUri(url) },
                    onDismiss = {},
                )
            }
            is UpdatePolicy.Optional -> {
                val goHome = {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.FORCED_UPDATE) { inclusive = true }
                    }
                }
                BackHandler { goHome() }
                ForcedUpdateScreen(
                    forced = false,
                    minVersion = null,
                    link = p.link,
                    onDownloadClick = { url -> uriHandler.openUri(url) },
                    onDismiss = { goHome() },
                )
            }
        }
    }

    composable(Routes.MAINTENANCE) {
        val policy by viewModel.policy.collectAsState()
        val retrying by viewModel.retrying.collectAsState()
        when (val p = policy) {
            null -> UpdateRouteLoading()
            is UpdatePolicy.Maintenance -> {
                // No bypass: the back button stays on this screen.
                BackHandler(enabled = true) {}
                MaintenanceScreen(
                    message = p.message,
                    retrying = retrying,
                    onRetry = { viewModel.retryMaintenance() },
                )
            }
            is UpdatePolicy.Forced, is UpdatePolicy.Optional -> {
                LaunchedEffect(Unit) {
                    navController.navigate(Routes.FORCED_UPDATE) {
                        popUpTo(Routes.MAINTENANCE) { inclusive = true }
                    }
                }
            }
            UpdatePolicy.None -> {
                LaunchedEffect(Unit) {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.MAINTENANCE) { inclusive = true }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateRouteLoading() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
    }
}
