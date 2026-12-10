package com.meta.vpn

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.home.HomeScreen
import com.meta.vpn.ui.home.HomeUiState
import com.meta.vpn.ui.home.HomeViewModel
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
 * Bug-3 visual gate (2026-12-10): the Home server card has three
 * HONEST states, and the screenshots must prove they are distinct —
 * loading (spinner), failed fetch (error card + «تلاش دوباره»), and
 * the true empty state (only when the panel returns zero servers).
 * Before this fix, loading-failed and truly-empty all rendered the
 * same «سروری در دسترس نیست» card.
 *
 * States are installed via [HomeViewModel.setScreenshotState] (the
 * freeze blocks the network-driven updates), so the captures are
 * deterministic. The loading capture uses `waitIdle = false`: the
 * spinner never goes idle (see ScreenshotKit).
 *
 * PNGs land in
 * `~/workspace/goals/meta-vpn-android-app/hidden_files/compose-ui/screenshots/`
 * for the visual review gate (CI: the module's build dir instead).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class HomeNoServerScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun container(): AppContainer =
        AppContainer(ApplicationProvider.getApplicationContext())

    private fun capture(name: String, waitIdle: Boolean = true) =
        ScreenshotKit.capture(composeRule, name, waitIdle = waitIdle)

    private fun show(theme: ThemeMode, state: HomeUiState) {
        val c = container()
        val vm = HomeViewModel(c)
        vm.setScreenshotState(state)
        composeRule.setContent {
            MetaTheme(themeMode = theme, accent = AccentKey.MINT) {
                HomeScreen(
                    container = c,
                    onNavigateToServers = {},
                    onNavigateToProfile = {},
                    onNavigateToSettings = {},
                    homeViewModel = vm,
                    messagesViewModel = null,
                )
            }
        }
        Thread.sleep(800)
    }

    // -- 360dp ---------------------------------------------------------------

    @Test
    fun noserver_loading_light_360() {
        show(ThemeMode.LIGHT, HomeUiState(serversLoading = true, selectedServer = null))
        capture("noserver-loading-light-360", waitIdle = false)
    }

    @Test
    fun noserver_loading_dark_360() {
        show(ThemeMode.DARK, HomeUiState(serversLoading = true, selectedServer = null))
        capture("noserver-loading-dark-360", waitIdle = false)
    }

    @Test
    fun noserver_failed_light_360() {
        show(
            ThemeMode.LIGHT,
            HomeUiState(serversLoading = false, serversLoadError = true, selectedServer = null),
        )
        capture("noserver-failed-light-360")
    }

    @Test
    fun noserver_failed_dark_360() {
        show(
            ThemeMode.DARK,
            HomeUiState(serversLoading = false, serversLoadError = true, selectedServer = null),
        )
        capture("noserver-failed-dark-360")
    }

    @Test
    fun noserver_empty_light_360() {
        show(
            ThemeMode.LIGHT,
            HomeUiState(serversLoading = false, serversLoadError = false, selectedServer = null),
        )
        capture("noserver-empty-light-360")
    }

    @Test
    fun noserver_empty_dark_360() {
        show(
            ThemeMode.DARK,
            HomeUiState(serversLoading = false, serversLoadError = false, selectedServer = null),
        )
        capture("noserver-empty-dark-360")
    }

    // -- 393dp ---------------------------------------------------------------

    @Test
    @Config(qualifiers = "w393dp-h873dp")
    fun noserver_loading_light_393() {
        show(ThemeMode.LIGHT, HomeUiState(serversLoading = true, selectedServer = null))
        capture("noserver-loading-light-393", waitIdle = false)
    }

    @Test
    @Config(qualifiers = "w393dp-h873dp")
    fun noserver_loading_dark_393() {
        show(ThemeMode.DARK, HomeUiState(serversLoading = true, selectedServer = null))
        capture("noserver-loading-dark-393", waitIdle = false)
    }

    @Test
    @Config(qualifiers = "w393dp-h873dp")
    fun noserver_failed_light_393() {
        show(
            ThemeMode.LIGHT,
            HomeUiState(serversLoading = false, serversLoadError = true, selectedServer = null),
        )
        capture("noserver-failed-light-393")
    }

    @Test
    @Config(qualifiers = "w393dp-h873dp")
    fun noserver_failed_dark_393() {
        show(
            ThemeMode.DARK,
            HomeUiState(serversLoading = false, serversLoadError = true, selectedServer = null),
        )
        capture("noserver-failed-dark-393")
    }

    @Test
    @Config(qualifiers = "w393dp-h873dp")
    fun noserver_empty_light_393() {
        show(
            ThemeMode.LIGHT,
            HomeUiState(serversLoading = false, serversLoadError = false, selectedServer = null),
        )
        capture("noserver-empty-light-393")
    }

    @Test
    @Config(qualifiers = "w393dp-h873dp")
    fun noserver_empty_dark_393() {
        show(
            ThemeMode.DARK,
            HomeUiState(serversLoading = false, serversLoadError = false, selectedServer = null),
        )
        capture("noserver-empty-dark-393")
    }
}
