package com.meta.vpn

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import java.io.File
import java.io.FileOutputStream

/**
 * Real rendered screenshots of the fixed Login + Home screens
 * (branch compose/fix-login-home, 2026-12-09).
 *
 * Robolectric native graphics + compose-ui-test: the REAL screen
 * composables run with REAL ViewModels (AppContainer backed by the
 * Robolectric application context; the panel is unreachable in the
 * test, so Home settles on its honest empty state and Login on its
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

    private fun outDir(): File {
        val goal = File(
            "/home/hatch/workspace/goals/meta-vpn-android-app/" +
                "hidden_files/compose-ui/screenshots",
        )
        return if (goal.exists() || goal.mkdirs()) goal
        else File("build/test-screenshots").also { it.mkdirs() }
    }

    private fun capture(name: String) {
        composeRule.waitForIdle()
        // Pump a few frames so layout is settled under Robolectric.
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.waitForIdle()
        // NOTE: do NOT use onRoot().captureToImage() here — its
        // forceRedraw waits for a Choreographer frame that never fires
        // under Robolectric (ComposeTimeoutException after 2000 ms).
        // Drawing the decor view synchronously into a Canvas renders
        // the same composed hierarchy without needing a frame.
        val decorView = composeRule.activity.window.decorView
        val w = decorView.width
        val h = decorView.height
        require(w > 0 && h > 0) { "Decor view not laid out: ${w}x${h}" }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decorView.draw(android.graphics.Canvas(bitmap))
        val file = File(outDir(), "$name.png")
        FileOutputStream(file).use { out: FileOutputStream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        println("SCREENSHOT $name -> ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }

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
        // honest empty state, not the loading spinner.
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
