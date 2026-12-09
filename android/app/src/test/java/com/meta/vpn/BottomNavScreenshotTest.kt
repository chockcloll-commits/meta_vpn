package com.meta.vpn

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.MetaNavHost
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.MetaTheme
import com.meta.vpn.ui.theme.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Bug 1 visual gate (2026-12-10): the floating bottom-nav card on all
 * four bottom-nav tabs, at 360px + 393px widths, light + dark.
 *
 * These PNGs alone cannot prove the fix — Robolectric has no system
 * navigation bar, so the card always renders 12dp from the window
 * bottom here. The inset proof is [BottomNavInsetsTest] (dispatched
 * 48dp navigationBars inset, geometry assertions). These shots are the
 * visual check that the card still looks right (64dp, max 448dp, 16dp
 * radius) and sits correctly above the content on every tab.
 *
 * Same clock discipline as [BottomNavInsetsTest]: never `waitForIdle`
 * (the splash route's 5 s failsafe would auto-navigate); total advanced
 * clock per test is 1_500 + 3 x 800 = 3_900 ms.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class BottomNavScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun container(): AppContainer =
        AppContainer(ApplicationProvider.getApplicationContext())

    private fun capture(name: String) =
        ScreenshotKit.capture(composeRule, name, waitIdle = false)

    private fun renderNavHost(themeMode: ThemeMode): NavHostController {
        val c = container()
        val appViewModel = AppViewModel(c)
        var navController: NavHostController? = null
        composeRule.setContent {
            val nc = rememberNavController()
            navController = nc
            MetaTheme(themeMode = themeMode, accent = AccentKey.MINT) {
                MetaNavHost(appViewModel = appViewModel, container = c, navController = nc)
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) { navController != null }
        return navController ?: error("no navController")
    }

    /** Navigates through all four tabs, capturing each as `nav-<tab>-<suffix>`. */
    private fun captureAllTabs(nc: NavHostController, suffix: String) {
        // Do NOT wait for startupDone: AppViewModel.startup() awaits the
        // panel splash fetch, which hangs in Robolectric on this VM.
        composeRule.runOnUiThread { nc.navigate(Routes.HOME) }
        composeRule.mainClock.advanceTimeBy(1_500)
        capture("nav-home-$suffix")
        for ((route, tab) in listOf(
            Routes.SERVERS to "servers",
            Routes.SETTINGS to "settings",
            Routes.PROFILE to "profile",
        )) {
            composeRule.runOnUiThread { nc.navigate(route) }
            composeRule.mainClock.advanceTimeBy(800)
            capture("nav-$tab-$suffix")
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun nav_360_light() {
        captureAllTabs(renderNavHost(ThemeMode.LIGHT), "360-light")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun nav_360_dark() {
        captureAllTabs(renderNavHost(ThemeMode.DARK), "360-dark")
    }

    @Test
    @Config(qualifiers = "w393dp-h852dp")
    fun nav_393_light() {
        captureAllTabs(renderNavHost(ThemeMode.LIGHT), "393-light")
    }

    @Test
    @Config(qualifiers = "w393dp-h852dp")
    fun nav_393_dark() {
        captureAllTabs(renderNavHost(ThemeMode.DARK), "393-dark")
    }
}
