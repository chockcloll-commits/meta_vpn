package com.meta.vpn

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.MetaNavHost
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.BrandMint
import com.meta.vpn.ui.theme.MetaTheme
import com.meta.vpn.ui.theme.ThemeMode
import com.meta.vpn.ui.theme.metaColorScheme
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Bug 1 + Bug 2 gate (2026-12-09, fix/bar-splash).
 *
 * Bug 1 — the dark system "Meta VPN" ActionBar on every screen.
 * Roborazzi/Compose screenshots CANNOT render a system ActionBar, so
 * no screenshot test can prove its absence — the real proof is the
 * aapt2 theme-chain check on the built APK (see
 * hidden_files/fix-bar-splash-LOG.md). What these unit tests do prove
 * is the theme chain itself: the launch theme's postSplashScreenTheme
 * points at a NoActionBar style, and no theme in the chain can yield
 * an ActionBar. A regression here fails the suite long before an APK
 * is built.
 *
 * Bug 2 — the branded splash never visibly painted. The splash route
 * used to navigate the instant startupDone turned true; startup is
 * fast, so it was often already true at first composition. These
 * tests drive the NavHost on the manual compose clock: the branded
 * splash must still be showing 500 ms in with startupDone true, and
 * must route onward only after its minimum visible beat — and a hung
 * startup must still reach login via the failsafe.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class SplashHoldThemeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun container(): AppContainer =
        AppContainer(ApplicationProvider.getApplicationContext())

    private fun currentRoute(navController: NavHostController?): String? =
        navController?.currentDestination?.route

    // -- Bug 1: theme chain ------------------------------------------------

    @Test
    fun launchTheme_postSplashScreenTheme_isNoActionBar() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // NOTE: the attr is defined by the core-splashscreen library,
        // so at compile time it lives in the LIBRARY's R class, not
        // the app's (the app defines no attrs of its own, so
        // com.meta.vpn.R has no $attr nested class at all). At
        // runtime the ID is the merged one, so this resolves the
        // launch theme's item exactly as the system does.
        val attrs = intArrayOf(androidx.core.splashscreen.R.attr.postSplashScreenTheme)
        val ta = context.theme.obtainStyledAttributes(
            R.style.AppTheme_NoActionBarLaunch,
            attrs,
        )
        val resId = ta.getResourceId(0, 0)
        ta.recycle()
        assertEquals(
            "postSplashScreenTheme must point at the NoActionBar style — " +
                "it defaults to ?android:attr/theme (the application theme), " +
                "which is how the system ActionBar came back",
            R.style.AppTheme_NoActionBar,
            resId,
        )
    }

    @Test
    fun noThemeInChain_canYieldActionBar() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val attrs = intArrayOf(
            android.R.attr.windowActionBar,
            android.R.attr.windowNoTitle,
        )
        for (style in listOf(
            R.style.AppTheme,
            R.style.AppTheme_NoActionBar,
            R.style.AppTheme_NoActionBarLaunch,
        )) {
            val ta = context.theme.obtainStyledAttributes(style, attrs)
            assertFalse("windowActionBar must be false for style $style", ta.getBoolean(0, true))
            assertTrue("windowNoTitle must be true for style $style", ta.getBoolean(1, false))
            ta.recycle()
        }
    }

    // -- Bug 2 round 2 + mint-flash fix: OS splash is NEUTRAL ----------
    // 2026-12-10 (first round): Arshia's phone (POCO X3 NFC, MIUI, dark
    // mode) showed a flat dark-green screen (#007348) + the big launcher
    // icon as a mint tile — nothing like the branded splash. The launch
    // theme pointed the icon at @mipmap/ic_launcher (tile + M) and set
    // only the library splash attrs, with no values-night twin. Those
    // tests pin the icon (M alone, @drawable/splash_icon) and the attrs
    // in both forms (library + android:) and in night mode.
    //
    // 2026-12-10 (mint-flash fix): the round-2 fix ALSO made the OS
    // splash mint (@color/splash_background == BrandMint) — which is
    // exactly what flashed mint for a fraction of a second on every
    // cold start after the user picked any other accent: a static
    // resource can never know the user's accent. The OS splash is
    // NEUTRAL dark now (#0F1715, the dark theme's background), the
    // icon background with it, and the branded Compose splash paints
    // the real (loaded) accent from its first frame — MainActivity
    // holds the system splash until AppViewModel.themeLoaded. These
    // tests pin the split: OS splash neutral and != mint, Compose
    // splash still mint for mint users and the picked colour for a
    // custom accent. Robolectric cannot render the true OS splash, so
    // identity of the resolved values IS the proof.

    @Test
    fun launchSplash_isNeutralNotMint() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // The OS splash background must be the neutral dark — never
        // mint, whatever accent the user picked.
        assertEquals(
            "R.color.splash_background must be the neutral dark #0F1715 — " +
                "a static resource can never know the user's accent",
            0xFF0F1715.toInt(),
            context.getColor(R.color.splash_background),
        )
        assertFalse(
            "the OS splash must never be mint (the flash this fix removes)",
            context.getColor(R.color.splash_background) == BrandMint.toArgb(),
        )
        // The branded splash gradient still starts at primaryContainer:
        // mint for mint users, in BOTH themes.
        assertEquals(
            "branded splash gradient top (light, mint) must be BrandMint",
            BrandMint.toArgb(),
            metaColorScheme(AccentKey.MINT, "#2dbe8c", dark = false)
                .primaryContainer.toArgb(),
        )
        assertEquals(
            "branded splash gradient top (dark, mint) must be BrandMint",
            BrandMint.toArgb(),
            metaColorScheme(AccentKey.MINT, "#2dbe8c", dark = true)
                .primaryContainer.toArgb(),
        )
        // ... and the picked colour for a custom accent — provably
        // NOT the OS splash value, so no mint flash is possible.
        val customTop = metaColorScheme(AccentKey.CUSTOM, "#3b82f6", dark = false)
            .primaryContainer.toArgb()
        assertEquals(
            "branded splash gradient top (custom blue) must be the picked hex",
            0xFF3B82F6.toInt(),
            customTop,
        )
        assertFalse(
            "a custom accent's splash must differ from the OS splash",
            customTop == context.getColor(R.color.splash_background),
        )
        // The launch theme, library attrs (what core-splashscreen reads):
        val libAttrs = intArrayOf(
            androidx.core.splashscreen.R.attr.windowSplashScreenBackground,
            androidx.core.splashscreen.R.attr.windowSplashScreenAnimatedIcon,
            androidx.core.splashscreen.R.attr.windowSplashScreenIconBackgroundColor,
        )
        context.theme.obtainStyledAttributes(
            R.style.AppTheme_NoActionBarLaunch, libAttrs,
        ).let { ta ->
            assertEquals(
                "windowSplashScreenBackground must read @color/splash_background",
                R.color.splash_background, ta.getResourceId(0, 0),
            )
            assertEquals(
                "windowSplashScreenAnimatedIcon must be the M-alone drawable, " +
                    "not @mipmap/ic_launcher (the launcher icon carries a tile)",
                R.drawable.splash_icon, ta.getResourceId(1, 0),
            )
            assertEquals(
                "windowSplashScreenIconBackgroundColor must read " +
                    "@color/splash_background",
                R.color.splash_background, ta.getResourceId(2, 0),
            )
            ta.recycle()
        }
        // The platform attrs (what AOSP 31+ and MIUI read directly —
        // the library's values-v31 bridge is not something to rely on
        // for every renderer; the app sets them explicitly so no
        // resolver path can ever see an unset/default value):
        val platformAttrs = intArrayOf(
            android.R.attr.windowSplashScreenBackground,
            android.R.attr.windowSplashScreenAnimatedIcon,
            android.R.attr.windowSplashScreenIconBackgroundColor,
        )
        context.theme.obtainStyledAttributes(
            R.style.AppTheme_NoActionBarLaunch, platformAttrs,
        ).let { ta ->
            assertEquals(
                "android:windowSplashScreenBackground must read " +
                    "@color/splash_background",
                R.color.splash_background, ta.getResourceId(0, 0),
            )
            assertEquals(
                "android:windowSplashScreenAnimatedIcon must be the " +
                    "M-alone drawable",
                R.drawable.splash_icon, ta.getResourceId(1, 0),
            )
            assertEquals(
                "android:windowSplashScreenIconBackgroundColor must read " +
                    "@color/splash_background",
                R.color.splash_background, ta.getResourceId(2, 0),
            )
            ta.recycle()
        }
    }

    @Test
    @Config(qualifiers = "night")
    fun launchSplash_night_matchesDay() {
        // The night twin (values-night/styles.xml) must carry IDENTICAL
        // splash values: without it a night-mode lookup falls back to a
        // default — on MIUI that is its forced-dark derivation (or plain
        // black, cf. bootsplash #390). The values are the NEUTRAL
        // splash background now (mint-flash fix), identical day/night.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val attrs = intArrayOf(
            androidx.core.splashscreen.R.attr.windowSplashScreenBackground,
            androidx.core.splashscreen.R.attr.windowSplashScreenAnimatedIcon,
            androidx.core.splashscreen.R.attr.windowSplashScreenIconBackgroundColor,
            android.R.attr.windowSplashScreenBackground,
            android.R.attr.windowSplashScreenAnimatedIcon,
            android.R.attr.windowSplashScreenIconBackgroundColor,
        )
        context.theme.obtainStyledAttributes(
            R.style.AppTheme_NoActionBarLaunch, attrs,
        ).let { ta ->
            assertEquals(R.color.splash_background, ta.getResourceId(0, 0))
            assertEquals(R.drawable.splash_icon, ta.getResourceId(1, 0))
            assertEquals(R.color.splash_background, ta.getResourceId(2, 0))
            assertEquals(R.color.splash_background, ta.getResourceId(3, 0))
            assertEquals(R.drawable.splash_icon, ta.getResourceId(4, 0))
            assertEquals(R.color.splash_background, ta.getResourceId(5, 0))
            ta.recycle()
        }
    }

    // -- Mint-flash fix: the theme must actually be loaded ---------------

    @Test
    fun themeLoaded_becomesTrueAfterPrefsRead() {
        // MainActivity holds the (neutral) system splash until the
        // stored theme is read — before that the theme flows still
        // carry their MINT defaults, so releasing earlier would flash
        // a mint branded splash for a non-mint user. The flag must
        // flip once DataStore answers (local disk read, fast).
        val c = container()
        val appViewModel = AppViewModel(c)
        val deadline = System.currentTimeMillis() + 5_000
        while (!appViewModel.themeLoaded.value) {
            assertTrue(
                "themeLoaded must flip once the stored theme is read",
                System.currentTimeMillis() < deadline,
            )
            // The Main looper is PAUSED under Robolectric: the
            // `combine(...).first()` in AppViewModel's init runs on
            // Main, so a bare Thread.sleep never lets it resume —
            // pump the looper so its delays/dispatches advance
            // (2026-12-10 fix for this test's failure).
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
        assertTrue(appViewModel.themeLoaded.value)
    }

    // -- Bug 2: branded splash hold ----------------------------------------

    @Test
    fun splash_holdsBrandedSplash_withStartupDone() {
        val c = container()
        val appViewModel = AppViewModel(c)
        // Startup already done (fast path on a real device) BEFORE the
        // splash route's first composition — the exact case that used
        // to skip the branded splash entirely.
        appViewModel.setTestStartupDone()

        composeRule.mainClock.autoAdvance = false
        var navController: NavHostController? = null
        composeRule.setContent {
            val nc = rememberNavController()
            navController = nc
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                MetaNavHost(appViewModel = appViewModel, container = c, navController = nc)
            }
        }

        // 500 ms in — well inside the 1.5 s beat — the branded splash
        // must still be showing, even though startup is done.
        composeRule.mainClock.advanceTimeBy(500)
        assertEquals(Routes.SPLASH, currentRoute(navController))
        composeRule.onNodeWithText("Meta VPN").assertIsDisplayed()

        // Past the beat: onward. Logged out + tour not done → TOUR,
        // which redirects logged-out users straight to LOGIN.
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.mainClock.advanceTimeBy(500)
        assertEquals(Routes.LOGIN, currentRoute(navController))
    }

    @Test
    fun splash_failsafe_reachesLogin_whenStartupHangs() {
        val c = container()
        // Hold startupDone at false: without the hold, startup()
        // completes on its own in Robolectric on this VM (the panel
        // fetch fails fast rather than hanging), which would take the
        // normal path instead of the failsafe.
        val appViewModel = AppViewModel(c)
        appViewModel.testHoldStartupDone = true

        composeRule.mainClock.autoAdvance = false
        var navController: NavHostController? = null
        composeRule.setContent {
            val nc = rememberNavController()
            navController = nc
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                MetaNavHost(appViewModel = appViewModel, container = c, navController = nc)
            }
        }

        // Inside the failsafe cap the splash must still be showing
        // (the beat elapsed long ago, but startup never finished).
        composeRule.mainClock.advanceTimeBy(4_000)
        assertEquals(Routes.SPLASH, currentRoute(navController))

        // Past the 5 s cap: onward to login, never a stuck splash.
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.mainClock.advanceTimeBy(500)
        assertEquals(Routes.LOGIN, currentRoute(navController))
    }
}
