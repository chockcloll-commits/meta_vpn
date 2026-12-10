package com.meta.vpn.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.color.colorPickerGraph
import com.meta.vpn.ui.home.HomeViewModel
import com.meta.vpn.ui.home.HomeViewModelFactory
import com.meta.vpn.ui.home.homeGraph
import com.meta.vpn.ui.login.LoginOutcome
import com.meta.vpn.ui.login.loginGraph
import com.meta.vpn.ui.messages.DialogOverlayHost
import com.meta.vpn.ui.messages.messagesGraph
import com.meta.vpn.ui.messages.rememberMessagesViewModel
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.profile.profileGraph
import com.meta.vpn.ui.screens.SplashPlaceholder
import com.meta.vpn.ui.servers.serversGraph
import com.meta.vpn.ui.settings.settingsGraph
import com.meta.vpn.ui.splittunnel.splitTunnelGraph
import com.meta.vpn.ui.tour.LocalTourAnchors
import com.meta.vpn.ui.tour.TourAnchorState
import com.meta.vpn.ui.tour.TourOverlayHost
import com.meta.vpn.ui.tour.rememberTourViewModel
import com.meta.vpn.ui.tour.tourGraph
import com.meta.vpn.ui.update.rememberUpdateViewModel
import com.meta.vpn.ui.update.updateGraph
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

/**
 * App NavHost: all Compose screens wired (merge of the four screen
 * branches into the scaffold).
 *
 * Bottom nav tabs (SPEC §1.2, web UI): HOME, SERVERS, SETTINGS,
 * PROFILE. The messages inbox is a Settings sub-page (its row shows
 * the unread badge), not a tab.
 *
 * Shared ViewModels, created ONCE at NavHost scope and passed to every
 * graph entry + overlay that needs them — a second instance would
 * split the state in two:
 * - ONE [HomeViewModel]: Home + Servers (server taps connect through
 *   `HomeViewModel.connectToServer`).
 * - ONE MessagesViewModel: inbox route + [DialogOverlayHost] + the
 *   Home banner (`com.meta.vpn.ui.messages.HomeBanner`).
 * - ONE TourViewModel: tour route + [TourOverlayHost].
 * - ONE UpdateViewModel: forced-update + maintenance routes.
 *
 * Overlays live ABOVE the NavHost in the same root [Box] (dialog gate
 * per SPEC §2.7.2: never over the inbox / forced-update / maintenance,
 * never while the tour is active; tour anchors need [LocalTourAnchors]
 * above the NavHost so the reported bounds line up).
 *
 * Splash routing (after startup completes):
 *   maintenance → forced update (logged-in only) → tour (first run)
 *   → login → home.
 * The bottom bar shows only on the four bottom-nav tabs.
 */
