package com.meta.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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
import com.meta.vpn.data.api.ServersResponse
import com.meta.vpn.data.api.SettingsResponse
import com.meta.vpn.data.api.SplashResponse
import com.meta.vpn.data.api.SplashSetting
import com.meta.vpn.tunnel.TunnelBridge
import com.meta.vpn.ui.home.HomeConnectionState
import com.meta.vpn.ui.home.HomeViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Item-3 tests (2026-12-10): switching servers while connected must
 * be fast and direct — no awaited teardown of the old tunnel (the
 * service's `handleStart` tears it down once), no DISCONNECTED
 * flicker, and the wait must settle on the NEW server, never the old
 * one's CONNECTED.
 *
 * Same harness pattern as HomeConnectCancelTest, except the fake
 * bridge's connect runs the REAL `awaitConnected` wait against the
 * scripted status flow (the service itself is replaced by the test
 * driving `fakeStatus`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeServerSwitchTest {

    /** Fake panel service: every endpoint scriptable, unused ones empty. */
    private class FakeService : MetaApiService {
        var serversCalls = 0
        var serversBehavior: suspend () -> Response<ServersResponse> =
            { Response.success(HomeNoServerTest.serversFixture()) }
        var connectCalls = 0
        var connectBehavior: suspend () -> Response<ConnectResponse> =
            { Response.success(ConnectResponse("vless://test@127.0.0.1:1#x")) }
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

    /**
     * Scripted bridge: the status flow is driven by the test, and
     * connect/disconnect record their calls instead of touching the
     * real service. connect runs the REAL server-aware
     * `awaitConnected` wait against the scripted flow, so the tests
     * prove the wait settles on the new server's id — and on nothing
     * else.
     */
    private class SwitchFakeBridge(ctx: Context) : TunnelBridge(ctx) {
        val fakeStatus = MutableStateFlow(VpnStatus())
        override val status: StateFlow<VpnStatus> get() = fakeStatus
        override fun getStatus(): VpnStatus = fakeStatus.value

        var connectCalls = 0
        var lastConnectServerId: String? = null
        var disconnectCalls = 0

        override suspend fun connect(params: ConnectParams) {
            connectCalls++
            lastConnectServerId = params.serverId
            awaitConnected(params.serverId, fakeStatus.value)
        }

        override suspend fun disconnect() {
            disconnectCalls++
        }

        override suspend fun ping(config: String): PingResult =
            PingResult(42, "127.0.0.1", 443)
    }

    private class Harness(
        val repo: MetaRepository,
        val prefs: PreferencesStore,
        val bridge: SwitchFakeBridge,
        val api: MetaApiClient,
    )

    private fun harness(service: FakeService): Harness {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesStore(ctx)
        val api = MetaApiClient(prefs)
        val repo = MetaRepository(api, prefs, service)
        return Harness(repo, prefs, SwitchFakeBridge(ctx), api)
    }

    /** Empty the cache + warm the read so the VM sees "no cache". */
    private suspend fun clearCache(h: Harness) {
        h.prefs.setCachedServers(null, 0)
        // The Robolectric Application (and its DataStore file) is shared
        // by every test in the class, so reset ALL persisted state here:
        // a previous test's wasConnected=true would auto-connect the
        // next test's VM on init.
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
     * (HomeNoServerTest test 3 wedged for the full 60 s runTest
     * timeout, twice). With the cache warmed, the VM's own reads
     * replay from memory and complete synchronously under virtual time.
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

    /** Like [waitUntil] but never advances virtual time (parked delays stay parked). */
    private suspend fun TestScope.waitForCurrent(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            runCurrent()
            if (condition()) return
            if (System.currentTimeMillis() >= deadline) return
            Thread.sleep(50)
        }
    }

    /** VMs/bridges created by this class: their viewModelScope jobs run
     * on the test Main dispatcher and NEVER stop on their own — without
     * this, resetMain() throws "Dispatchers.Main is used concurrently
     * with setting it" and the next test wedges. Cancelled in
     * runLoadTest's finally, before resetMain(). */
    private val cleanups = mutableListOf<() -> Unit>()

    private fun viewModel(h: Harness): HomeViewModel {
        val vm = HomeViewModel(h.repo, h.bridge, h.prefs, h.api)
        cleanups += { vm.viewModelScope.cancel(); h.bridge.close() }
        return vm
    }

    /** Loads the fixture list and waits for the suggested selection. */
    private suspend fun TestScope.loadedVm(h: Harness): HomeViewModel {
        val vm = viewModel(h)
        waitUntil { vm.ui.value.selectedServer?.id == "599" }
        return vm
    }

    private fun connected(serverId: String, since: Long) =
        TunnelBridge.VpnStatus(
            state = MetaVpnService.STATE_CONNECTED,
            serverId = serverId,
            connectedSince = since,
        )

    /** Drives the VM to CONNECTED on [serverId] via the fake status flow. */
    private suspend fun TestScope.driveConnected(h: Harness, vm: HomeViewModel, serverId: String) {
        h.bridge.fakeStatus.value = connected(serverId, 1_000)
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTED }
        assertEquals(HomeConnectionState.CONNECTED, vm.ui.value.connection)
    }

    // -- 1. Switch while connected: direct, no teardown wait, no flicker --

    @Test
    fun switchWhileConnectedIsDirectNoDisconnectNoFlicker() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        val seen = mutableListOf<HomeConnectionState>()
        val collectJob = launch {
            vm.ui.map { it.connection }.distinctUntilChanged().collect { seen += it }
        }
        try {
            driveConnected(h, vm, "599")

            // Tap another server: straight to CONNECTING, no teardown.
            vm.connectToServer("600", null)
            waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTING }
            assertEquals(HomeConnectionState.CONNECTING, vm.ui.value.connection)
            // The UI flips to CONNECTING before the blob fetch + the
            // DataStore write land, so wait for the bridge call itself.
            waitForCurrent { h.bridge.connectCalls == 1 }
            assertEquals("the switch must not await a disconnect", 0, h.bridge.disconnectCalls)
            assertEquals("exactly one connect attempt", 1, h.bridge.connectCalls)
            assertEquals("600", h.bridge.lastConnectServerId)

            // The OLD server's CONNECTED (new session tick, same id)
            // must NOT satisfy the server-aware wait.
            h.bridge.fakeStatus.value = connected("599", 2_000)
            waitForCurrent { true }
            runCurrent()
            assertEquals(
                "the old server's CONNECTED must not complete the switch",
                HomeConnectionState.CONNECTING, vm.ui.value.connection,
            )

            // The NEW server's CONNECTED completes it.
            h.bridge.fakeStatus.value = connected("600", 3_000)
            waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTED }
            assertEquals(HomeConnectionState.CONNECTED, vm.ui.value.connection)
            assertEquals("600", vm.ui.value.selectedServer?.id)
            assertEquals("no teardown even after the switch lands", 0, h.bridge.disconnectCalls)
            // CONNECTED -> CONNECTING -> CONNECTED, never DISCONNECTED.
            assertEquals(
                "the switch must never flicker through DISCONNECTED: $seen",
                1, seen.count { it == HomeConnectionState.DISCONNECTED },
            )
            assertTrue("expected CONNECTING in $seen", seen.contains(HomeConnectionState.CONNECTING))
        } finally {
            collectJob.cancel()
        }
    }

    // -- 2. Re-tap the connected server: same-config early return --------

    @Test
    fun retapSameServerReturnsWithoutTeardown() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        driveConnected(h, vm, "599")

        // Same server again: the service takes its same-config early
        // return (no state change at all) — the grace + live re-read
        // settles it instead of hanging on the 30 s timeout.
        vm.connectToServer("599", null)
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTING }
        // Wait for the bridge call itself (the UI flips first; the blob
        // fetch + DataStore write land after) before spending the grace.
        waitForCurrent { h.bridge.connectCalls == 1 }
        advanceTimeBy(2_500)
        runCurrent()
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTED }
        assertEquals(HomeConnectionState.CONNECTED, vm.ui.value.connection)
        assertEquals("no teardown for a re-tap", 0, h.bridge.disconnectCalls)
        assertEquals("exactly one connect attempt", 1, h.bridge.connectCalls)
        assertEquals("599", h.bridge.lastConnectServerId)
    }

    // -- 3. Tap while connecting supersedes; late old CONNECTED ignored --

    @Test
    fun tapWhileConnectingSupersedesAndOldConnectedIsIgnored() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        val seen = mutableListOf<HomeConnectionState>()
        val collectJob = launch {
            vm.ui.map { it.connection }.distinctUntilChanged().collect { seen += it }
        }
        try {
            // First connect parks in the server-aware wait (no status
            // change yet — the fake service never emits one).
            vm.connectToServer("599", null)
            waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTING }
            // The UI flips first; the bridge call lands after the blob
            // fetch + DataStore write.
            waitForCurrent { h.bridge.connectCalls == 1 }
            assertEquals("exactly one connect attempt", 1, h.bridge.connectCalls)

            // Tap another server mid-connect: supersedes, does not no-op.
            vm.connectToServer("600", null)
            waitForCurrent { h.bridge.connectCalls == 2 }
            assertEquals("600", h.bridge.lastConnectServerId)
            assertEquals("no teardown for a superseding tap", 0, h.bridge.disconnectCalls)
            assertEquals(HomeConnectionState.CONNECTING, vm.ui.value.connection)

            // The OLD server's session comes up late (its start was
            // already queued): the wait ignores it AND the UI ignores
            // its broadcast — never connected to the wrong server.
            h.bridge.fakeStatus.value = connected("599", 1_000)
            waitForCurrent { true }
            runCurrent()
            assertEquals(
                "the late old server's CONNECTED must not be adopted",
                HomeConnectionState.CONNECTING, vm.ui.value.connection,
            )

            // The NEW server's CONNECTED completes the switch.
            h.bridge.fakeStatus.value = connected("600", 2_000)
            waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTED }
            assertEquals(HomeConnectionState.CONNECTED, vm.ui.value.connection)
            assertEquals("600", vm.ui.value.selectedServer?.id)
            assertEquals(
                "the UI must show CONNECTED exactly once (for the new server): $seen",
                1, seen.count { it == HomeConnectionState.CONNECTED },
            )
        } finally {
            collectJob.cancel()
        }
    }
}
