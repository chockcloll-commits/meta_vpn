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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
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
 * Item-2 tests (2026-12-10): disconnect must ALWAYS cancel a pending
 * connect immediately — the power button did nothing while connecting
 * and the tunnel came up anyway.
 *
 * Root causes fixed here:
 *  - `onPowerButton` ignored taps while CONNECTING (`Unit`).
 *  - `disconnectNow` only stopped the service when CONNECTED; while
 *    CONNECTING it flipped the UI and left the in-flight connect
 *    running, so `bridge.connect()` landing later re-connected the UI.
 *  - `connectToSelected`'s generic `catch (Exception)` swallowed
 *    `CancellationException`, so cancelling the connect job could not
 *    stop it.
 *  - A start that was already queued on the service still lands after
 *    the user's disconnect (its CONNECTING/CONNECTED broadcasts must
 *    not be adopted — the queued stop tears it down right after).
 *
 * Same harness pattern as HomeNoServerTest: the repository is wired to
 * a fake [MetaApiService]; the bridge is a scripted subclass whose
 * status flow and connect/disconnect are fully controlled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeConnectCancelTest {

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
     * real service. `connectBehavior` parks the connect (e.g. on a
     * never-completing gate) to simulate a mid-handshake connect.
     */
    private class FakeBridge(ctx: Context) : TunnelBridge(ctx) {
        val fakeStatus = MutableStateFlow(VpnStatus())
        override val status: StateFlow<VpnStatus> get() = fakeStatus
        override fun getStatus(): VpnStatus = fakeStatus.value

        var connectCalls = 0
        var connectBehavior: suspend () -> Unit = {}
        var disconnectCalls = 0
        var disconnectBehavior: suspend () -> Unit = {}

        override suspend fun connect(params: ConnectParams) {
            connectCalls++
            connectBehavior()
        }

        override suspend fun disconnect() {
            disconnectCalls++
            disconnectBehavior()
        }

        override suspend fun ping(config: String): PingResult =
            PingResult(42, "127.0.0.1", 443)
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
        // The Robolectric Application (and its DataStore file) is shared
        // by every test in the class, so reset ALL persisted state here:
        // a previous test's wasConnected=true would auto-connect the
        // next test's VM on init and swallow its power tap (that is how
        // disconnectWhileConnecting… failed when run after
        // lateConnectedBroadcast…: exactly one connect attempt, 0 found).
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

    // -- 1. Power tap while the /connect blob fetch is in flight -----------

    @Test
    fun powerTapWhileConnectingCancelsBlobFetch() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        // Let the selection ping probe finish so connectCalls is stable.
        waitUntil { service.connectCalls >= 1 }
        val baseline = service.connectCalls
        // The real connect now parks in the blob fetch for 10 s.
        service.connectBehavior = { delay(10_000); Response.success(ConnectResponse("vless://test@127.0.0.1:1#x")) }
        vm.onPowerButton()
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTING }
        assertEquals("the tap must start the connect", baseline + 1, service.connectCalls)
        // Second tap: disconnect, immediately, while still connecting.
        vm.onPowerButton()
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.DISCONNECTED }
        assertEquals(
            "the disconnect must stop the service even while connecting",
            1, h.bridge.disconnectCalls,
        )
        // The parked fetch now comes due — the cancelled job must not
        // resume into a connect, and no second attempt must start.
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(
            "a cancelled connect must stay cancelled — never connected",
            HomeConnectionState.DISCONNECTED, vm.ui.value.connection,
        )
        assertEquals(
            "no second /connect attempt after the cancel",
            baseline + 1, service.connectCalls,
        )
    }

    // -- 2. Power tap while the tunnel handshake is in flight --------------

    @Test
    fun disconnectWhileConnectingStopsServiceMidHandshake() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        val handshakeStarted = CompletableDeferred<Unit>()
        val handshakeGate = CompletableDeferred<Unit>()
        h.bridge.connectBehavior = {
            handshakeStarted.complete(Unit)
            handshakeGate.await() // parks mid-handshake until the test releases it
        }
        vm.onPowerButton()
        waitForCurrent { handshakeStarted.isCompleted }
        assertTrue(
            "the gated handshake must have started (else the tap hit an auto-connect, not this test's connect)",
            handshakeStarted.isCompleted,
        )
        assertEquals(HomeConnectionState.CONNECTING, vm.ui.value.connection)
        // Disconnect mid-handshake: instant UI flip + a real stop.
        vm.onPowerButton()
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.DISCONNECTED }
        assertEquals(
            "the disconnect must stop the service even mid-handshake",
            1, h.bridge.disconnectCalls,
        )
        // The handshake now completes late — the tunnel must NOT come up.
        handshakeGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(
            "a handshake that lands after the disconnect must not connect the UI",
            HomeConnectionState.DISCONNECTED, vm.ui.value.connection,
        )
        assertEquals("exactly one connect attempt", 1, h.bridge.connectCalls)
        withContext(Dispatchers.IO) {
            assertEquals(
                "a cancelled connect must not mark the session connected",
                false, h.prefs.wasConnected.first(),
            )
        }
    }

    // -- 3. A start that lands after the cancel is not adopted -------------

    @Test
    fun lateConnectedBroadcastAfterCancelIsIgnored() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        val handshakeStarted = CompletableDeferred<Unit>()
        val handshakeGate = CompletableDeferred<Unit>()
        h.bridge.connectBehavior = {
            handshakeStarted.complete(Unit)
            handshakeGate.await()
        }
        vm.onPowerButton()
        waitForCurrent { handshakeStarted.isCompleted }
        vm.onPowerButton() // disconnect mid-handshake
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.DISCONNECTED }
        // The service's queued start lands first (its stop is behind it
        // on the executor): a CONNECTED broadcast arrives after the
        // user's disconnect. It must be ignored — no UI flip, no
        // wasConnected write — because the queued stop tears it down.
        h.bridge.fakeStatus.value = TunnelBridge.VpnStatus(state = MetaVpnService.STATE_CONNECTED)
        waitForCurrent { true }
        runCurrent()
        assertEquals(
            "a CONNECTED broadcast from a cancelled start must be ignored",
            HomeConnectionState.DISCONNECTED, vm.ui.value.connection,
        )
        // The queued stop lands: DISCONNECTED clears the suppression.
        // (runCurrent only — never advanceUntilIdle here: once the
        // fresh connect below lands CONNECTED, the 1 s timer schedules
        // a delay every second forever and advanceUntilIdle never
        // returns. That is what wedged this test for 17 minutes.)
        h.bridge.fakeStatus.value = TunnelBridge.VpnStatus(state = MetaVpnService.STATE_DISCONNECTED)
        handshakeGate.complete(Unit)
        waitForCurrent { true }
        runCurrent()
        assertEquals(HomeConnectionState.DISCONNECTED, vm.ui.value.connection)
        // …and a fresh connect after that still works (not wedged).
        h.bridge.connectBehavior = {}
        vm.onPowerButton()
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTED }
        assertEquals(HomeConnectionState.CONNECTED, vm.ui.value.connection)
    }
}