private data class BottomNavItem(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

// SPEC §1.2 / www #bottom-nav: «صفحه اصلی» / «سرورها» / «تنظیمات» /
// «حساب کاربری» with home / dns / settings / account_circle icons.
// The old bar was a full-width M3 NavigationBar with the wrong labels
// (خانه / پروفایل) and the wrong servers icon (Storage) — one more
// visible reason the build "wasn't like the previous one".
private val BOTTOM_NAV_ITEMS = listOf(
    BottomNavItem(Routes.HOME, "صفحه اصلی", Icons.Filled.Home),
    BottomNavItem(Routes.SERVERS, "سرورها", Icons.Filled.Dns),
    BottomNavItem(Routes.SETTINGS, "تنظیمات", Icons.Filled.Settings),
    BottomNavItem(Routes.PROFILE, "حساب کاربری", Icons.Filled.AccountCircle),
)

/**
 * Floating bottom nav (SPEC §1.2, www #bottom-nav): a 64dp card,
 * max width 448dp centred, 16dp radius, 12dp bottom margin, semi-opaque
 * surface + hairline border + soft shadow. Active item: accent colour +
 * semibold; inactive: muted grey. No M3 indicator pill.
 */
@Composable
private fun FloatingBottomNav(
    currentRoute: String?,
    onNavigate: (String) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // BUG 1 FIX (2026-12-10): MainActivity enables edge-to-edge,
            // so the window extends behind the system navigation bar and
            // Scaffold lays the bottomBar slot flush at the window bottom
            // — the 12dp margin alone left the card's lower half under
            // the nav bar on a real device (POCO X3 screenshot
            // 02:10 Tehran: the square/circle/triangle buttons overlap
            // the card). The bar must clear the navigation bar: its
            // bottom inset + the designed 12dp. Bottom-only: the
            // horizontal 20dp margins below are the design, not an
            // inset. Scaffold's innerPadding bottom is exactly this
            // bar's height (the bar owns the bottom inset), so the
            // content gains no second bottom gap — asserted by
            // BottomNavInsetsTest (homeContent bottom == root bottom
            // minus the bar height, with and without a nav inset).
            .windowInsetsPadding(
                WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
            )
            .padding(horizontal = 20.dp)
            .padding(bottom = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 448.dp)
                .height(64.dp)
                .testTag("bottomNavCard"),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.92f),
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            ),
            shadowElevation = 8.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (item in BOTTOM_NAV_ITEMS) {
                    val selected = currentRoute == item.route
                    val color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outline
                    }
                    Column(
                        modifier = Modifier
                            .size(width = 56.dp, height = 44.dp)
                            .clickable { onNavigate(item.route) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.label,
                            tint = color,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = item.label,
                            fontSize = 10.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = color,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun MetaNavHost(
    appViewModel: AppViewModel,
    @Suppress("unused") container: AppContainer,
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    // -- Shared instances (NavHost scope, created once) ----------------------
    val homeViewModel: HomeViewModel = viewModel(factory = HomeViewModelFactory(container))
    val messagesViewModel = rememberMessagesViewModel(container)
    val tourViewModel = rememberTourViewModel(container)
    val updateViewModel = rememberUpdateViewModel(appViewModel)
    val tourAnchors = remember { TourAnchorState() }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = currentRoute in Routes.BOTTOM_NAV
    val loggedIn by appViewModel.loggedIn.collectAsState()
    val tourState by tourViewModel.state.collectAsState()
    val tourActive = tourState.stepIndex >= 0

    /** Top-level tab navigation: single-top, state saved/restored. */
    fun navigateTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    CompositionLocalProvider(LocalTourAnchors provides tourAnchors) {
        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                modifier = modifier,
                bottomBar = {
                    if (showBottomBar) {
                        FloatingBottomNav(
                            currentRoute = currentRoute,
                            onNavigate = ::navigateTab,
                        )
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
                    tourGraph(navController, tourViewModel, appViewModel)
                    loginGraph(
                        container = container,
                        appViewModel = appViewModel,
                        onLoginSuccess = { outcome ->
                            val destination = when (outcome) {
                                LoginOutcome.HOME -> Routes.HOME
                                LoginOutcome.FORCED_UPDATE -> Routes.FORCED_UPDATE
                                LoginOutcome.MAINTENANCE -> Routes.MAINTENANCE
                            }
                            navController.navigate(destination) {
                                popUpTo(Routes.LOGIN) { inclusive = true }
                            }
                        },
                    )
                    homeGraph(
                        container = container,
                        onNavigateToServers = { navigateTab(Routes.SERVERS) },
                        onNavigateToProfile = { navigateTab(Routes.PROFILE) },
                        onNavigateToSettings = { navigateTab(Routes.SETTINGS) },
                        homeViewModel = homeViewModel,
                        messagesViewModel = messagesViewModel,
                        // Session profile carries `expiry_date` for the
                        // Home expiry banner (already fetched at
                        // startup by AppViewModel — no extra call).
                        profile = appViewModel.profile,
                    )
                    serversGraph(
                        container = container,
                        homeViewModel = homeViewModel,
                        onNavigateHome = { navigateTab(Routes.HOME) },
                    )
                    settingsGraph(appViewModel, container, navController)
                    profileGraph(appViewModel, container, navController)
                    colorPickerGraph(appViewModel, container, navController)
                    splitTunnelGraph(appViewModel, container, navController)
                    messagesGraph(navController, messagesViewModel, appViewModel)
                    updateGraph(navController, updateViewModel)
                }
            }
            // -- Overlays above the NavHost, same root Box --------------------
            DialogOverlayHost(
                viewModel = messagesViewModel,
                canShow = currentRoute !in setOf(
                    Routes.MESSAGES,
                    Routes.FORCED_UPDATE,
                    Routes.MAINTENANCE,
                ) && !tourActive,
            )
            TourOverlayHost(
                navController = navController,
                viewModel = tourViewModel,
                loggedIn = loggedIn,
            )
        }
    }
}

/**
 * Splash route: branded splash while startup runs, then routes onward.
 * Forced update is only enforced after auth (a logged-out user goes
 * to login first; the login screen enforces it after sign-in).
 *
 * BUG 2 FIX (2026-12-09): this used to navigate the instant
 * startupDone turned true — and startup is fast (parallel calls, no
 * floor), so on a real device startupDone was often already true at
 * the route's first composition and the branded splash never visibly
 * painted; the user only ever saw the flat system splash. The route
 * now holds the branded splash for a minimum visible beat
 * ([SPLASH_MIN_VISIBLE_MS], timed from the first composition — the
 * frame that paints it; MainActivity releases the system splash on
 * that same frame, so the beat is genuinely visible time) AND
 * startupDone. Startup work still runs in parallel underneath;
 * nothing here serialises it or floors the work itself. A hung
 * startup can never pin the splash: the [SPLASH_FAILSAFE_MS] cap
 * routes onward on whatever state is known.
 */
private const val SPLASH_MIN_VISIBLE_MS = 1_500L
private const val SPLASH_FAILSAFE_MS = 5_000L
/** Extra failsafe wait while the session state is still UNKNOWN (2026-12-10 race fix). */
private const val SPLASH_SESSION_FAILSAFE_EXTRA_MS = 10_000L

@Composable
private fun SplashRoute(appViewModel: AppViewModel, navController: NavHostController) {
    val startupDone by appViewModel.startupDone.collectAsState()
    val loggedIn by appViewModel.loggedIn.collectAsState()
    val sessionState by appViewModel.sessionState.collectAsState()
    val hasStoredToken by appViewModel.hasStoredToken.collectAsState()
    val tourDone by appViewModel.tourDone.collectAsState()
    val maintenance by appViewModel.maintenanceActive.collectAsState()
    val forceUpdate by appViewModel.forceUpdateRequired.collectAsState()

    // Navigate exactly once, from whichever path fires first (the
    // normal path or the failsafe) — a second navigate would push a
    // duplicate destination on top of the first.
    val navigated = remember { AtomicBoolean(false) }

    SplashPlaceholder()

    fun navigateOnward(destination: String) {
        if (!navigated.compareAndSet(false, true)) return
        navController.navigate(destination) {
            popUpTo(Routes.SPLASH) { inclusive = true }
        }
    }

    // SPEC §1.3 step 5 order: maintenance, then forced update (after
    // auth only), then the tour — the tour must never jump the queue
    // ahead of the blocking update screen and carry the user Home.
    fun fullDestination(): String = when {
        maintenance -> Routes.MAINTENANCE
        loggedIn && forceUpdate -> Routes.FORCED_UPDATE
        !tourDone -> Routes.TOUR
        !loggedIn -> Routes.LOGIN
        else -> Routes.HOME
    }

    // Minimum visible beat, timed from the first composition (the
    // frame that paints the branded splash). delay() runs on the
    // composition clock, so the screenshot tests can drive it
    // deterministically with mainClock.advanceTimeBy.
    var minBeatElapsed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(SPLASH_MIN_VISIBLE_MS)
        minBeatElapsed = true
    }
    LaunchedEffect(startupDone, minBeatElapsed, sessionState) {
        // The start destination is decided ONLY once the session
        // state is actually KNOWN (2026-12-10 race fix): routing on
        // startupDone alone could land a logged-in user on Login
        // when the session check was still in flight or had failed
        // transiently. UNKNOWN here means "wait" — the failsafe
        // below is the only path that ever routes while UNKNOWN, and
        // it routes optimistically Home when a token is stored.
        if (startupDone && minBeatElapsed && sessionState != AppViewModel.SessionState.UNKNOWN) {
            navigateOnward(fullDestination())
        }
    }
    // Failsafe: a hung startup must never pin the splash. After the
    // cap, go onward on whatever state is known (logged-in → home,
    // else login). The tour / maintenance / forced-update gates are
    // skipped here because their state is only populated by the hung
    // startup — the login screen re-enforces forced update after
    // sign-in, and the tour runs on the next launch once its flag
    // is read.
    //
    // Session-race rule (2026-12-10): while the session is still
    // UNKNOWN the failsafe waits up to an extra 10 s for a
    // definitive answer instead of routing to Login on a guess.
    // After that cap, a stored token still means Home (optimistic —
    // the background re-validation logs out on a real 401); only
    // "no token" routes to Login.
    LaunchedEffect(Unit) {
        delay(SPLASH_FAILSAFE_MS)
        if (sessionState == AppViewModel.SessionState.UNKNOWN) {
            delay(SPLASH_SESSION_FAILSAFE_EXTRA_MS)
        }
        val destination = if (sessionState == AppViewModel.SessionState.UNKNOWN) {
            if (hasStoredToken == true) Routes.HOME else Routes.LOGIN
        } else {
            if (loggedIn) Routes.HOME else Routes.LOGIN
        }
        navigateOnward(destination)
    }
}
