package com.meta.vpn

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonPrimitive
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.data.api.AdsResponse
import com.meta.vpn.data.api.AuthUser
import com.meta.vpn.data.api.AuthUserResponse
import com.meta.vpn.data.api.ConnectResponse
import com.meta.vpn.data.api.InviteMineResponse
import com.meta.vpn.data.api.LoginResponse
import com.meta.vpn.data.api.MessagesResponse
import com.meta.vpn.data.api.MetaApiService
import com.meta.vpn.data.api.NotificationsResponse
import com.meta.vpn.data.api.OkResponse
import com.meta.vpn.data.api.RedeemResponse
import com.meta.vpn.data.api.ServerCategory
import com.meta.vpn.data.api.ServerFolder
import com.meta.vpn.data.api.ServerNode
import com.meta.vpn.data.api.ServersResponse
import com.meta.vpn.data.api.SettingsResponse
import com.meta.vpn.data.api.SplashResponse
import com.meta.vpn.data.api.SplashSetting
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.MetaNavHost
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.MetaTheme
import com.meta.vpn.ui.theme.ThemeMode
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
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
import retrofit2.Response

/**
 * Session-restore race regression (2026-12-10).
 *
 * Arshia on his phone: logged in, opened the app, found himself
 * LOGGED OUT; closed and reopened — logged in again. Root cause:
 * the session check collapsed "check failed" (transient network /
 * slow panel) into the same null as "no session", so a single failed
 * validation on launch routed to Login and nothing re-routed
 * afterwards — and the 5 s splash failsafe could fire while the
 * check was still in flight.
 *
 * Fixed contract, proven here through the REAL launch path
 * (AppViewModel + MetaNavHost on the manual compose clock, fake
 * panel service, real DataStore):
 * 1. Token present + panel accepts it → Home, never Login.
 * 2. Token present + panel check fails transiently (every retry) →
 *    Home (optimistic), never Login.
 * 3. No token → Login.
 * 4. Token present + panel 401s it → Login (genuinely logged out).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class SessionRestoreTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** Fake panel service: only authUser/servers/splash matter here. */
    private class FakeService(
        var authUserBehavior: suspend () -> Response<AuthUserResponse> =
            { Response.success(AuthUserResponse(AuthUser(username = "arshia"))) },
    ) : MetaApiService {
        override suspend fun login(body: Map<String, Any?>): Response<LoginResponse> =
            Response.success(LoginResponse())

        override suspend fun authUser(): Response<AuthUserResponse> = authUserBehavior()

        override suspend fun logout(): Response<OkResponse> =
            Response.success(OkResponse(true))

        override suspend fun servers(): Response<ServersResponse> =
            Response.success(serversFixture())

        override suspend fun messages(): Response<MessagesResponse> =
            Response.success(MessagesResponse(emptyList(), null))

        override suspend fun connect(body: Map<String, Any?>): Response<ConnectResponse> =
            Response.success(ConnectResponse("vless://test@127.0.0.1:1#x"))

        override suspend fun redeem(code: String): Response<RedeemResponse> =
            Response.success(RedeemResponse())

        override suspend fun inviteMine(): Response<InviteMineResponse> =
            Response.success(InviteMineResponse(null))

        override suspend fun redeemInvite(code: String): Response<RedeemResponse> =
            Response.success(RedeemResponse())

        override suspend fun fetchSettings(): Response<SettingsResponse> =
            Response.success(SettingsResponse(emptyMap()))

        override suspend fun pushSettings(patch: Map<String, Any?>): Response<SettingsResponse> =
            Response.success(SettingsResponse(emptyMap()))

        override suspend fun fetchNotifications(): Response<NotificationsResponse> =
            Response.success(NotificationsResponse(emptyList(), 0))

        override suspend fun markNotificationRead(id: String): Response<OkResponse> =
            Response.success(OkResponse(true))

        override suspend fun fetchAds(): Response<AdsResponse> =
            Response.success(AdsResponse(emptyMap()))

        override suspend fun postFcmToken(body: Map<String, Any?>): Response<OkResponse> =
            Response.success(OkResponse(true))

        override suspend fun changePassword(
            currentPassword: String,
            newPassword: String,
        ): Response<OkResponse> = Response.success(OkResponse(true))

        override suspend fun fetchSplash(): Response<SplashResponse> =
            Response.success(SplashResponse(SplashSetting()))
    }

    private fun currentRoute(navController: NavHostController?): String? =
        navController?.currentDestination?.route

    /**
     * Drives the real launch path and returns the route the app lands
     * on, plus every route observed along the way (the regression is
     * "Login flashed first" — a final HOME alone would not prove it).
     */
    private fun launchAndObserve(
        container: AppContainer,
        appViewModel: AppViewModel,
    ): Pair<String?, List<String>> {
        composeRule.mainClock.autoAdvance = false
        var navController: NavHostController? = null
        val observed = mutableListOf<String>()
        composeRule.setContent {
            val nc = rememberNavController()
            navController = nc
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                MetaNavHost(appViewModel = appViewModel, container = container, navController = nc)
            }
        }
        // Startup runs on Dispatchers.Main (real time under Robolectric);
        // the compose clock is manual, so poll in real time until the
        // session is KNOWN and startup is done, then drive the beat.
        // The Main looper is PAUSED under Robolectric: a bare
        // Thread.sleep never lets a `delay()` on Main fire, so the
        // retry backoff (1 s + 2 s) in the transient-failure path
        // would never elapse and the poll would hit its deadline.
        // Pump the looper each iteration so Main-dispatcher delays
        // actually advance (2026-12-10 fix for this test's failure).
        val deadline = System.currentTimeMillis() + 30_000
        while (true) {
            currentRoute(navController)?.let { if (observed.lastOrNull() != it) observed += it }
            if (appViewModel.startupDone.value &&
                appViewModel.sessionState.value != AppViewModel.SessionState.UNKNOWN
            ) break
            assertTrue(
                "startup + session decision must complete (sessionState=${appViewModel.sessionState.value}, startupDone=${appViewModel.startupDone.value})",
                System.currentTimeMillis() < deadline,
            )
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            Thread.sleep(50)
        }
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.mainClock.advanceTimeBy(500)
        currentRoute(navController)?.let { if (observed.lastOrNull() != it) observed += it }
        return currentRoute(navController) to observed
    }

    /**
     * Builds the container + AppViewModel with [token] already stored.
     * The seed MUST land before the AppViewModel is created: its init
     * launches startup() immediately, and a token written afterwards
     * is read as "no token" (the exact ANONYMOUS-mislabelling this
     * test used to hit). setTourDone=true so the tour never intercepts
     * the route — the test is about session routing.
     */
    private fun containerWith(service: FakeService, token: String?): Pair<AppContainer, AppViewModel> {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(ctx) { api, prefs ->
            MetaRepository(api, prefs, service)
        }
        runBlocking {
            container.preferencesStore.setToken(token)
            container.preferencesStore.setTourDone(true)
        }
        return container to AppViewModel(container)
    }

    /**
     * The DataStore file is shared across tests in this JVM: a token
     * or tour flag left behind would leak into the next test (a
     * no-token test would read the previous test's token and route
     * Home) and into other test classes. Reset after every test.
     */
    @org.junit.After
    fun resetSharedPrefs() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        runBlocking {
            val prefs = com.meta.vpn.data.PreferencesStore(ctx)
            prefs.setToken(null)
            prefs.setTourDone(false)
        }
    }

    @Test
    fun tokenPresentAndValid_sessionRestoresToHomeNeverLogin() {
        val (container, appViewModel) = containerWith(FakeService(), "valid-token")
        val (route, observed) = launchAndObserve(container, appViewModel)
        assertEquals(AppViewModel.SessionState.AUTHENTICATED, appViewModel.sessionState.value)
        assertFalse("Login must never appear on the launch path", observed.contains(Routes.LOGIN))
        assertEquals(Routes.HOME, route)
    }

    @Test
    fun tokenPresentAndCheckFailsTransiently_stillGoesHomeNeverLogin() {
        val service = FakeService { throw IOException("panel unreachable") }
        val (container, appViewModel) = containerWith(service, "valid-token")
        val (route, observed) = launchAndObserve(container, appViewModel)
        // Optimistic restore: the token was valid last launch, the
        // panel just didn't answer — the user stays in.
        assertEquals(AppViewModel.SessionState.AUTHENTICATED, appViewModel.sessionState.value)
        assertFalse("a transient check failure must never route to Login", observed.contains(Routes.LOGIN))
        assertEquals(Routes.HOME, route)
    }

    @Test
    fun noToken_goesToLogin() {
        val (container, appViewModel) = containerWith(FakeService(), null)
        val (route, observed) = launchAndObserve(container, appViewModel)
        assertEquals(AppViewModel.SessionState.ANONYMOUS, appViewModel.sessionState.value)
        assertEquals(Routes.LOGIN, route)
    }

    @Test
    fun tokenPresentBut401_goesToLogin() {
        val service = FakeService {
            Response.error(401, "{}".toResponseBody("application/json".toMediaType()))
        }
        val (container, appViewModel) = containerWith(service, "revoked-token")
        val (route, observed) = launchAndObserve(container, appViewModel)
        assertEquals(AppViewModel.SessionState.ANONYMOUS, appViewModel.sessionState.value)
        assertEquals(Routes.LOGIN, route)
    }

    companion object {
        fun serversFixture() = ServersResponse(
            categories = listOf(
                ServerCategory(
                    id = JsonPrimitive("app"),
                    name = "سرورهای برنامه",
                    servers = listOf(
                        ServerFolder(
                            id = JsonPrimitive("de"),
                            name = "آلمان",
                            children = listOf(
                                ServerNode(
                                    id = JsonPrimitive("599"),
                                    name = "آلمان · laada-ipfind",
                                    suggested = JsonPrimitive(true),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
    }
}
