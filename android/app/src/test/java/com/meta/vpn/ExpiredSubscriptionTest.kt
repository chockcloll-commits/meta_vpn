package com.meta.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonPrimitive
import androidx.lifecycle.viewModelScope
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.data.PreferencesStore
import com.meta.vpn.data.api.AdsResponse
import com.meta.vpn.data.api.AuthUserResponse
import com.meta.vpn.data.api.ConnectResponse
import com.meta.vpn.data.api.InviteMineResponse
import com.meta.vpn.data.api.LoginResponse
import com.meta.vpn.data.api.MessagesResponse
import com.meta.vpn.data.api.MetaApiClient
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
import com.meta.vpn.tunnel.TunnelBridge
import com.meta.vpn.ui.home.HomeConnectionState
import com.meta.vpn.ui.home.HomeViewModel
import com.meta.vpn.ui.servers.ConnectAttemptResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Expired-subscription enforcement, app side (2026-12-10).
 *
 * The panel, for expired users (by time or volume), returns /servers
 * with names only (all config payloads stripped) and refuses /connect
 * with EXACTLY HTTP 403 +
 * `{"message":"اشتراک شما به پایان رسیده است","code":"subscription_expired"}`.
 *
 * App contract tested here:
 * 1. Config-less leaves still render (names/countries/suggested flag) —
 *    nothing may assume a config/`link` is present.
 * 2. A connect attempt on such a server shows the honest expiry message
 *    (reseller note, no direct sale) and stays DISCONNECTED — never a
 *    crash, never a fake «connected» state.
 * 3. The 403 `subscription_expired` from /connect is mapped to that
 *    message explicitly; a missing config on the leaf itself surfaces
 *    the same message rather than a generic failure.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExpiredSubscriptionTest {

    /** Fake panel service: every endpoint scriptable, unused ones empty. */
    private class FakeService : MetaApiService {
        var serversBehavior: suspend () -> Response<ServersResponse> =
            { Response.success(serversFixture()) }
        var connectBehavior: suspend () -> Response<ConnectResponse> =
            { Response.success(ConnectResponse("vless://test@127.0.0.1:1#x")) }

        override suspend fun login(body: Map<String, Any?>): Response<LoginResponse> =
            Response.success(LoginResponse())

        override suspend fun authUser(): Response<AuthUserResponse> =
            Response.success(AuthUserResponse())

        override suspend fun logout(): Response<OkResponse> =
            Response.success(OkResponse(true))

        override suspend fun servers(): Response<ServersResponse> = serversBehavior()

        override suspend fun messages(): Response<MessagesResponse> =
            Response.success(MessagesResponse(emptyList(), null))

        override suspend fun connect(body: Map<String, Any?>): Response<ConnectResponse> =
            connectBehavior()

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

    private class Harness(
        val repo: MetaRepository,
        val prefs: PreferencesStore,
        val bridge: TunnelBridge,
        val api: MetaApiClient,
    )

    private fun harness(service: FakeService): Harness {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesStore(ctx)
        val api = MetaApiClient(prefs)
        val repo = MetaRepository(api, prefs, service)
        return Harness(repo, prefs, TunnelBridge(ctx), api)
    }

    private suspend fun clearCache(h: Harness) {
        h.prefs.setCachedServers(null, 0)
        h.repo.cachedServers().first()
    }

    private suspend fun warmReads(h: Harness) {
        h.repo.cachedServers().first()
        h.prefs.lastServerId.first()
        h.prefs.getToggles()
        h.prefs.wasConnected.first()
    }

    private suspend fun TestScope.setupCache(h: Harness) {
        withContext(Dispatchers.IO) {
            clearCache(h)
            warmReads(h)
        }
    }

    private fun runExpiredTest(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            cleanups.forEach { runCatching { it() } }
            cleanups.clear()
            Dispatchers.resetMain()
        }
    }

    private suspend fun TestScope.waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            advanceUntilIdle()
            if (condition()) return
            if (System.currentTimeMillis() >= deadline) return
            Thread.sleep(50)
        }
    }

    private val cleanups = mutableListOf<() -> Unit>()

    private fun viewModel(h: Harness): HomeViewModel {
        val vm = HomeViewModel(h.repo, h.bridge, h.prefs, h.api)
        cleanups += { vm.viewModelScope.cancel(); h.bridge.close() }
        return vm
    }

    /** The exact panel 403 for an expired subscription. */
    private fun expired403(): Response<ConnectResponse> = Response.error(
        403,
        """{"message":"اشتراک شما به پایان رسیده است","code":"subscription_expired"}"""
            .toResponseBody("application/json".toMediaType()),
    )

    // -- 1. Config-less leaves still render -----------------------------------

    @Test
    fun configLessStandaloneFolderStillRenders() = runExpiredTest {
        val service = FakeService()
        service.serversBehavior = { Response.success(expiredServersFixture()) }
        val h = harness(service)
        val list = h.repo.refreshServers()
        val leafIds = list.leaves.map { it.id }
        assertTrue("config-less standalone folder must render", leafIds.contains("uk"))
        assertTrue("child leaves still render", leafIds.contains("599"))
        assertTrue(
            "config-less country still listed",
            list.countries.any { it.id == "uk" && it.name == "انگلیس" },
        )
        assertEquals("suggested flag still resolves", "599", list.suggestedId)
        assertFalse("no placeholder leaks in", list.leaves.any { it.placeholder })
    }

    // -- 2. 403 subscription_expired → expiry message, stays disconnected -----

    @Test
    fun expiredConnect403_showsExpiryMessageAndStaysDisconnected() = runExpiredTest {
        val service = FakeService()
        service.connectBehavior = { expired403() }
        val h = harness(service)
        setupCache(h)
        val vm = viewModel(h)
        waitUntil { vm.ui.value.selectedServer?.id == "599" }
        val toasts = mutableListOf<String>()
        val collectJob = launch { vm.toast.collect { toasts += it } }
        var result: ConnectAttemptResult? = null
        vm.connectToServer("599") { result = it }
        waitUntil { toasts.contains(HomeViewModel.MSG_SUBSCRIPTION_EXPIRED) }
        collectJob.cancel()
        assertTrue(
            "expiry/reseller message shown",
            toasts.contains(HomeViewModel.MSG_SUBSCRIPTION_EXPIRED),
        )
        assertFalse(
            "no generic failure toast",
            toasts.contains("اتصال ناموفق بود؛ دوباره تلاش کنید"),
        )
        assertEquals(
            "stays disconnected, never a fake connected state",
            HomeConnectionState.DISCONNECTED,
            vm.ui.value.connection,
        )
        assertNotNull("callback fires", result)
        assertEquals("subscription_expired", result?.errorCode)
        assertEquals("no blob on expiry", null, result?.blob)
    }

    // -- 3. Missing config on the leaf → same honest message ------------------

    @Test
    fun blankConnectConfig_showsExpiryMessageAndStaysDisconnected() = runExpiredTest {
        val service = FakeService()
        // The panel serves the leaf but strips its config (empty info).
        service.connectBehavior = { Response.success(ConnectResponse(null)) }
        val h = harness(service)
        setupCache(h)
        val vm = viewModel(h)
        waitUntil { vm.ui.value.selectedServer?.id == "599" }
        val toasts = mutableListOf<String>()
        val collectJob = launch { vm.toast.collect { toasts += it } }
        var result: ConnectAttemptResult? = null
        vm.connectToServer("599") { result = it }
        waitUntil { toasts.contains(HomeViewModel.MSG_SUBSCRIPTION_EXPIRED) }
        collectJob.cancel()
        assertTrue(
            "missing config surfaces the expiry message, not a generic failure",
            toasts.contains(HomeViewModel.MSG_SUBSCRIPTION_EXPIRED),
        )
        assertEquals(
            HomeConnectionState.DISCONNECTED,
            vm.ui.value.connection,
        )
        assertNotNull(result)
        assertEquals("subscription_expired", result?.errorCode)
    }

    companion object {
        /** Normal fixture: two countries, 599 suggested. */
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
                                ServerNode(id = JsonPrimitive("600"), name = "آلمان · node-2"),
                            ),
                        ),
                        ServerFolder(
                            id = JsonPrimitive("nl"),
                            name = "هلند",
                            children = listOf(
                                ServerNode(id = JsonPrimitive("602"), name = "هلند · ams-1"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        /**
         * Expired-account fixture: the «انگلیس» folder has no children
         * and NO config (`link` is null — the panel stripped it), plus
         * the normal «آلمان» folder with children.
         */
        fun expiredServersFixture() = ServersResponse(
            categories = listOf(
                ServerCategory(
                    id = JsonPrimitive("app"),
                    name = "سرورهای برنامه",
                    servers = listOf(
                        ServerFolder(
                            id = JsonPrimitive("uk"),
                            name = "انگلیس",
                            link = null,
                            children = emptyList(),
                        ),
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
