package com.meta.vpn

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.data.NotificationsResult
import com.meta.vpn.data.ServerCountry
import com.meta.vpn.data.ServerLeaf
import com.meta.vpn.data.api.AdsResponse
import com.meta.vpn.data.api.AuthUser
import com.meta.vpn.data.api.AuthUserResponse
import com.meta.vpn.data.api.ConnectResponse
import com.meta.vpn.data.api.InviteMineResponse
import com.meta.vpn.data.api.LoginResponse
import com.meta.vpn.data.api.MessagesResponse
import com.meta.vpn.data.api.MetaApiService
import com.meta.vpn.data.api.NotificationItem
import com.meta.vpn.data.api.NotificationsResponse
import com.meta.vpn.data.api.OkResponse
import com.meta.vpn.data.api.RedeemResponse
import com.meta.vpn.data.api.ServersResponse
import com.meta.vpn.data.api.SettingsResponse
import com.meta.vpn.data.api.SplashResponse
import com.meta.vpn.data.api.SplashSetting
import com.meta.vpn.di.AppContainer
import com.meta.vpn.push.FcmManager
import com.meta.vpn.tunnel.TunnelBridge
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.MetaNavHost
import com.meta.vpn.ui.color.ColorPickerScreen
import com.meta.vpn.ui.home.HomeConnectionState
import com.meta.vpn.ui.home.HomeScreen
import com.meta.vpn.ui.home.HomeUiState
import com.meta.vpn.ui.home.HomeViewModel
import com.meta.vpn.ui.home.SelectedServer
import com.meta.vpn.ui.home.HomeStats
import com.meta.vpn.ui.home.formatPingChip
import com.meta.vpn.ui.home.formatSpeedCompact
import com.meta.vpn.ui.messages.DialogMessageDialog
import com.meta.vpn.ui.messages.HomeBannerCard
import com.meta.vpn.ui.messages.InboxItem
import com.meta.vpn.ui.messages.MessagesDataSource
import com.meta.vpn.ui.messages.MessagesScreen
import com.meta.vpn.ui.messages.MessagesViewModel
import com.meta.vpn.ui.messages.NotificationKind
import com.meta.vpn.ui.messages.PushStatus
import com.meta.vpn.ui.navigation.Routes
import com.meta.vpn.ui.profile.ChangePasswordScreen
import com.meta.vpn.ui.profile.ChangePasswordViewModel
import com.meta.vpn.ui.profile.ProfileScreen
import com.meta.vpn.ui.profile.ProfileViewModel
import com.meta.vpn.ui.screens.SplashPlaceholder
import com.meta.vpn.ui.servers.ServersScreen
import com.meta.vpn.ui.servers.ServersUiState
import com.meta.vpn.ui.servers.ServersViewModel
import com.meta.vpn.ui.settings.SettingsScreen
import com.meta.vpn.ui.settings.SettingsViewModel
import com.meta.vpn.ui.splittunnel.SplitTunnelScreen
import com.meta.vpn.ui.splittunnel.SplitTunnelViewModel
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.MetaTheme
import com.meta.vpn.ui.theme.ThemeMode
import com.meta.vpn.ui.tour.TourOverlay
import com.meta.vpn.ui.update.ForcedUpdateScreen
import com.meta.vpn.ui.update.MaintenanceScreen
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import retrofit2.Response

