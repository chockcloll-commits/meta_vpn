package com.meta.vpn

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * Bug 1 (2026-12-10): the floating bottom-nav card sat flush at the
 * window bottom and its lower half was drawn UNDER the Android system
 * navigation bar on a real device (POCO X3 screenshot, 02:10 Tehran:
 * the square/circle/triangle buttons overlap the card). Robolectric
 * screenshots cannot catch this — they have no system navigation bar —
 * so this test injects a real navigationBars inset and asserts geometry
 * instead of pixels.
 *
 * The inset is dispatched to the decor view exactly the way the
 * platform delivers it ([ViewCompat.dispatchApplyWindowInsets]); the
 * Compose [WindowInsets] holder picks it up through the view's
 * OnApplyWindowInsetsListener and the nav recomposes with it.
 *
 * Edge-to-edge matters for the harness, not just the app: the test
 * activity must be edge-to-edge first
 * ([WindowCompat.setDecorFitsSystemWindows], what MainActivity's
 * `enableEdgeToEdge()` does). Without it, the decor's content parent
 * (FitWindowsFrameLayout) CONSUMES the dispatched insets as padding —
 * the content view shrinks by the inset and the Compose holder sees
 * zeros. That is exactly what the first run of this test proved: the
 * card stayed at root−12dp while the root itself had shrunk by 48px,
 * i.e. the test was measuring the platform padding, not the fix.
 * With edge-to-edge on, the insets flow through unconsumed and the
 * assertions measure the Compose behaviour.
 *
 * NEVER call `waitForIdle` in these tests: the splash route holds
 * pending 1.5 s / 5 s delays and waitForIdle advances the test clock
 * past the 5 s failsafe, which auto-navigates away from the tab under
 * test. All settling is explicit frame/clock advances; the total
 * advanced clock per test stays under the 5 s failsafe.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class BottomNavInsetsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun container(): AppContainer =
        AppContainer(ApplicationProvider.getApplicationContext())

    /** The nav card's designed bottom margin, below any system inset. */
    private val cardBottomMarginDp = 12.dp

    /** The nav card's designed height (SPEC §1.2, unchanged by the fix). */
    private val cardHeightDp = 64.dp

    /** px tolerance for bounds assertions (rounding + density). */
    private val tolerancePx = 3f

    private fun dpToPx(dp: Dp): Float = with(composeRule.density) { dp.toPx() }

    private fun assertNear(expectedPx: Float, actualPx: Float, what: String) {
        assertTrue(
            "$what: expected ~$expectedPx px, was $actualPx px",
            abs(expectedPx - actualPx) <= tolerancePx,
        )
    }

    /** Renders the real NavHost and navigates to HOME. Returns the controller. */
    private fun renderNavHost(): NavHostController {
        // Edge-to-edge FIRST (see class KDoc): without it the decor
        // consumes the dispatched insets as content padding and the
        // Compose holder never sees them. Access the activity on the
        // test thread (it launches the scenario); only the WindowCompat
        // call needs the UI thread.
        val activity = composeRule.activity
        composeRule.runOnUiThread {
            WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        }
        val c = container()
        val appViewModel = AppViewModel(c)
        var navController: NavHostController? = null
        composeRule.setContent {
            val nc = rememberNavController()
            navController = nc
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                MetaNavHost(appViewModel = appViewModel, container = c, navController = nc)
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) { navController != null }
        val nc = navController ?: error("no navController")
        // Do NOT wait for startupDone: AppViewModel.startup() awaits the
        // panel splash fetch, which hangs in Robolectric on this VM.
        // The splash route can never auto-navigate during this test;
        // navigating directly is the honest shot (same as
        // AllScreensScreenshotTest.navhost_bottomnav_light).
        composeRule.runOnUiThread { nc.navigate(Routes.HOME) }
        // Advance the COMPOSE clock (not Thread.sleep): the NavHost
        // enter/exit fade runs on the test clock.
        composeRule.mainClock.advanceTimeBy(1_500)
        composeRule.onNodeWithTag("bottomNavCard").assertIsDisplayed()
        return nc
    }

    /** Dispatches a navigationBars inset of [bottomDp] to the decor view. */
    private fun dispatchNavigationBarInset(bottomDp: Dp) {
        val bottomPx = dpToPx(bottomDp).toInt()
        val insets = WindowInsetsCompat.Builder()
            .setInsets(
                WindowInsetsCompat.Type.navigationBars(),
                Insets.of(0, 0, 0, bottomPx),
            )
            .build()
        composeRule.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(
                composeRule.activity.window.decorView,
                insets,
            )
        }
        // Pump frames so the inset recomposition lands.
        repeat(5) { composeRule.mainClock.advanceTimeByFrame() }
    }

    private fun rootBounds(): Rect = composeRule.onRoot().fetchSemanticsNode().boundsInRoot

    private fun navCardBounds(): Rect =
        composeRule.onNodeWithTag("bottomNavCard").fetchSemanticsNode().boundsInRoot

    private fun homeContentBounds(): Rect =
        composeRule.onNodeWithTag("homeContent").fetchSemanticsNode().boundsInRoot

    /**
     * With a 48dp navigation bar, the card's bottom edge must sit
     * (navigationBars + 12dp) above the window bottom — i.e. the card
     * floats ABOVE the system bar, not under it. The card keeps its
     * 64dp height, and the Home content ends exactly at the bar's top
     * (no second bottom gap from Scaffold's innerPadding).
     */
    @Test
    fun navBarInset_liftsCardAboveSystemBar() {
        val nc = renderNavHost()
        val navInsetDp = 48.dp
        dispatchNavigationBarInset(navInsetDp)

        val root = rootBounds()
        val card = navCardBounds()
        val content = homeContentBounds()

        val expectedCardBottom = root.height - dpToPx(navInsetDp) - dpToPx(cardBottomMarginDp)
        assertNear(expectedCardBottom, card.bottom, "nav card bottom with 48dp nav bar")
        assertNear(dpToPx(cardHeightDp), card.height, "nav card height with 48dp nav bar")

        // Content innerPadding: exactly the bar height (64 + 12 + 48),
        // no extra navigationBars gap between content and bar.
        val expectedContentBottom =
            root.height - dpToPx(cardHeightDp) - dpToPx(cardBottomMarginDp) - dpToPx(navInsetDp)
        assertNear(expectedContentBottom, content.bottom, "home content bottom with 48dp nav bar")

        // The same card, on every other bottom-nav tab, with the inset
        // still applied. (Clock budget: 1_500 + 3 x 800 = 3_900 ms,
        // under the splash route's 5 s failsafe.)
        for (route in listOf(Routes.SERVERS, Routes.SETTINGS, Routes.PROFILE)) {
            composeRule.runOnUiThread { nc.navigate(route) }
            composeRule.mainClock.advanceTimeBy(800)
            val tabCard = navCardBounds()
            assertNear(expectedCardBottom, tabCard.bottom, "nav card bottom on $route")
            assertNear(dpToPx(cardHeightDp), tabCard.height, "nav card height on $route")
        }
    }

    /**
     * Zero inset (gesture nav / Robolectric default): behaviour is
     * unchanged — the card sits exactly 12dp above the window bottom,
     * 64dp tall, content ending at the bar's top.
     */
    @Test
    fun zeroInset_behaviourUnchanged() {
        renderNavHost()

        val root = rootBounds()
        val card = navCardBounds()
        val content = homeContentBounds()

        assertNear(
            root.height - dpToPx(cardBottomMarginDp),
            card.bottom,
            "nav card bottom with zero nav bar",
        )
        assertNear(dpToPx(cardHeightDp), card.height, "nav card height with zero nav bar")
        assertNear(
            root.height - dpToPx(cardHeightDp) - dpToPx(cardBottomMarginDp),
            content.bottom,
            "home content bottom with zero nav bar",
        )
    }

    /**
     * Sanity: the inset really reaches the composition — a plain
     * navigationBars-padded box shrinks by the dispatched inset. If
     * this fails, the dispatch mechanism itself is broken under
     * Robolectric and the two tests above would be vacuous (both would
     * read the zero-inset geometry).
     */
    @Test
    fun dispatchMechanism_movesInsetPaddedBox() {
        // Edge-to-edge FIRST (see class KDoc).
        val activity = composeRule.activity
        composeRule.runOnUiThread {
            WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        }
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(
                            WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
                        ),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("insetBox"),
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        val before = composeRule.onNodeWithTag("insetBox").fetchSemanticsNode().boundsInRoot
        val root = rootBounds()
        assertNear(root.height, before.height, "inset box height before dispatch")

        dispatchNavigationBarInset(48.dp)
        val after = composeRule.onNodeWithTag("insetBox").fetchSemanticsNode().boundsInRoot
        assertNear(
            root.height - dpToPx(48.dp),
            after.height,
            "inset box height after 48dp dispatch",
        )
    }
}
