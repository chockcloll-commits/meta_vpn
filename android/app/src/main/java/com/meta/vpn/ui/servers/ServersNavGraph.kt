package com.meta.vpn.ui.servers

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.navigation.Routes

/**
 * Servers navigation graph — the coordinator wires this into
 * MetaNavHost in place of the ServersPlaceholder:
 *
 *     NavHost(...) {
 *         ...
 *         serversGraph(container) {
 *             navController.navigate(Routes.HOME) {
 *                 popUpTo(navController.graph.findStartDestination().id) {
 *                     saveState = true
 *                 }
 *                 launchSingleTop = true
 *                 restoreState = true
 *             }
 *         }
 *         ...
 *     }
 *
 * A server tap connects immediately and asks for Home (SPEC §2.4.3),
 * so [onNavigateHome] is the tap's navigation target.
 */
fun NavGraphBuilder.serversGraph(
    container: AppContainer,
    onNavigateHome: () -> Unit,
) {
    composable(Routes.SERVERS) {
        ServersRoute(container = container, onNavigateHome = onNavigateHome)
    }
}
