package com.meta.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonPrimitive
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Manual-disconnect regression tests (2026-12-10, first urgent
 * bug): Arshia tapped the power button to disconnect and the app
 * reconnected on its own, again and again («میزنم روش قط بشه، باز
 * وصل میشه، هی وصل میشه»). A manual disconnect must STICK — nothing
 * may reconnect until the user taps connect again.
 *
 * Fixes covered here (plus the service-level flag test in
 * [ManualDisconnectServiceTest]):
 *  - `TunnelBridge.disconnect()` always sends the stop (the old
 *    stale-`currentState()` early return dropped it when a start
 *    was queued but not yet processed).
 *  - `HomeViewModel.drainPendingConnect()` vetoes a pending connect
 *    when `manualDisconnect` is set — a flag queued before the
 *    user's stop must never resurrect the tunnel.
 *
 * Same harness pattern as HomeConnectCancelTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeManualDisconnectTest {

    /** Fake panel service: every endpoint scriptable, unused ones empty. */
    private class FakeService : MetaApiService {
        var serversCalls = 0
        var serversBehavior: suspend () -> Response<ServersResponse> =
            { Response.success(HomeNoServerTest.serversFixture()) }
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

    /** Scripted bridge: connect is per-server, verify always passes. */
    private class FakeBridge(ctx: Context) : TunnelBridge(ctx) {
        val fakeStatus = MutableStateFlow(VpnStatus())
        override val status: StateFlow<VpnStatus> get() = fakeStatus
        override fun getStatus(): VpnStatus = fakeStatus.value

        var connectCalls = 0
        val connectCallsById = mutableListOf<String>()
        var connectBehaviorById: Map<String, suspend () -> Unit> = emptyMap()
        var connectBehavior: suspend (ConnectParams) -> Unit = {}
        var disconnectCalls = 0

        override suspend fun connect(params: ConnectParams) {
            connectCalls++
            connectCallsById += params.serverId
            connectBehaviorById[params.serverId]?.invoke() ?: connectBehavior(params)
        }

        override suspend fun disconnect() {
            disconnectCalls++
        }

        override suspend fun ping(config: String): PingResult =
            PingResult(42, "127.0.0.1", 443)

        override suspend fun verifyTunnelTraffic(timeoutMs: Long): Boolean = true
    }

    private class Harness(
        val repo: MetaRepository,
        val prefs: PreferencesStore,
        val bridge: FakeBridge,
        val api: MetaApiClient,
    )

    private fun harness(service: FakeService): Harness {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesStore(ctx)
        val api = MetaApiClient(prefs)
        val repo = MetaRepository(api, prefs, service)
        return Harness(repo, prefs, FakeBridge(ctx), api)
    }

    /** Empty the cache + warm the read so the VM sees "no cache". */
    private suspend fun clearCache(h: Harness) {
        h.prefs.setCachedServers(null, 0)
        h.prefs.setWasConnected(false)
        h.prefs.setLastServerId(null)
        h.repo.cachedServers().first()
    }

    /** Warm the DataStore reads before the ViewModel is created. */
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

    private fun runLoadTest(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            cleanups.forEach { runCatching { it() } }
            cleanups.clear()
            // Let the cancelled scopes actually process their
            // cancellation before resetMain (else "Dispatchers.Main
            // is used concurrently with setting it").
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    /** Like waitUntil but never advances virtual time (parked delays stay parked). */
    private suspend fun TestScope.waitForCurrent(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            runCurrent()
            if (condition()) return
            if (System.currentTimeMillis() >= deadline) return
            Thread.sleep(50)
        }
    }

    /** Wait for a state condition, draining virtual work AND giving real-IO threads a moment. */
    private suspend fun TestScope.waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            runCurrent()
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

    /** Loads the fixture list and waits for the suggested selection. */
    private suspend fun TestScope.loadedVm(h: Harness): HomeViewModel {
        val vm = viewModel(h)
        waitUntil { vm.ui.value.selectedServer?.id == "599" }
        return vm
    }

    /** A ServersResponse with zero servers (the panel truly returns none). */
    private fun emptyFixture() = ServersResponse(
        categories = listOf(
            ServerCategory(
                id = JsonPrimitive("app"),
                name = "سرورهای برنامه",
                servers = emptyList(),
            ),
        ),
    )

    // -- 1. CONNECTED tap: stays disconnected across a network flap --------

    @Test
    fun connectedTap_staysDisconnectedAcrossNetworkFlap() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        vm.onPowerButton()
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTED }
        assertEquals("exactly one connect attempt", 1, h.bridge.connectCalls)
        // Manual disconnect while CONNECTED.
        vm.onPowerButton()
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.DISCONNECTED }
        assertEquals("the disconnect must stop the service", 1, h.bridge.disconnectCalls)
        // Simulated network flap at the service level: the tunnel
        // dies (ERROR) and the network comes back (DISCONNECTED).
        // The app must NOT reconnect on its own.
        h.bridge.fakeStatus.value = TunnelBridge.VpnStatus(state = MetaVpnService.STATE_ERROR)
        waitForCurrent { true }
        runCurrent()
        assertEquals(
            "no reconnect after the tunnel death",
            HomeConnectionState.DISCONNECTED, vm.ui.value.connection,
        )
        assertEquals(1, h.bridge.connectCalls)
        h.bridge.fakeStatus.value = TunnelBridge.VpnStatus(state = MetaVpnService.STATE_DISCONNECTED)
        waitForCurrent { true }
        runCurrent()
        assertEquals(
            "no reconnect after the network comes back",
            HomeConnectionState.DISCONNECTED, vm.ui.value.connection,
        )
        assertEquals(1, h.bridge.connectCalls)
        // Grace period: nothing retries behind the user's back.
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, h.bridge.connectCalls)
        assertEquals(HomeConnectionState.DISCONNECTED, vm.ui.value.connection)
    }

    // -- 2. CONNECTING tap: the queued start must not reconnect ------------

    @Test
    fun connectingTap_queuedStartDoesNotReconnect() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        h.bridge.connectBehaviorById = mapOf(
            "599" to {
                started.complete(Unit)
                gate.await()
            },
        )
        vm.onPowerButton()
        // Wait until the attempt has REACHED the bridge (not just the
        // UI flip — the UI turns CONNECTING before the /connect fetch,
        // and tapping disconnect before the attempt parks would cancel
        // it inside the fetch instead of mid-handshake).
        waitForCurrent { started.isCompleted }
        // Manual disconnect while CONNECTING.
        vm.onPowerButton()
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.DISCONNECTED }
        assertEquals(1, h.bridge.disconnectCalls)
        // The queued start lands late: a CONNECTED broadcast arrives
        // after the user's disconnect. It must be ignored — the
        // queued stop tears the session down.
        h.bridge.fakeStatus.value = TunnelBridge.VpnStatus(state = MetaVpnService.STATE_CONNECTED)
        waitForCurrent { true }
        runCurrent()
        assertEquals(
            "a CONNECTED broadcast from a cancelled start must be ignored",
            HomeConnectionState.DISCONNECTED, vm.ui.value.connection,
        )
        assertEquals(1, h.bridge.connectCalls)
        // The handshake itself now completes late: still no reconnect.
        gate.complete(Unit)
        runCurrent()
        assertEquals(HomeConnectionState.DISCONNECTED, vm.ui.value.connection)
        assertEquals(1, h.bridge.connectCalls)
        // …and a fresh connect after that still works (not wedged).
        h.bridge.fakeStatus.value = TunnelBridge.VpnStatus(state = MetaVpnService.STATE_DISCONNECTED)
        h.bridge.connectBehaviorById = emptyMap()
        vm.onPowerButton()
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTED }
        assertEquals(HomeConnectionState.CONNECTED, vm.ui.value.connection)
        assertEquals(2, h.bridge.connectCalls)
    }

    // -- 3. A pending connect queued before the stop must not fire ---------

    @Test
    fun pendingDrainAfterManualDisconnect_doesNotReconnect() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        // 1. Start a connect to 602 (parked), then stop it by hand.
        val connectGate = CompletableDeferred<Unit>()
        val connectStarted = CompletableDeferred<Unit>()
        h.bridge.connectBehaviorById = mapOf(
            "602" to {
                connectStarted.complete(Unit)
                connectGate.await()
            },
        )
        vm.connectToServer("602", null)
        waitForCurrent { connectStarted.isCompleted }
        vm.onPowerButton() // manual disconnect
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.DISCONNECTED }
        assertEquals(1, h.bridge.connectCalls)
        connectGate.complete(Unit) // the cancelled job ignores it
        runCurrent()
        // 2. The list reloads empty: a power tap now queues a pending
        //    connect (nothing to connect to yet).
        service.serversBehavior = { Response.success(emptyFixture()) }
        vm.retryServers()
        waitForCurrent { vm.ui.value.selectedServer == null }
        // 3. Swap the load back to a PARKED fixture load, then tap
        //    power: the tap queues pendingPowerConnect and the load
        //    starts behind it.
        val loadGate = CompletableDeferred<Unit>()
        service.serversBehavior = {
            loadGate.await()
            Response.success(HomeNoServerTest.serversFixture())
        }
        vm.onPowerButton()
        waitForCurrent { service.serversCalls >= 3 }
        // 4. The load lands with a real list: the drain runs — and
        //    the manual-disconnect veto must drop the pending connect
        //    instead of resurrecting the tunnel.
        loadGate.complete(Unit)
        waitForCurrent { vm.ui.value.selectedServer?.id == "599" }
        waitForCurrent { true }
        runCurrent()
        assertEquals(
            "the pending drain must not reconnect after a manual stop",
            HomeConnectionState.DISCONNECTED, vm.ui.value.connection,
        )
        assertEquals(1, h.bridge.connectCalls)
        // 5. A fresh tap still works — the veto is not a wedge.
        h.bridge.connectBehaviorById = emptyMap()
        vm.onPowerButton()
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTED }
        assertEquals(HomeConnectionState.CONNECTED, vm.ui.value.connection)
        assertEquals(2, h.bridge.connectCalls)
    }
}
