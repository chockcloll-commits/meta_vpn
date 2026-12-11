package com.meta.vpn

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonPrimitive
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
import com.meta.vpn.ui.servers.ServerConnectDelegate
import com.meta.vpn.ui.servers.ServersEvent
import com.meta.vpn.ui.servers.ServersViewModel
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Bug-3 tests (2026-12-09): the Servers screen must show the cached
 * list instantly, keep it on a failed refresh, and never sit on a
 * spinner longer than the bounded fetch timeout.
 *
 * The repository is wired to a fake [MetaApiService] (injected via
 * MetaRepository's test seam) so the network is fully scripted:
 * instant / hanging / throwing. DataStore is the REAL one under
 * Robolectric; the cache is seeded/cleared with [runBlocking] before
 * each runTest so the first read is already warm and deterministic
 * under virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServersLoadTest {

    /** Fake panel service: every endpoint scriptable, unused ones empty. */
    private class FakeService : MetaApiService {
        var serversCalls = 0
        var serversBehavior: suspend () -> Response<ServersResponse> =
            { Response.success(serversFixture()) }
        var splashCalls = 0
        var splashBehavior: suspend () -> Response<SplashResponse> = {
            splashCalls++
            Response.success(SplashResponse(SplashSetting()))
        }
        var adsBehavior: suspend () -> Response<AdsResponse> =
            { Response.success(AdsResponse(emptyMap())) }
        var connectBehavior: suspend () -> Response<ConnectResponse> =
            { Response.success(ConnectResponse(null)) }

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
    )

    private fun harness(service: FakeService): Harness {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesStore(ctx)
        val api = MetaApiClient(prefs)
        val repo = MetaRepository(api, prefs, service)
        return Harness(repo, prefs, TunnelBridge(ctx))
    }

    /** Seed the DataStore cache via a real refresh + warm the read. */
    private fun seedCache(h: Harness) = runBlocking {
        h.prefs.setCachedServers(null, 0)
        h.repo.refreshServers()
        h.repo.cachedServers().first()
    }

    /** Empty the cache + warm the read so the VM sees "no cache". */
    private fun clearCache(h: Harness) = runBlocking {
        h.prefs.setCachedServers(null, 0)
        h.repo.cachedServers().first()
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
            // it" (HomeNoServerTest pattern, 2026-12-10).
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    /**
     * Warm the DataStore reads INSIDE the runTest scope, before the
     * ViewModel is created: the first read of a DataStore file is
     * real disk IO, and `advanceUntilIdle()` does NOT wait for real
     * threads — a ViewModel created before the warm-up would start
     * its load at an arbitrary virtual time (or never, before the
     * assertions run). After this, the VM's cache reads replay from
     * memory, synchronously under virtual time.
     */
    private suspend fun TestScope.warmReads(h: Harness) {
        h.repo.cachedServers().first()
        h.prefs.lastServerId.first()
    }

    /**
     * Wait for a state condition, draining virtual work AND giving
     * real-IO threads (DataStore edits inside a refresh) a real
     * moment to post their resumption back. Plain
     * `advanceUntilIdle()` returns as soon as the scheduler is
     * empty — which is immediately while a coroutine is parked on
     * real disk IO — so it cannot settle a load that touches
     * DataStore. Times out (then the assertions fail) instead of
     * hanging the suite.
     */
    private suspend fun TestScope.waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            advanceUntilIdle()
            if (condition()) return
            if (System.currentTimeMillis() >= deadline) return
            Thread.sleep(50)
        }
    }

    /**
     * Like [waitUntil] but never advances virtual time: only runs
     * tasks due at the current time. For tests that measure virtual
     * time from the moment a fetch starts (advancing the clock would
     * fire the very timeout being measured).
     */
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
     * (the infinite bridge-status collect in init, in-flight loads)
     * run on the test Main dispatcher and NEVER stop on their own —
     * without this, a still-active Main job makes resetMain() throw
     * "Dispatchers.Main is used concurrently with setting it", and a
     * Main read racing a setMain/resetMain write arms a poison in
     * the (JVM-global) TestMainDispatcher that makes the NEXT
     * test's setMain() throw the same IllegalStateException (the
     * ServersSmartConnectTest flake in CI run 48691707352 attempt 2;
     * this class runs immediately before it and leaked the same way).
     * Cancelled in runLoadTest's finally, before resetMain(). */
    private val cleanups = mutableListOf<() -> Unit>()

    private fun viewModel(h: Harness): ServersViewModel {
        val vm = ServersViewModel(h.repo, h.bridge, h.prefs, ServerConnectDelegate { _, _ -> })
        cleanups += { vm.viewModelScope.cancel(); h.bridge.close() }
        return vm
    }

    // -- 1. Cached list shows instantly while the refresh hangs ----------

    @Test
    fun cacheShownInstantlyWhileRefreshHangs() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        seedCache(h)
        // The network now hangs far past any sane timeout.
        service.serversBehavior = { delay(120_000); Response.success(serversFixture()) }
        warmReads(h)
        val vm = viewModel(h)
        // The cached list must appear within the first seconds of
        // virtual time — long before the 120 s hanging refresh can
        // complete. Poll in small virtual steps with real sleeps so
        // real DataStore IO (which advanceUntilIdle does not drive)
        // has time to land, however loaded the machine is.
        var shown = vm.state.value
        for (i in 0 until 40) {
            if (shown.leaves.size == 3 && !shown.isLoading) break
            advanceTimeBy(100)
            Thread.sleep(50)
            shown = vm.state.value
        }
        assertTrue(
            "cached list must appear within 4 s of virtual time (was " +
                testScheduler.currentTime + " ms, isLoading=" + shown.isLoading +
                ", leaves=" + shown.leaves.size + ")",
            shown.leaves.size == 3 && !shown.isLoading,
        )
        assertFalse("cached list must not show the full spinner", shown.isLoading)
        assertTrue("background refresh must be indicated", shown.isRefreshing)
        assertFalse(shown.loadError)
        assertEquals(3, shown.leaves.size)
        assertEquals("599", shown.suggestedId)
        // The 30 s repository cap fires; the cached list stays up.
        waitUntil { vm.state.value.leaves.size == 3 && !vm.state.value.isRefreshing }
        val settled = vm.state.value
        assertFalse(settled.isLoading)
        assertFalse(settled.isRefreshing)
        assertFalse("a failed refresh with cache is not an error state", settled.loadError)
        assertEquals(3, settled.leaves.size)
        assertEquals("599", settled.suggestedId)
    }

    // -- 2. No cache + failing refresh → error state, retry recovers ------

    @Test
    fun noCacheRefreshFailureShowsErrorAndRetryRecovers() = runLoadTest {
        val service = FakeService()
        service.serversBehavior = { throw IOException("boom") }
        val h = harness(service)
        clearCache(h)
        warmReads(h)
        val vm = viewModel(h)
        waitUntil { !vm.state.value.isLoading && vm.state.value.loadError }
        val failed = vm.state.value
        assertFalse(failed.isLoading)
        assertFalse(failed.isRefreshing)
        assertTrue("no data + failed refresh must show the error state", failed.loadError)
        assertTrue(failed.leaves.isEmpty())
        // The panel comes back; retry loads the list.
        service.serversBehavior = { Response.success(serversFixture()) }
        vm.retryLoad()
        waitUntil { vm.state.value.leaves.size == 3 }
        val recovered = vm.state.value
        assertFalse(recovered.loadError)
        assertEquals(3, recovered.leaves.size)
        assertEquals("599", recovered.suggestedId)
    }

    // -- 3. Failed refresh keeps the cached list + honest toast -----------

    @Test
    fun refreshFailureKeepsCachedData() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        seedCache(h)
        // Fail AFTER a beat, so the event collector below is
        // subscribed before the toast fires (a SharedFlow without
        // replay drops events emitted with no subscriber — the same
        // reason the real screen subscribes on composition, before
        // any load can finish).
        service.serversBehavior = { delay(1_000); throw IOException("boom") }
        warmReads(h)
        val events = mutableListOf<ServersEvent>()
        val vm = viewModel(h)
        // Collect in the test body itself (cancelled at the end):
        // a backgroundScope collector proved unreliable here — the
        // toast fired before it ever subscribed, and a SharedFlow
        // without replay drops events emitted with no subscriber.
        val collectJob = launch { vm.events.collect { events += it } }
        waitUntil { vm.state.value.leaves.size == 3 && !vm.state.value.isRefreshing }
        val state = vm.state.value
        assertFalse(state.isLoading)
        assertFalse(state.isRefreshing)
        assertFalse(state.loadError)
        assertEquals(3, state.leaves.size)
        waitUntil {
            events.any { it is ServersEvent.Toast && it.message == ServersViewModel.MSG_NETWORK }
        }
        collectJob.cancel()
        assertTrue(
            "stale data must come with the honest network toast",
            events.any { it is ServersEvent.Toast && it.message == ServersViewModel.MSG_NETWORK },
        )
    }

    // -- 4. A hanging fetch is bounded: the spinner cannot outlive 30 s --

    @Test
    fun hangingFetchIsBoundedByTimeout() = runLoadTest {
        val service = FakeService()
        service.serversBehavior = { delay(120_000); Response.success(serversFixture()) }
        val h = harness(service)
        clearCache(h)
        warmReads(h)
        val vm = viewModel(h)
        // Wait for the fetch to actually start (not the initial
        // isLoading=true default) so the 29 s / 31 s marks are
        // measured from the fetch start, not from VM creation.
        waitForCurrent { service.serversCalls == 1 }
        advanceTimeBy(29_000)
        assertTrue("still inside the fetch window", vm.state.value.isLoading)
        advanceTimeBy(2_000)
        val state = vm.state.value
        assertFalse("the spinner must clear once the fetch cap fires", state.isLoading)
        assertTrue(state.loadError)
        assertTrue(state.leaves.isEmpty())
    }

    // -- 5. Repository: refresh persists the cache; splash is memoized ----

    @Test
    fun refreshPersistsCacheAndSplashMemoized() = runTest {
        val service = FakeService()
        val h = harness(service)
        runBlocking { h.prefs.setCachedServers(null, 0) }
        val list = h.repo.refreshServers()
        assertEquals(3, list.leaves.size)
        assertEquals("599", list.suggestedId)
        val cached = h.repo.cachedServers().first()
        assertEquals(3, cached?.leaves?.size)
        assertEquals("599", cached?.suggestedId)
        h.repo.fetchSplash()
        h.repo.fetchSplash()
        assertEquals("splash must hit the network once per 60 s", 1, service.splashCalls)
    }

    // -- 6. Repository: splash id only re-points the suggestion -----------

    @Test
    fun withSuggestedServerRefinesSuggestion() = runTest {
        val service = FakeService()
        val h = harness(service)
        val list = h.repo.refreshServers()
        assertEquals("599", list.suggestedId)
        val refined = h.repo.withSuggestedServer(list, "602")
        assertEquals("602", refined.suggestedId)
        assertEquals(listOf("602"), refined.leaves.filter { it.pinned }.map { it.id })
        assertEquals("unknown splash id leaves the list alone", list, h.repo.withSuggestedServer(list, "999"))
    }

    companion object {
        /** Synthetic panel payload — never real server data. */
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