/**
 * Full-screen visual gate (2026-12-09): EVERY Compose screen rendered
 * to PNG and reviewed by eye — the owner rejected build 2bd227e as
 * ugly/broken/slow and ordered «کامپوز رو درست کن با چک تصویری», so no
 * build ships until these screenshots are reviewed.
 *
 * States are installed through the ViewModels' screenshot seams
 * ([HomeViewModel.setScreenshotState], [ServersViewModel.setScreenshotState],
 * [SplitTunnelViewModel.setScreenshotApps]) or a fake
 * [MessagesDataSource] — never through the network (the panel is
 * unreachable in Robolectric; waiting on its timeouts would make the
 * suite slow and flaky). Logged-in Profile/Settings shots seed the
 * profile through [AppViewModel.onLogin] before the screen ViewModels
 * are built, exactly like a real sign-in does.
 *
 * PNGs land in `~/workspace/goals/meta-vpn-android-app/hidden_files/
 * compose-ui/screenshots/` locally, `android/app/build/test-screenshots/`
 * on CI (uploaded as the `meta-vpn-screenshots` artifact).
 *
 * Animated screens (connected / connecting Home) never go idle — they
 * capture with `waitIdle = false` (see [ScreenshotKit]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class AllScreensScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun container(): AppContainer =
        AppContainer(ApplicationProvider.getApplicationContext())

    private fun capture(name: String, waitIdle: Boolean = true) =
        ScreenshotKit.capture(composeRule, name, waitIdle = waitIdle)

    // -- Seed data ---------------------------------------------------------

    private fun countries() = listOf(
        ServerCountry(id = "de", name = "آلمان", flag = "🇩🇪", region = "europe", serverCount = 3),
        ServerCountry(id = "nl", name = "هلند", flag = "🇳🇱", region = "europe", serverCount = 2),
        ServerCountry(id = "tr", name = "ترکیه", flag = "🇹🇷", region = "asia", serverCount = 1),
    )

    private fun leaves() = listOf(
        ServerLeaf(id = "599", countryId = "de", city = "laada-ipfind", suggested = true, pinned = true),
        ServerLeaf(id = "600", countryId = "de", city = "node-2"),
        ServerLeaf(id = "601", countryId = "de", city = "node-3"),
        ServerLeaf(id = "602", countryId = "nl", city = "ams-1"),
        ServerLeaf(id = "603", countryId = "nl", city = "ams-2"),
        ServerLeaf(id = "604", countryId = "tr", city = "ist-1"),
    )

    private fun populatedServers() = ServersUiState(
        isLoading = false,
        loadError = false,
        countries = countries(),
        leaves = leaves(),
        suggestedId = "599",
        selectedServerId = "599",
        starredIds = setOf("600"),
        expandedIds = setOf("de"),
        pings = mapOf("599" to 42L, "602" to 87L),
    )

    private fun selectedServer() = SelectedServer(
        id = "599",
        countryName = "آلمان",
        flag = "🇩🇪",
        label = "laada-ipfind",
        isSuggested = true,
    )

    private fun meteredProfile() = AuthUser(
        username = "app_test",
        planType = "ماهانه",
        remainingGb = 12.5,
        totalQuotaGb = 30.0,
        usedGb = 17.5,
        isUnlimited = false,
        remainingDays = 7.0,
        activeDevices = 2,
        maxDevices = 3,
    )

    private fun unlimitedProfile() = AuthUser(
        username = "app_test",
        planType = "نامحدود",
        remainingGb = null,
        totalQuotaGb = null,
        usedGb = 5.0,
        isUnlimited = true,
        remainingDays = 30.0,
        activeDevices = 1,
        maxDevices = 2,
    )

    private class FakeMessages(
        var result: NotificationsResult = NotificationsResult(emptyList(), 0),
        var fetchError: Exception? = null,
        var pushStatus: PushStatus = PushStatus.OK,
    ) : MessagesDataSource {
        override val fcmEvents: SharedFlow<FcmManager.FcmEvent> =
            MutableSharedFlow(extraBufferCapacity = 8)

        override suspend fun fetchNotifications(): NotificationsResult {
            fetchError?.let { throw it }
            return result
        }

        override suspend fun markRead(id: String) = Unit
        override suspend fun fetchSplash(): SplashSetting = SplashSetting()
        override suspend fun evaluatePushStatus(): PushStatus = pushStatus
    }

    /**
     * Fake panel service for the invite screenshot state: the settings
     * answer enables invites with a 5 GB panel reward, and the invite
     * endpoint returns the caller's own code. Every other endpoint is
     * unused by Profile — except the three AppViewModel's startup
     * reaches through the same container (splash, notifications, FCM
     * token): those return empty successes, NOT TODO() — a TODO()
     * throws an Error that escapes the production `catch (_: Exception)`
     * guards and fails the suite as an uncaught exception.
     */
    private class FakeInviteService : MetaApiService {
        override suspend fun login(body: Map<String, Any?>): Response<LoginResponse> = TODO()
        override suspend fun authUser(): Response<AuthUserResponse> = TODO()
        override suspend fun logout(): Response<OkResponse> = TODO()
        override suspend fun servers(): Response<ServersResponse> = TODO()
        override suspend fun messages(): Response<MessagesResponse> = TODO()
        override suspend fun connect(body: Map<String, Any?>): Response<ConnectResponse> = TODO()
        override suspend fun redeem(code: String): Response<RedeemResponse> = TODO()
        override suspend fun inviteMine(): Response<InviteMineResponse> =
            Response.success(InviteMineResponse("META-ABC123"))
        override suspend fun redeemInvite(code: String): Response<RedeemResponse> = TODO()
        override suspend fun fetchSettings(): Response<SettingsResponse> =
            Response.success(
                SettingsResponse(
                    mapOf(
                        "invite_enabled" to JsonPrimitive(true),
                        "invite_reward_gb" to JsonPrimitive(5),
                    ),
                ),
            )
        override suspend fun pushSettings(patch: Map<String, Any?>): Response<SettingsResponse> = TODO()
        override suspend fun fetchNotifications(): Response<NotificationsResponse> =
            Response.success(NotificationsResponse(notifications = emptyList(), unreadCount = 0))
        override suspend fun markNotificationRead(id: String): Response<OkResponse> = TODO()
        override suspend fun fetchAds(): Response<AdsResponse> = TODO()
        override suspend fun postFcmToken(body: Map<String, Any?>): Response<OkResponse> =
            Response.success(OkResponse(ok = true))
        override suspend fun changePassword(
            currentPassword: String,
            newPassword: String,
        ): Response<OkResponse> = TODO()
        override suspend fun fetchSplash(): Response<SplashResponse> =
            Response.success(SplashResponse(SplashSetting()))
    }

    private fun notificationItem(id: Int, kind: String, read: Boolean = false) =
        NotificationItem(
            id = JsonPrimitive(id),
            title = "پیام $id",
            body = "متن پیام شماره $id برای بررسی نمایش در صندوق پیام‌ها.",
            kind = kind,
            createdAt = "2026-12-09 00:22:49",
            read = read,
            buttonText = "باشه",
            buttonAction = "dismiss",
            actionUrl = "",
            actionLabel = "مشاهده",
        )

    private fun inboxItems() = NotificationsResult(
        items = listOf(
            notificationItem(1, "info"),
            notificationItem(2, "dialog"),
            notificationItem(3, "banner"),
            notificationItem(4, "info", read = true),
        ),
        unreadCount = 3,
    )

    private fun dialogItem() = InboxItem(
        id = "2",
        title = "پیام سرور",
        body = "نسخهٔ جدیدی از Meta VPN منتشر شده است؛ برای بهترین تجربه، برنامه را به‌روز کنید.",
        kind = NotificationKind.DIALOG,
        buttonText = "باشه",
        buttonAction = "dismiss",
        actionUrl = "",
        actionLabel = "",
        dateText = "۲۰۲۶-۱۲-۰۹ ۰۰:۲۲",
        read = false,
    )

    private fun bannerItem() = InboxItem(
        id = "3",
        title = "پیشنهاد ویژه",
        body = "سرورهای جدید آلمان اضافه شد؛ سرعت بیشتر، پایداری بهتر.",
        kind = NotificationKind.BANNER,
        buttonText = "",
        buttonAction = "dismiss",
        actionUrl = "",
        actionLabel = "مشاهده",
        dateText = "۲۰۲۶-۱۲-۰۹ ۰۰:۲۲",
        read = false,
    )

    // -- Home: connected / connecting / disconnected-with-server ---------

    @Test
    fun home_connected_light() {
        val c = container()
        val vm = HomeViewModel(c)
        vm.setScreenshotState(
            HomeUiState(
                connection = HomeConnectionState.CONNECTED,
                selectedServer = selectedServer(),
                serversLoading = false,
            ),
            timer = "۰۰:۰۵:۲۳",
            stats = HomeStats(
                download = formatSpeedCompact(37_500L),
                upload = formatSpeedCompact(8_400L),
                ping = formatPingChip(42L),
            ),
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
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
        capture("home-connected-light", waitIdle = false)
    }

    @Test
    fun home_connected_dark() {
        val c = container()
        val vm = HomeViewModel(c)
        vm.setScreenshotState(
            HomeUiState(
                connection = HomeConnectionState.CONNECTED,
                selectedServer = selectedServer(),
                serversLoading = false,
            ),
            timer = "۰۰:۰۵:۲۳",
            stats = HomeStats(
                download = formatSpeedCompact(37_500L),
                upload = formatSpeedCompact(8_400L),
                ping = formatPingChip(42L),
            ),
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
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
        capture("home-connected-dark", waitIdle = false)
    }

    @Test
    fun home_connecting_light() {
        val c = container()
        val vm = HomeViewModel(c)
        vm.setScreenshotState(
            HomeUiState(
                connection = HomeConnectionState.CONNECTING,
                selectedServer = selectedServer(),
                serversLoading = false,
            ),
            timer = "۰۰:۰۰:۰۰",
            stats = null,
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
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
        capture("home-connecting-light", waitIdle = false)
    }

    @Test
    fun home_empty_light() {
        // Honest empty state (no servers at all): the plain Home
        // tests cannot show it — the panel fetch hangs in Robolectric
        // on this VM, so they capture the loading spinner instead.
        val c = container()
        val vm = HomeViewModel(c)
        vm.setScreenshotState(
            HomeUiState(
                connection = HomeConnectionState.DISCONNECTED,
                selectedServer = null,
                serversLoading = false,
            ),
            timer = "۰۰:۰۰:۰۰",
            stats = null,
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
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
        capture("home-empty-light")
    }

    @Test
    fun home_disconnected_server_light() {
        val c = container()
        val vm = HomeViewModel(c)
        vm.setScreenshotState(
            HomeUiState(
                connection = HomeConnectionState.DISCONNECTED,
                selectedServer = selectedServer(),
                serversLoading = false,
            ),
            timer = "۰۰:۰۰:۰۰",
            stats = HomeStats(ping = formatPingChip(42L)),
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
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
        capture("home-server-light")
    }

    @Test
    fun home_disconnected_server_dark() {
        val c = container()
        val vm = HomeViewModel(c)
        vm.setScreenshotState(
            HomeUiState(
                connection = HomeConnectionState.DISCONNECTED,
                selectedServer = selectedServer(),
                serversLoading = false,
            ),
            timer = "۰۰:۰۰:۰۰",
            stats = HomeStats(ping = formatPingChip(42L)),
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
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
        capture("home-server-dark")
    }

    @Test
    fun home_banner_light() {
        val c = container()
        val homeVm = HomeViewModel(c)
        homeVm.setScreenshotState(
            HomeUiState(
                connection = HomeConnectionState.DISCONNECTED,
                selectedServer = selectedServer(),
                serversLoading = false,
            ),
            timer = "۰۰:۰۰:۰۰",
            stats = HomeStats(ping = formatPingChip(42L)),
        )
        val messagesVm = MessagesViewModel(FakeMessages(result = inboxItems()))
        runBlocking { messagesVm.refresh() }
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                HomeScreen(
                    container = c,
                    onNavigateToServers = {},
                    onNavigateToProfile = {},
                    onNavigateToSettings = {},
                    homeViewModel = homeVm,
                    messagesViewModel = messagesVm,
                )
            }
        }
        // Pulsing suggested dot is an infinite animation — no waitForIdle.
        capture("home-banner-light", waitIdle = false)
    }

    private fun longSelectedServer() = SelectedServer(
        id = "601",
        countryName = "انگلیس",
        flag = "🇬🇧",
        label = "England 2 – London",
        isSuggested = false,
    )

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun home_connected_360() {
        // Long name at 360dp: the redesigned card (stat cards on top,
        // full-width name, ping chip below) must show the whole name
        // and unclipped stat values — the old single-row layout cut
        // the name to «انگلیس – ان...» and the speed chip to «KB...».
        val c = container()
        val vm = HomeViewModel(c)
        vm.setScreenshotState(
            HomeUiState(
                connection = HomeConnectionState.CONNECTED,
                selectedServer = longSelectedServer(),
                serversLoading = false,
            ),
            timer = "۰۰:۰۵:۲۳",
            stats = HomeStats(
                download = formatSpeedCompact(37_500L),
                upload = formatSpeedCompact(8_400L),
                ping = formatPingChip(42L),
            ),
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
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
        capture("home-connected-360", waitIdle = false)
    }

    @Test
    fun home_expiry_banner_light() {
        // Expiry in 2 days: the banner strip shows under the header
        // with the real days remaining; the stat cards still show
        // «—» while disconnected and the ping chip shows the measured ping.
        val c = container()
        val vm = HomeViewModel(c)
        vm.setScreenshotState(
            HomeUiState(
                connection = HomeConnectionState.DISCONNECTED,
                selectedServer = selectedServer(),
                serversLoading = false,
            ),
            timer = "۰۰:۰۰:۰۰",
            stats = HomeStats(ping = formatPingChip(42L)),
        )
        val expiry = java.time.LocalDate.now().plusDays(2).toString()
        val profile = MutableStateFlow<AuthUser?>(AuthUser(username = "app_test", expiryDate = expiry))
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                HomeScreen(
                    container = c,
                    onNavigateToServers = {},
                    onNavigateToProfile = {},
                    onNavigateToSettings = {},
                    homeViewModel = vm,
                    messagesViewModel = null,
                    profile = profile,
                )
            }
        }
        capture("home-expiry-banner-light")
    }

    @Test
    fun home_expiry_far_light() {
        // Expiry in 30 days: NO banner — the strip stays exactly as
        // it is (status pill only).
        val c = container()
        val vm = HomeViewModel(c)
        vm.setScreenshotState(
            HomeUiState(
                connection = HomeConnectionState.DISCONNECTED,
                selectedServer = selectedServer(),
                serversLoading = false,
            ),
            timer = "۰۰:۰۰:۰۰",
            stats = HomeStats(ping = formatPingChip(42L)),
        )
        val expiry = java.time.LocalDate.now().plusDays(30).toString()
        val profile = MutableStateFlow<AuthUser?>(AuthUser(username = "app_test", expiryDate = expiry))
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                HomeScreen(
                    container = c,
                    onNavigateToServers = {},
                    onNavigateToProfile = {},
                    onNavigateToSettings = {},
                    homeViewModel = vm,
                    messagesViewModel = null,
                    profile = profile,
                )
            }
        }
        capture("home-expiry-far-light")
    }

    // -- Servers -----------------------------------------------------------

    @Test
    fun servers_populated_light() {
        val c = container()
        val homeVm = HomeViewModel(c)
        val vm = ServersViewModel(c.repository, c.tunnelBridge, c.preferencesStore, homeVm)
        vm.setScreenshotState(populatedServers())
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = {})
            }
        }
        capture("servers-light")
    }

    @Test
    fun servers_populated_dark() {
        val c = container()
        val homeVm = HomeViewModel(c)
        val vm = ServersViewModel(c.repository, c.tunnelBridge, c.preferencesStore, homeVm)
        vm.setScreenshotState(populatedServers())
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = {})
            }
        }
        capture("servers-dark")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun servers_populated_360() {
        val c = container()
        val homeVm = HomeViewModel(c)
        val vm = ServersViewModel(c.repository, c.tunnelBridge, c.preferencesStore, homeVm)
        vm.setScreenshotState(populatedServers())
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = {})
            }
        }
        capture("servers-360")
    }

    @Test
    fun servers_header_pinging_light() {
        // Header buttons (2026-12-10): ping-all in flight — the ping
        // button shows a spinner and the live «در حال پینگ… n/m»
        // count under the buttons; refresh stays available.
        val c = container()
        val homeVm = HomeViewModel(c)
        val vm = ServersViewModel(c.repository, c.tunnelBridge, c.preferencesStore, homeVm)
        vm.setScreenshotState(
            populatedServers().copy(pingAllRunning = true, pingAllDone = 3, pingAllTotal = 6),
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = {})
            }
        }
        capture("servers-header-pinging-light")
    }

    @Test
    fun servers_ping_all_done_light() {
        // Ping-all COMPLETED (2026-12-11): every leaf has a measured
        // ping in state.pings and the run is finished — each visible
        // server row AND the featured card must show its own ping.
        // No leaf without a measurement shows a number.
        val c = container()
        val homeVm = HomeViewModel(c)
        val vm = ServersViewModel(c.repository, c.tunnelBridge, c.preferencesStore, homeVm)
        vm.setScreenshotState(
            populatedServers().copy(
                pings = mapOf(
                    "599" to 42L, "600" to 87L, "601" to 120L,
                    "602" to 65L, "603" to 210L, "604" to 155L,
                ),
            ),
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = {})
            }
        }
        capture("servers-ping-all-done-light")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun servers_ping_all_done_360() {
        // Same ping-all completion state at 360dp: the per-row ping
        // chips must stay legible with no overlap/clipping.
        val c = container()
        val homeVm = HomeViewModel(c)
        val vm = ServersViewModel(c.repository, c.tunnelBridge, c.preferencesStore, homeVm)
        vm.setScreenshotState(
            populatedServers().copy(
                pings = mapOf(
                    "599" to 42L, "600" to 87L, "601" to 120L,
                    "602" to 65L, "603" to 210L, "604" to 155L,
                ),
            ),
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = {})
            }
        }
        capture("servers-ping-all-done-360")
    }

    @Test
    fun servers_empty_light() {
        val c = container()
        val homeVm = HomeViewModel(c)
        val vm = ServersViewModel(c.repository, c.tunnelBridge, c.preferencesStore, homeVm)
        vm.setScreenshotState(ServersUiState(isLoading = false, loadError = false))
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = {})
            }
        }
        capture("servers-empty-light")
    }

    @Test
    fun servers_error_light() {
        val c = container()
        val homeVm = HomeViewModel(c)
        val vm = ServersViewModel(c.repository, c.tunnelBridge, c.preferencesStore, homeVm)
        vm.setScreenshotState(ServersUiState(isLoading = false, loadError = true))
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = {})
            }
        }
        capture("servers-error-light")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun servers_cached_refreshing_360() {
        // Bug-3 fix (2026-12-09): the cached list renders instantly
        // while the background refresh runs — the thin progress bar
        // under the header must be visible over the populated list,
        // never a bare spinner.
        val c = container()
        val homeVm = HomeViewModel(c)
        val vm = ServersViewModel(c.repository, c.tunnelBridge, c.preferencesStore, homeVm)
        vm.setScreenshotState(populatedServers().copy(isRefreshing = true))
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = {})
            }
        }
        // Default capture (waitIdle = true): the refreshing animations
        // never idle, so waitForIdle times out — but the clock-pumping
        // while waiting is what lets the LazyColumn lay its items out
        // for the draw (waitIdle = false + 3 pumped frames captured
        // the list blank). ScreenshotKit swallows the timeout.
        capture("servers-cached-refreshing-360")
    }

    @Test
    fun servers_cached_refreshing_light() {
        // Same state as servers_cached_refreshing_360 at the default
        // w411dp width: cached list + thin progress bar under the
        // header. (The old note here claiming w411dp renders this
        // screen's LazyColumn blank predated the screenshotFrozen
        // guard fix in ServersViewModel.load — the populated w411dp
        // captures render now, so this variant produces a real PNG.)
        val c = container()
        val homeVm = HomeViewModel(c)
        val vm = ServersViewModel(c.repository, c.tunnelBridge, c.preferencesStore, homeVm)
        vm.setScreenshotState(populatedServers().copy(isRefreshing = true))
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = {})
            }
        }
        capture("servers-cached-refreshing-light")
    }

    // -- Settings ----------------------------------------------------------

    @Test
    fun settings_light() {
        val c = container()
        val appViewModel = AppViewModel(c)
        val vm = SettingsViewModel(c, appViewModel)
        composeRule.setContent {
            val navController = rememberNavController()
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                SettingsScreen(viewModel = vm, navController = navController)
            }
        }
        capture("settings-light")
    }

    @Test
    fun settings_dark() {
        val c = container()
        val appViewModel = AppViewModel(c)
        val vm = SettingsViewModel(c, appViewModel)
        composeRule.setContent {
            val navController = rememberNavController()
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                SettingsScreen(viewModel = vm, navController = navController)
            }
        }
        capture("settings-dark")
    }

    @Test
    fun settings_loggedin_light() {
        val c = container()
        val appViewModel = AppViewModel(c)
        appViewModel.setScreenshotSession(meteredProfile())
        appViewModel.setTestUnreadCount(3)
        val vm = SettingsViewModel(c, appViewModel)
        composeRule.setContent {
            val navController = rememberNavController()
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                SettingsScreen(viewModel = vm, navController = navController)
            }
        }
        capture("settings-loggedin-light")
        // The inbox row («پیام‌های روز» + unread badge «۳») lives in
        // section 4, below the fold — swipe up first: a LazyColumn
        // only composes visible items, so performScrollTo() on the
        // not-yet-composed row throws "could not find any node".
        repeat(3) {
            composeRule.onRoot().performTouchInput { swipeUp() }
            composeRule.mainClock.advanceTimeBy(500)
        }
        composeRule.onNodeWithText("پیام‌های روز").performScrollTo()
        capture("settings-loggedin-bottom-light")
    }

    @Test
    fun settings_blue_light() {
        // Non-mint accent at full strength: no mint green may remain
        // anywhere (the 2026-12-09 «سبز میمونه توش» fix).
        val c = container()
        runBlocking { c.preferencesStore.setAccent("blue") }
        val appViewModel = AppViewModel(c)
        val vm = SettingsViewModel(c, appViewModel)
        composeRule.setContent {
            val navController = rememberNavController()
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.BLUE) {
                SettingsScreen(viewModel = vm, navController = navController)
            }
        }
        capture("settings-blue-light")
    }

    @Test
    fun settings_custom_light() {
        // Custom colour («رنگ دلخواه») at full preset strength.
        val c = container()
        runBlocking {
            c.preferencesStore.setCustomColor("#f97316")
            c.preferencesStore.setAccent("custom")
        }
        val appViewModel = AppViewModel(c)
        val vm = SettingsViewModel(c, appViewModel)
        composeRule.setContent {
            val navController = rememberNavController()
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.CUSTOM, customColor = "#f97316") {
                SettingsScreen(viewModel = vm, navController = navController)
            }
        }
        capture("settings-custom-light")
    }

    // -- Profile -----------------------------------------------------------

    @Test
    fun profile_loggedout_light() {
        val c = container()
        val appViewModel = AppViewModel(c)
        val vm = ProfileViewModel(c, appViewModel)
        composeRule.setContent {
            val navController = rememberNavController()
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ProfileScreen(viewModel = vm, navController = navController)
            }
        }
        capture("profile-loggedout-light")
    }

    @Test
    fun profile_loggedout_dark() {
        val c = container()
        val appViewModel = AppViewModel(c)
        val vm = ProfileViewModel(c, appViewModel)
        composeRule.setContent {
            val navController = rememberNavController()
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                ProfileScreen(viewModel = vm, navController = navController)
            }
        }
        capture("profile-loggedout-dark")
    }

    @Test
    fun profile_metered_light() {
        val c = container()
        runBlocking { c.preferencesStore.setIdentity("app_test") }
        val appViewModel = AppViewModel(c)
        appViewModel.setScreenshotSession(meteredProfile())
        val vm = ProfileViewModel(c, appViewModel)
        composeRule.setContent {
            val navController = rememberNavController()
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ProfileScreen(viewModel = vm, navController = navController)
            }
        }
        capture("profile-metered-light")
    }

    @Test
    fun profile_unlimited_dark() {
        val c = container()
        runBlocking { c.preferencesStore.setIdentity("app_test") }
        val appViewModel = AppViewModel(c)
        appViewModel.setScreenshotSession(unlimitedProfile())
        val vm = ProfileViewModel(c, appViewModel)
        composeRule.setContent {
            val navController = rememberNavController()
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                ProfileScreen(viewModel = vm, navController = navController)
            }
        }
        capture("profile-unlimited-dark")
    }

    @Test
    fun profile_invite_light() {
        // Invite friends: the fake settings answer enables invites with
        // a 5 GB panel reward, and the fake invite endpoint returns the
        // caller's own code — the section stays hidden until the
        // settings fetch answers, so the test waits for the ViewModel
        // state before capturing.
        val c = AppContainer(ApplicationProvider.getApplicationContext()) { api, prefs ->
            MetaRepository(api, prefs, FakeInviteService())
        }
        runBlocking { c.preferencesStore.setIdentity("app_test") }
        val appViewModel = AppViewModel(c)
        appViewModel.setScreenshotSession(meteredProfile())
        val vm = ProfileViewModel(c, appViewModel)
        composeRule.setContent {
            val navController = rememberNavController()
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ProfileScreen(viewModel = vm, navController = navController)
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            vm.inviteEnabled.value == true && vm.myInviteCode.value == "META-ABC123"
        }
        capture("profile-invite-light")
    }

    // -- Messages / dialog / banner ----------------------------------------

    @Test
    fun messages_populated_light() {
        val c = container()
        val vm = MessagesViewModel(FakeMessages(result = inboxItems()))
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                MessagesScreen(viewModel = vm, onBack = {}, onNavigateHome = {})
            }
        }
        capture("messages-light")
    }

    @Test
    fun messages_populated_dark() {
        val c = container()
        val vm = MessagesViewModel(FakeMessages(result = inboxItems()))
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                MessagesScreen(viewModel = vm, onBack = {}, onNavigateHome = {})
            }
        }
        capture("messages-dark")
    }

    @Test
    fun messages_empty_light() {
        val c = container()
        val vm = MessagesViewModel(FakeMessages())
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                MessagesScreen(viewModel = vm, onBack = {}, onNavigateHome = {})
            }
        }
        capture("messages-empty-light")
    }

    @Test
    fun messages_error_light() {
        val c = container()
        val vm = MessagesViewModel(FakeMessages(fetchError = RuntimeException("down")))
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                MessagesScreen(viewModel = vm, onBack = {}, onNavigateHome = {})
            }
        }
        capture("messages-error-light")
    }

    @Test
    fun dialog_light() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                DialogMessageDialog(
                    item = dialogItem(),
                    showResellerNote = false,
                    onDismiss = {},
                    onAction = {},
                )
            }
        }
        capture("dialog-light")
    }

    @Test
    fun dialog_reseller_light() {
        // `update` action with no panel link: no action button, the
        // reseller note shows instead (never a dead link).
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                DialogMessageDialog(
                    item = dialogItem().copy(buttonAction = "update", buttonText = ""),
                    showResellerNote = true,
                    onDismiss = {},
                    onAction = {},
                )
            }
        }
        capture("dialog-reseller-light")
    }

    @Test
    fun dialog_dark() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                DialogMessageDialog(
                    item = dialogItem(),
                    showResellerNote = false,
                    onDismiss = {},
                    onAction = {},
                )
            }
        }
        capture("dialog-dark")
    }

    @Test
    fun banner_card_light() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                Box(modifier = Modifier.fillMaxSize()) {
                    HomeBannerCard(
                        item = bannerItem(),
                        onDismiss = {},
                        onBodyClick = {},
                    )
                }
            }
        }
        capture("banner-card-light")
    }

    // -- Tour --------------------------------------------------------------

    @Test
    fun tour_step0_light() {
        // Same target as tour_step0_ring: the light step-0 render
        // must prove its ring too — the old null-bounds version
        // rendered dim + card only and could not verify the ring
        // in light (same harness gap as tour-step2-dark).
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                TourOverlay(
                    stepIndex = 0,
                    targetBounds = Rect(20f, 150f, 390f, 210f),
                    onNext = {},
                    onSkip = {},
                )
            }
        }
        capture("tour-step0-light")
    }

    @Test
    fun tour_step0_ring_light() {
        // With a reported target (power button): the highlight ring
        // must draw around it. NOTE (found by this gate): no screen
        // ever reports an anchor, so in the real app the ring NEVER
        // appears — see the fix that attaches tourAnchor() to the
        // power button / first pinned row / theme control.
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                TourOverlay(
                    stepIndex = 0,
                    targetBounds = Rect(105f, 350f, 305f, 550f),
                    onNext = {},
                    onSkip = {},
                )
            }
        }
        capture("tour-step0-ring-light")
    }

    // Tour rings (2026-12-10, 4-step reorder): EVERY step is
    // rendered WITH a reported target rect, so its highlight ring
    // must be visible in the PNG. The old step-2 test passed null
    // bounds — that is how the theme step shipped a tour-step2-dark
    // with no ring at all: the harness never supplied bounds for it.
    @Test
    fun tour_step0_ring() {
        // Step 0: themes (Settings theme control).
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                TourOverlay(
                    stepIndex = 0,
                    targetBounds = Rect(20f, 150f, 390f, 210f),
                    onNext = {},
                    onSkip = {},
                )
            }
        }
        capture("tour-step0")
    }

    @Test
    fun tour_step1_ring() {
        // Step 1: servers (first pinned row).
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                TourOverlay(
                    stepIndex = 1,
                    targetBounds = Rect(20f, 300f, 390f, 360f),
                    onNext = {},
                    onSkip = {},
                )
            }
        }
        capture("tour-step1")
    }

    @Test
    fun tour_step2_ring() {
        // Step 2: the two new header buttons (Refresh + Ping-all).
        // Measured from the servers-light render (2026-12-11, after
        // the buttons moved left beside the avatar): the buttons
        // column spans x 64..144, y 12..52 at the default 411dp
        // width (glyph pixels 76..133 x 24..39). The live tour
        // reports the real bounds via Modifier.tourAnchor — this
        // rect is only the overlay-only stand-in.
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                TourOverlay(
                    stepIndex = 2,
                    targetBounds = Rect(64f, 12f, 144f, 52f),
                    onNext = {},
                    onSkip = {},
                )
            }
        }
        capture("tour-step2")
    }

    @Test
    fun tour_step3_ring() {
        // Step 3: connect button LAST (Home power button).
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                TourOverlay(
                    stepIndex = 3,
                    targetBounds = Rect(105f, 350f, 305f, 550f),
                    onNext = {},
                    onSkip = {},
                )
            }
        }
        capture("tour-step3")
    }

    @Test
    fun tour_step2_dark() {
        // Same target as the light step-2 test: the dark render
        // must prove its ring too. The old null-bounds version
        // rendered no hole and no ring at all, so dark was never
        // actually verifiable (round-39 gate gap).
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                TourOverlay(
                    stepIndex = 2,
                    targetBounds = Rect(64f, 12f, 144f, 52f),
                    onNext = {},
                    onSkip = {},
                )
            }
        }
        capture("tour-step2-dark")
    }

    // -- Colour picker -----------------------------------------------------

    @Test
    fun colorpicker_light() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ColorPickerScreen(initialHex = "#3b82f6", dark = false, onCancel = {}, onConfirm = {})
            }
        }
        capture("colorpicker-light")
    }

    @Test
    fun colorpicker_dark() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                ColorPickerScreen(initialHex = "#2dbe8c", dark = true, onCancel = {}, onConfirm = {})
            }
        }
        capture("colorpicker-dark")
    }

    @Test
    fun splash_custom_accent_light() {
        // Mint-flash fix (2026-12-10): the branded splash with a
        // non-mint custom accent (blue) must render in that accent
        // from its first frame — never mint. The OS splash is neutral
        // now and MainActivity holds it until the theme loads, so the
        // first painted Compose frame already carries the real colour.
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.CUSTOM, customColor = "#3b82f6") {
                SplashPlaceholder()
            }
        }
        capture("splash-custom-accent-light")
    }

    // Bug 4 visual gate: picker in light + dark at 360px and 393px
    // widths, each with a distinct hue so the thumb positions (the
    // RTL mirror bug) are checkable by eye.

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun colorpicker_light_360() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ColorPickerScreen(initialHex = "#3b82f6", dark = false, onCancel = {}, onConfirm = {})
            }
        }
        capture("colorpicker-light-360")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun colorpicker_dark_360() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                ColorPickerScreen(initialHex = "#2dbe8c", dark = true, onCancel = {}, onConfirm = {})
            }
        }
        capture("colorpicker-dark-360")
    }

    @Test
    @Config(qualifiers = "w393dp-h852dp")
    fun colorpicker_light_393() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ColorPickerScreen(initialHex = "#f97316", dark = false, onCancel = {}, onConfirm = {})
            }
        }
        capture("colorpicker-light-393")
    }

    @Test
    @Config(qualifiers = "w393dp-h852dp")
    fun colorpicker_dark_393() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                ColorPickerScreen(initialHex = "#8b5cf6", dark = true, onCancel = {}, onConfirm = {})
            }
        }
        capture("colorpicker-dark-393")
    }

    // -- Split tunnel ------------------------------------------------------

    @Test
    fun splittunnel_populated_light() {
        val c = container()
        val vm = SplitTunnelViewModel(c)
        vm.setScreenshotApps(
            listOf(
                TunnelBridge.InstalledApp("com.bale.ai", "بله"),
                TunnelBridge.InstalledApp("com.bank.mellat", "بانک ملت"),
                TunnelBridge.InstalledApp("com.google.android.youtube", "یوتیوب"),
            ),
            setOf("com.bale.ai"),
        )
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                SplitTunnelScreen(viewModel = vm, onBack = {})
            }
        }
        capture("splittunnel-light")
    }

    @Test
    fun splittunnel_empty_light() {
        val c = container()
        val vm = SplitTunnelViewModel(c)
        vm.setScreenshotApps(emptyList(), emptySet())
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                SplitTunnelScreen(viewModel = vm, onBack = {})
            }
        }
        capture("splittunnel-empty-light")
    }

    // -- Forced update / maintenance ---------------------------------------

    @Test
    fun update_forced_light() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ForcedUpdateScreen(
                    forced = true,
                    minVersion = 2,
                    link = "https://meta.socialito.shop/meta.apk",
                    onDownloadClick = {},
                    onDismiss = {},
                )
            }
        }
        capture("update-forced-light")
    }

    @Test
    fun update_forced_nolink_light() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ForcedUpdateScreen(
                    forced = true,
                    minVersion = 2,
                    link = null,
                    onDownloadClick = {},
                    onDismiss = {},
                )
            }
        }
        capture("update-forced-nolink-light")
    }

    @Test
    fun update_optional_light() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ForcedUpdateScreen(
                    forced = false,
                    minVersion = null,
                    link = "https://meta.socialito.shop/meta.apk",
                    onDownloadClick = {},
                    onDismiss = {},
                )
            }
        }
        capture("update-optional-light")
    }

    @Test
    fun update_forced_dark() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                ForcedUpdateScreen(
                    forced = true,
                    minVersion = 2,
                    link = "https://meta.socialito.shop/meta.apk",
                    onDownloadClick = {},
                    onDismiss = {},
                )
            }
        }
        capture("update-forced-dark")
    }

    @Test
    fun maintenance_light() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                MaintenanceScreen(
                    message = "سرور متا موقتاً در دست تعمیر است؛ لطفاً کمی بعد دوباره تلاش کنید.",
                    retrying = false,
                    onRetry = {},
                )
            }
        }
        capture("maintenance-light")
    }

    @Test
    fun maintenance_dark() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                MaintenanceScreen(
                    message = null,
                    retrying = false,
                    onRetry = {},
                )
            }
        }
        capture("maintenance-dark")
    }

    // -- Sub-screens ---------------------------------------------------------

    @Test
    fun changepassword_light() {
        val c = container()
        val vm = ChangePasswordViewModel(c.repository)
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ChangePasswordScreen(viewModel = vm, onBack = {}, onSuccess = {})
            }
        }
        capture("changepassword-light")
    }

    // -- Bottom nav (real NavHost) ------------------------------------------

    @Test
    fun navhost_bottomnav_light() {
        val c = container()
        val appViewModel = AppViewModel(c)
        var navController: androidx.navigation.NavHostController? = null
        composeRule.setContent {
            val nc = rememberNavController()
            navController = nc
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                MetaNavHost(appViewModel = appViewModel, container = c, navController = nc)
            }
        }
        // Do NOT wait for startupDone: AppViewModel.startup() awaits
        // the panel splash fetch, which hangs in Robolectric on this
        // VM (direct egress is blackholed; DNS/connect never settles
        // inside the 60 s wait — the same reason the plain Home shots
        // capture the loading state). The splash LaunchedEffect waits
        // on the same flag, so it can never override our navigation
        // during this test; navigating directly is the honest shot.
        composeRule.waitUntil(timeoutMillis = 10_000) { navController != null }
        val nc = navController ?: error("no navController")
        // Force HOME (the splash would route a logged-out user to
        // TOUR/LOGIN once startup finishes on a real device).
        // Advance the COMPOSE clock (not Thread.sleep): the NavHost
        // enter/exit fade runs on the test clock, so wall-clock sleeps
        // leave the transition stuck at its start and the capture
        // shows the splash cross-fading over the destination.
        composeRule.runOnUiThread { nc.navigate(Routes.HOME) }
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.runOnUiThread {
            if (nc.currentDestination?.route != Routes.HOME) nc.navigate(Routes.HOME)
        }
        composeRule.mainClock.advanceTimeBy(1_500)
        capture("navhost-home-light", waitIdle = false)
        composeRule.runOnUiThread { nc.navigate(Routes.SETTINGS) }
        composeRule.mainClock.advanceTimeBy(2_000)
        capture("navhost-settings-light", waitIdle = false)
    }

    // -- Branded splash (Bug 2 visual gate) ---------------------------------
    // The splash route itself was never rendered by any screenshot test
    // (the NavHost tests navigate past it by design), so Bug 2's fix —
    // the branded splash actually showing — had unit-test proof only.
    // These capture SplashPlaceholder directly: mint gradient, glowing
    // M, two expanding rings, title, subtitle, three bouncing dots.
    // Infinite animations → waitIdle = false; advance the clock so the
    // rings/dots are mid-flight in the capture.

    @Test
    fun splash_light() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                SplashPlaceholder()
            }
        }
        composeRule.mainClock.advanceTimeBy(800)
        capture("splash-light", waitIdle = false)
    }

    @Test
    fun splash_dark() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                SplashPlaceholder()
            }
        }
        composeRule.mainClock.advanceTimeBy(800)
        capture("splash-dark", waitIdle = false)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun splash_light_360() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                SplashPlaceholder()
            }
        }
        composeRule.mainClock.advanceTimeBy(800)
        capture("splash-light-360", waitIdle = false)
    }

    @Test
    @Config(qualifiers = "w393dp-h852dp")
    fun splash_dark_393() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                SplashPlaceholder()
            }
        }
        composeRule.mainClock.advanceTimeBy(800)
        capture("splash-dark-393", waitIdle = false)
    }

    // -- Branded splash, Bug 2 round 2 (splash2-) ---------------------------
    // The OS splash must match this first frame exactly (see
    // SplashHoldThemeTest.launchSplash_matchesBrandedFirstFrame): mint
    // gradient top BrandMint, bare white M, title, subtitle, dots. These
    // four capture every size/theme combination the gate reviews.

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun splash2_light_360() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                SplashPlaceholder()
            }
        }
        composeRule.mainClock.advanceTimeBy(800)
        capture("splash2-light-360", waitIdle = false)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun splash2_dark_360() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                SplashPlaceholder()
            }
        }
        composeRule.mainClock.advanceTimeBy(800)
        capture("splash2-dark-360", waitIdle = false)
    }

    @Test
    @Config(qualifiers = "w393dp-h852dp")
    fun splash2_light_393() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                SplashPlaceholder()
            }
        }
        composeRule.mainClock.advanceTimeBy(800)
        capture("splash2-light-393", waitIdle = false)
    }

    @Test
    @Config(qualifiers = "w393dp-h852dp")
    fun splash2_dark_393() {
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.DARK, accent = AccentKey.MINT) {
                SplashPlaceholder()
            }
        }
        composeRule.mainClock.advanceTimeBy(800)
        capture("splash2-dark-393", waitIdle = false)
    }
}
