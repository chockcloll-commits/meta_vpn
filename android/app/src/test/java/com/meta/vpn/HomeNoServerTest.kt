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
import com.meta.vpn.data.api.LoginResponse
import com.meta.vpn.data.api.MessagesResponse
import com.meta.vpn.data.api.MetaApiClient
import com.meta.vpn.data.api.MetaApiService
import com.meta.vpn.data.api.NotificationsResponse
import com.meta.vpn.data.api.OkResponse
import com.meta.vpn.data.api.InviteMineResponse
import com.meta.vpn.data.api.RedeemResponse
import com.meta.vpn.data.api.ServerCategory
import com.meta.vpn.data.api.ServerFolder
import com.meta.vpn.data.api.ServerNode
import com.meta.vpn.data.api.ServersResponse
import com.meta.vpn.data.api.SettingsResponse
import com.meta.vpn.data.api.SplashResponse
import com.meta.vpn.data.api.SplashSetting
import com.meta.vpn.tunnel.TunnelBridge
import com.meta.vpn.ui.home.HomeViewModel
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Bug-3 tests (2026-12-10): the Home card must never show the empty
 * state for a failed fetch, and a connect tap with no list yet must
 * refresh first and connect when it lands.
 *
 * Root cause (verified live 2026-12-10): the NavHost-scoped
 * HomeViewModel is created once, at app launch — BEFORE login on a
 * fresh install — so its one-and-only `init` load runs with no token
 * and the panel 401s it (`auth_required`, "توکن ارسال نشده است").
 * Nothing ever retried after login: Home showed «هنوز سروری از سمت
 * متا اضافه نشده است» forever, and tapping connect (or a server row
 * on the Servers screen) answered «سروری برای اتصال در دسترس نیست»
 * even though the panel serves ~81 servers.
 *
 * Same harness pattern as ServersLoadTest: the repository is wired to
 * a fake [MetaApiService] so the network is fully scripted, DataStore
 * is the REAL one under Robolectric.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeNoServerTest {

    /** Fake panel service: every endpoint scriptable, unused ones empty. */
    private class FakeService : MetaApiService {
        var serversCalls = 0
        var serversBehavior: suspend () -> Response<ServersResponse> =
            { Response.success(serversFixture()) }
        var connectCalls = 0
        var connectBehavior: suspend () -> Response<ConnectResponse> =
            { Response.success(ConnectResponse(null)) }
        var splashBehavior: suspend () -> Response<SplashResponse> =
            { Response.success(SplashResponse(SplashSetting())) }
        var adsBehavior: suspend () -> Response<AdsResponse> =
            { Response.success(AdsResponse(emptyMap())) }

        override suspend fun login(body: Map<String, Any?>): Response<LoginResponse> =
            Response.success(LoginResponse())

        override suspend fun authUser(): Response<AuthUserResponse> =
            Response.success(AuthUserResponse())

        override suspend fun logout(): Response<OkResponse> =
            Response.success(OkResponse(true))

        override suspend fun servers(): Response<ServersResponse> {
            serversCalls++
            return serversBehavior()
        }

        override suspend fun messages(): Response<MessagesResponse> =
            Response.success(MessagesResponse(emptyList(), null))

        override suspend fun connect(body: Map<String, Any?>): Response<ConnectResponse> {
            connectCalls++
            return connectBehavior()
        }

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

        override suspend fun fetchAds(): Response<AdsResponse> = adsBehavior()

        override suspend fun postFcmToken(body: Map<String, Any?>): Response<OkResponse> =
            Response.success(OkResponse(true))

        override suspend fun changePassword(
            currentPassword: String,
            newPassword: String,
        ): Response<OkResponse> = Response.success(OkResponse(true))

        override suspend fun fetchSplash(): Response<SplashResponse> = splashBehavior()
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

    /** Empty the cache + warm the read so the VM sees "no cache". */
    private suspend fun clearCache(h: Harness) {
        h.prefs.setCachedServers(null, 0)
        // The Robolectric Application (and its DataStore file) is
        // shared by every test class in the JVM: a previous class's
        // lastServerId/wasConnected would otherwise steer this
        // class's selection (last id wins over suggested) and even
        // auto-connect the VM on init. Same reset as
        // HomeConnectCancelTest.
        h.prefs.setWasConnected(false)
        h.prefs.setLastServerId(null)
        h.repo.cachedServers().first()
    }

    /**
     * Warm the DataStore reads before the ViewModel is created: the
     * first read of a DataStore file is real disk IO, and
     * `advanceUntilIdle()` does NOT wait for real threads.
     */
    private suspend fun warmReads(h: Harness) {
        h.repo.cachedServers().first()
        h.prefs.lastServerId.first()
        h.prefs.getToggles()
        h.prefs.wasConnected.first()
    }

    /**
     * Real-DataStore setup, on a REAL dispatcher: the first DataStore
     * access resumes from IO threads, and the test scheduler does not
     * reliably deliver that resume while the body is parked in first()
     * (test 3 wedged for the full 60 s runTest timeout, twice). With
     * the cache warmed, the VM's own reads replay from memory and
     * complete synchronously under virtual time.
     */
    private suspend fun TestScope.setupCache(h: Harness) {
        withContext(Dispatchers.IO) {
            clearCache(h)
            warmReads(h)
        }
    }

    private fun runLoadTest(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            cleanups.forEach { runCatching { it() } }
            cleanups.clear()
            // Let the cancelled scopes actually process their
            // cancellation before resetMain: without this pump, a
            // still-active Main job makes resetMain throw
            // "Dispatchers.Main is used concurrently with setting
            // it" (flaked in the full suite, 2026-12-10).
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    /** Wait for a state condition, draining virtual work AND giving real-IO threads a moment. */
    private suspend fun TestScope.waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            advanceUntilIdle()
            if (condition()) return
            if (System.currentTimeMillis() >= deadline) return
            Thread.sleep(50)
        }
    }

    /** Like [waitUntil] but never advances virtual time. */
    private suspend fun TestScope.waitForCurrent(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            runCurrent()
            if (condition()) return
            if (System.currentTimeMillis() >= deadline) return
            Thread.sleep(50)
        }
    }

    /** VMs/bridges created by this class: their viewModelScope jobs
     * (the infinite bridge-status collect, the timer, in-flight loads)
     * run on the test Main dispatcher and NEVER stop on their own —
     * without this, resetMain() throws "Dispatchers.Main is used
     * concurrently with setting it" and the next test (or this
     * test's own runTest timeout) wedges. Cancelled in runLoadTest's
     * finally, before resetMain(). */
    private val cleanups = mutableListOf<() -> Unit>()

    private fun viewModel(h: Harness): HomeViewModel {
        val vm = HomeViewModel(h.repo, h.bridge, h.prefs, h.api)
        cleanups += { vm.viewModelScope.cancel(); h.bridge.close() }
        return vm
    }

    /** The exact pre-login failure, scripted: the panel 401s a token-less /servers. */
    private fun unauthorized(): Response<ServersResponse> =
        Response.error(401, "{}".toResponseBody("application/json".toMediaType()))

    // -- 1. Pre-login 401 → error state (NOT the empty state); retry recovers ----------

    @Test
    fun preLogin401ShowsErrorStateAndRetryRecovers() = runLoadTest {
        val service = FakeService()
        service.serversBehavior = { unauthorized() }
        val h = harness(service)
        setupCache(h)
        val vm = viewModel(h)
        waitUntil { !vm.ui.value.serversLoading && vm.ui.value.serversLoadError }
        val failed = vm.ui.value
        assertFalse(failed.serversLoading)
        assertTrue("a failed fetch with no list must be the error state, never the empty state", failed.serversLoadError)
        assertNull(failed.selectedServer)
        // The panel comes back (post-login); the error card's retry loads the list.
        service.serversBehavior = { Response.success(serversFixture()) }
        vm.retryServers()
        waitUntil { vm.ui.value.selectedServer?.id == "599" }
        val recovered = vm.ui.value
        assertFalse(recovered.serversLoadError)
        assertFalse(recovered.serversLoading)
        assertEquals("599", recovered.selectedServer?.id)
    }

    // -- 2. Loading → loaded: the spinner shows while the first fetch is in flight ------

    @Test
    fun loadingStateThenLoaded() = runLoadTest {
        val service = FakeService()
        service.serversBehavior = { delay(5_000); Response.success(serversFixture()) }
        val h = harness(service)
        setupCache(h)
        val vm = viewModel(h)
        waitForCurrent { service.serversCalls == 1 }
        val loading = vm.ui.value
        assertTrue("the first fetch must show the loading state", loading.serversLoading)
        assertFalse(loading.serversLoadError)
        assertNull("no server is selected while loading — the empty state must not show", loading.selectedServer)
        advanceTimeBy(5_000)
        waitUntil { vm.ui.value.selectedServer?.id == "599" }
        val loaded = vm.ui.value
        assertFalse(loaded.serversLoading)
        assertFalse(loaded.serversLoadError)
        assertEquals("599", loaded.selectedServer?.id)
    }

    // -- 3. Failed load → ensureServersLoaded (the post-login trigger) recovers ----------

    @Test
    fun failedLoadThenEnsureServersLoadedRecovers() = runLoadTest {
        val service = FakeService()
        service.serversBehavior = { throw IOException("boom") }
        val h = harness(service)
        setupCache(h)
        val vm = viewModel(h)
        waitUntil { vm.ui.value.serversLoadError }
        assertTrue(vm.ui.value.serversLoadError)
        assertNull(vm.ui.value.selectedServer)
        // Post-login: Home enters composition and re-ensures the load.
        service.serversBehavior = { Response.success(serversFixture()) }
        vm.ensureServersLoaded()
        waitUntil { vm.ui.value.selectedServer?.id == "599" }
        val recovered = vm.ui.value
        assertFalse(recovered.serversLoadError)
        assertEquals("599", recovered.selectedServer?.id)
    }

    // -- 4. A panel that truly returns zero servers → the ONLY empty state --------------

    @Test
    fun loadedEmptyShowsTrueEmptyStateOnly() = runLoadTest {
        val service = FakeService()
        service.serversBehavior = { Response.success(ServersResponse(categories = emptyList())) }
        val h = harness(service)
        setupCache(h)
        val vm = viewModel(h)
        waitUntil { !vm.ui.value.serversLoading }
        val state = vm.ui.value
        assertFalse(state.serversLoading)
        assertFalse("a successful empty fetch is the empty state — not an error", state.serversLoadError)
        assertNull(state.selectedServer)
    }

    // -- 5. Power tap with no list: refresh first, connect when it lands ----------------

    @Test
    fun powerTapWithNoServersRefreshesAndConnectsWhenItLands() = runLoadTest {
        val service = FakeService()
        // First fetch fails (the pre-login 401); the retry succeeds.
        // The repository retries once on a network failure, so BOTH
        // the initial attempt AND the retry must fail for the init
        // load to fail (a 401 is not retried — see test 1).
        service.serversBehavior = {
            if (service.serversCalls <= 2) throw IOException("boom")
            Response.success(serversFixture())
        }
        service.connectBehavior = { Response.success(ConnectResponse("vless://test@127.0.0.1:1#x")) }
        val h = harness(service)
        setupCache(h)
        val vm = viewModel(h)
        val toasts = mutableListOf<String>()
        val collectJob = launch { vm.toast.collect { toasts += it } }
        waitUntil { vm.ui.value.serversLoadError }
        assertEquals("no connect attempted before the tap", 0, service.connectCalls)
        vm.onPowerButton()
        // The tap must trigger a refresh and connect once it lands —
        // never the false «no server» toast. The proof is the connect
        // ATTEMPT, counted twice: the ping probe `applyServers`
        // fires for the fresh selection, plus the real connect from
        // the drain. (The bridge outcome itself — timeout vs VPN
        // permission — is Robolectric-dependent and not asserted.)
        waitUntil { service.connectCalls >= 2 }
        assertTrue("the refresh must have run for the tap", service.serversCalls >= 3)
        assertEquals("599", vm.ui.value.selectedServer?.id)
        assertTrue(
            "the tap must say servers are loading, not that there are none",
            toasts.contains(HomeViewModel.MSG_LOADING_SERVERS),
        )
        assertFalse(
            "the false «no server» toast must never appear for a tap that refreshes first",
            toasts.contains(HomeViewModel.MSG_NO_SERVER),
        )
        collectJob.cancel()
    }

    // -- 6. Servers-row tap with no list: refresh first, connect to that id -------------

    @Test
    fun serversRowTapWithNoServersRefreshesAndConnectsWhenItLands() = runLoadTest {
        val service = FakeService()
        service.serversBehavior = {
            if (service.serversCalls <= 2) throw IOException("boom")
            Response.success(serversFixture())
        }
        service.connectBehavior = { Response.success(ConnectResponse("vless://test@127.0.0.1:1#x")) }
        val h = harness(service)
        setupCache(h)
        val vm = viewModel(h)
        val toasts = mutableListOf<String>()
        val collectJob = launch { vm.toast.collect { toasts += it } }
        waitUntil { vm.ui.value.serversLoadError }
        var callbackInvoked = false
        vm.connectToServer("599") { callbackInvoked = true }
        // The deferred connect reports back only after the load lands
        // and the real connect runs.
        waitUntil { callbackInvoked }
        assertTrue("the deferred connect must report back", callbackInvoked)
        // Ping probe for the fresh selection + the real connect from
        // the drain (the bridge outcome under Robolectric is not
        // asserted — only that the connect was attempted).
        assertTrue("the deferred connect must attempt /connect", service.connectCalls >= 2)
        assertEquals("599", vm.ui.value.selectedServer?.id)
        assertFalse(
            "the false «no server» toast must never appear for a row tap that refreshes first",
            toasts.contains(HomeViewModel.MSG_NO_SERVER),
        )
        collectJob.cancel()
    }

    companion object {
        /** Synthetic panel payload — never real server data (same as ServersLoadTest). */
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
                                ServerNode(
                                    id = JsonPrimitive("600"),
                                    name = "آلمان · node-2",
                                ),
                            ),
                        ),
                        ServerFolder(
                            id = JsonPrimitive("nl"),
                            name = "هلند",
                            children = listOf(
                                ServerNode(
                                    id = JsonPrimitive("602"),
                                    name = "هلند · ams-1",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
    }
}
