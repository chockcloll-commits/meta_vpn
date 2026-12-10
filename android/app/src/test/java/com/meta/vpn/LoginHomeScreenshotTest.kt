package com.meta.vpn

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.home.HomeScreen
import com.meta.vpn.ui.home.HomeViewModel
import com.meta.vpn.ui.login.LoginScreen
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
 * Real rendered screenshots of the fixed Login + Home screens
 * (branch compose/fix-login-home, 2026-12-09).
 *
 * Robolectric native graphics + compose-ui-test: the REAL screen
 * composables run with REAL ViewModels (AppContainer backed by the
 * Robolectric application context; the panel is unreachable in the
 * test, so Home settles on its honest error state and Login on its
 * idle form — exactly what a logged-out phone shows before any
 * network comes back).
 *
 * Neither screen under test runs an infinite animation in the
 * captured state (login is idle; home-disconnected shows static
 * rings only — the pulsing dot and ripple rings exist only when a
 * suggested server is present / connected), so `waitForIdle` returns
 * and the capture is deterministic. Do NOT freeze the Compose test
 * clock (`mainClock.autoAdvance = false`): it starves the frame that
 * `captureToImage()` waits for and the capture times out.
 *
 * PNGs land in
 * `~/workspace/goals/meta-vpn-android-app/hidden_files/compose-ui/screenshots/`
 * for the visual review gate (CI: the same files are written under the
 * module's build dir instead when the goal dir is absent).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class LoginHomeScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun container(): AppContainer =
        AppContainer(ApplicationProvider.getApplicationContext())

    private fun capture(name: String, waitIdle: Boolean = true) =
        ScreenshotKit.capture(composeRule, name, waitIdle = waitIdle)

    @Test
    fun login_light() {
        val c = container()
        val appViewModel = AppViewModel(c)
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                LoginScreen(container = c, appViewModel = appViewModel, onLoginSuccess = {})
            }
        }
        Thread.sleep(1000)
        capture("login-light")
    }

    @Test
    fun login_dark() {
        val c = container()
        val appViewModel = AppViewModel(c)
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                LoginScreen(container = c, appViewModel = appViewModel, onLoginSuccess = {})
            }
        }
        Thread.sleep(1000)
        capture("login-dark")
    }

    @Test
    fun login_error_light() {
        // Client-side validation only — no network: empty username
        // submit shows «نام کاربری را وارد کنید» under the button.
        val c = container()
        val appViewModel = AppViewModel(c)
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                LoginScreen(container = c, appViewModel = appViewModel, onLoginSuccess = {})
            }
        }
        Thread.sleep(800)
        composeRule.onNodeWithText("ورود").performClick()
        capture("login-error-light")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun login_light_360() {
        // Narrow phone: the fields + button must not clip or overflow.
        val c = container()
        val appViewModel = AppViewModel(c)
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                LoginScreen(container = c, appViewModel = appViewModel, onLoginSuccess = {})
            }
        }
        Thread.sleep(1000)
        capture("login-light-360")
    }

    @Test
    fun home_light_disconnected() {
        val c = container()
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                HomeScreen(
                    container = c,
                    onNavigateToServers = {},
                    onNavigateToProfile = {},
                    onNavigateToSettings = {},
                    homeViewModel = HomeViewModel(c),
                    messagesViewModel = null,
                )
            }
        }
        // Let the (failing) server fetch settle so the shot shows the
        // honest error state, not the loading spinner: the panel is
        // unreachable in Robolectric, so this is a failed fetch — the
        // empty state is only for a panel that truly returns zero
        // servers (bug-3, 2026-12-10).
        Thread.sleep(6000)
        capture("home-light")
    }

    @Test
    fun home_dark_disconnected() {
        val c = container()
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                HomeScreen(
                    container = c,
                    onNavigateToServers = {},
                    onNavigateToProfile = {},
                    onNavigateToSettings = {},
                    homeViewModel = HomeViewModel(c),
                    messagesViewModel = null,
                )
            }
        }
        Thread.sleep(6000)
        capture("home-dark")
    }
}
