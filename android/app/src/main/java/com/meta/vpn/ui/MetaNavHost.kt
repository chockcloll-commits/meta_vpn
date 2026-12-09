package com.meta.vpn.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.screens.ColorPickerPlaceholder
import com.meta.vpn.ui.screens.ForcedUpdatePlaceholder
import com.meta.vpn.ui.screens.HomePlaceholder
import com.meta.vpn.ui.screens.LoginPlaceholder
import com.meta.vpn.ui.screens.MaintenancePlaceholder
import com.meta.vpn.ui.screens.MessagesPlaceholder
import com.meta.vpn.ui.screens.ProfilePlaceholder
import com.meta.vpn.ui.screens.ServersPlaceholder
import com.meta.vpn.ui.screens.SettingsPlaceholder
import com.meta.vpn.ui.screens.SplashPlaceholder
import com.meta.vpn.ui.screens.SplitTunnelPlaceholder
import com.meta.vpn.ui.screens.TourPlaceholder

/**
 * App NavHost skeleton. All routes compile and run with placeholder
 * screens; screen builders fill them in one route at a time.
 *
 * Splash routing (after startup completes):
 *   maintenance → tour (first run) → login → forced update → home.
 * The bottom bar shows only on the four bottom-nav tabs.
 */
private data class BottomNavItem(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

private val BOTTOM_NAV_ITEMS = listOf(
    BottomNavItem(Routes.HOME, "خانه", Icons.Filled.Home),
    BottomNavItem(Routes.SERVERS, "سرورها", Icons.Filled.Storage),
    BottomNavItem(Routes.MESSAGES, "پیام‌ها", Icons.Filled.Mail),
    BottomNavItem(Routes.PROFILE, "پروفایل", Icons.Filled.Person),
)

@Composable
fun MetaNavHost(
    appViewModel: AppViewModel,
    @Suppress("unused") container: AppContainer,
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = currentRoute in Routes.BOTTOM_NAV
    val unreadCount by appViewModel.unreadCount.collectAsState()

    Scaffold(
        modifier = modifier,
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    for (item in BOTTOM_NAV_ITEMS) {
                        val selected = currentRoute == item.route
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(item.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                if (item.route == Routes.MESSAGES && unreadCount > 0) {
                                    BadgedBox(badge = { Badge { Text(unreadCount.toString()) } }) {
                                        Icon(item.icon, contentDescription = item.label)
                                    }
                                } else {
                                    Icon(item.icon, contentDescription = item.label)
                                }
                            },
                            label = { Text(item.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Routes.SPLASH,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(Routes.SPLASH) {
                SplashRoute(appViewModel, navController)
            }
            composable(Routes.TOUR) {
                TourPlaceholder(onFinish = {
                    appViewModel.setTourDone()
                    navController.navigate(Routes.LOGIN) {
                        popUpTo(Routes.TOUR) { inclusive = true }
                    }
                })
            }
            composable(Routes.LOGIN) {
                LoginPlaceholder(onLoggedIn = {
                    // Scaffold-only: the real login screen validates the
                    // session, then routes to forcedUpdate when the panel
                    // requires it, else home.
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.LOGIN) { inclusive = true }
                    }
                })
            }
            composable(Routes.HOME) { HomePlaceholder() }
            composable(Routes.SERVERS) { ServersPlaceholder() }
            composable(Routes.MESSAGES) { MessagesPlaceholder() }
            composable(Routes.PROFILE) { ProfilePlaceholder() }
            composable(Routes.SETTINGS) { SettingsPlaceholder() }
            composable(Routes.COLOR_PICKER) { ColorPickerPlaceholder() }
            composable(Routes.SPLIT_TUNNEL) { SplitTunnelPlaceholder() }
            composable(Routes.FORCED_UPDATE) {
                val splash by appViewModel.splash.collectAsState()
                ForcedUpdatePlaceholder(updateUrl = splash?.linkUpdateApp ?: splash?.updateUrl)
            }
            composable(Routes.MAINTENANCE) {
                val splash by appViewModel.splash.collectAsState()
                MaintenancePlaceholder(message = splash?.maintenanceMessage)
            }
        }
    }
}

/**
 * Splash route: branded splash while startup runs, then routes onward.
 * Forced update is only enforced after auth (a logged-out user goes
 * to login first; the login screen enforces it after sign-in).
 */
@Composable
private fun SplashRoute(appViewModel: AppViewModel, navController: NavHostController) {
    val startupDone by appViewModel.startupDone.collectAsState()
    val loggedIn by appViewModel.loggedIn.collectAsState()
    val tourDone by appViewModel.tourDone.collectAsState()
    val maintenance by appViewModel.maintenanceActive.collectAsState()
    val forceUpdate by appViewModel.forceUpdateRequired.collectAsState()

    SplashPlaceholder()
    LaunchedEffect(startupDone) {
        if (!startupDone) return@LaunchedEffect
        val destination = when {
            maintenance -> Routes.MAINTENANCE
            !tourDone -> Routes.TOUR
            !loggedIn -> Routes.LOGIN
            forceUpdate -> Routes.FORCED_UPDATE
            else -> Routes.HOME
        }
        navController.navigate(destination) {
            popUpTo(Routes.SPLASH) { inclusive = true }
        }
    }
}
