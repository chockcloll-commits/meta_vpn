package com.meta.vpn

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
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
import com.meta.vpn.ui.servers.ConnectAttemptResult
import com.meta.vpn.ui.servers.ServerConnectDelegate
import com.meta.vpn.ui.servers.ServersEvent
import com.meta.vpn.ui.servers.ServersScreen
import com.meta.vpn.ui.servers.ServersViewModel
import com.meta.vpn.ui.servers.SmartConnectPhase
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.MetaTheme
import com.meta.vpn.ui.theme.ThemeMode
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Tests for the Servers header buttons + smart auto-connect
 * (2026-12-10, batch A + B).
 *
 * - Ping-all: real ICMP (scripted bridge) for every server, max 5 in
 *   flight, visible done/total progress, second tap does nothing.
 * - Smart connect: batches of 5, lowest ping first, first server
 *   with a REAL verified connection wins; a dead first batch falls
 *   through to the next batch; total failure leaves the tunnel down
 *   with an honest toast; a user disconnect mid-run cancels the
 *   whole flow.
 *
 * The bridge is scripted (ping ms per server, verification verdicts
 * in call order) and the connect delegate records server ids instead
 * of touching the real tunnel — the production verify path
 * (VPN-bound probe + proxy counters) lives in TunnelBridge and is
 * exercised on a real device, not here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServersSmartConnectTest {

    /** Compose rule for the screen-level navigation test (section C). */
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** Fake panel service: connect returns a config naming the server. */
    private class FakeService : MetaApiService {
        var lastConnectId: String? = null

        override suspend fun login(body: Map<String, Any?>): Response<LoginResponse> =
            Response.success(LoginResponse())

        override suspend fun authUser(): Response<AuthUserResponse> =
            Response.success(AuthUserResponse())

        override suspend fun logout(): Response<OkResponse> =
            Response.success(OkResponse(true))

        override suspend fun servers(): Response<ServersResponse> =
            Response.success(serversFixture())

        override suspend fun messages(): Response<MessagesResponse> =
            Response.success(MessagesResponse(emptyList(), null))

        override suspend fun connect(body: Map<String, Any?>): Response<ConnectResponse> {
            lastConnectId = body["server_id"]?.toString()
            return Response.success(ConnectResponse("config-$lastConnectId"))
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

    /** Scripted bridge: ping ms per server, verify verdicts in order. */
    private class FakeBridge(ctx: Context) : TunnelBridge(ctx) {
        val fakeStatus = MutableStateFlow(VpnStatus())
        override val status: StateFlow<VpnStatus> get() = fakeStatus
        override fun getStatus(): VpnStatus = fakeStatus.value

        /** server id → ping ms; consulted via the `config-<id>` blob. */
        var pingMsById: Map<String, Long> = emptyMap()
        var pingCalls = 0
        /** Parks ping probes until released (overlap test). */
        var pingGate: CompletableDeferred<Unit>? = null

        /** Verdicts for verifyTunnelTraffic, consumed in call order. */
        val verifyQueue: ArrayDeque<Boolean> = ArrayDeque()
        var verifyCalls = 0

        var disconnectCalls = 0

        override suspend fun ping(config: String): PingResult {
            pingCalls++
            pingGate?.await()
            val id = config.removePrefix("config-")
            return PingResult(pingMsById[id] ?: 42L, "127.0.0.1", 443)
        }

        override suspend fun verifyTunnelTraffic(timeoutMs: Long): Boolean {
            verifyCalls++
            return if (verifyQueue.isEmpty()) false else verifyQueue.removeFirst()
        }

        override suspend fun disconnect() {
            disconnectCalls++
        }
    }

    private class Harness(
        val repo: MetaRepository,
        val prefs: PreferencesStore,
        val bridge: FakeBridge,
    )

    private fun harness(service: FakeService): Harness {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesStore(ctx)
        val api = MetaApiClient(prefs)
        val repo = MetaRepository(api, prefs, service)
        return Harness(repo, prefs, FakeBridge(ctx))
    }

    private fun seedCache(h: Harness) = runBlocking {
        h.prefs.setCachedServers(null, 0)
        h.prefs.setWasConnected(false)
        h.prefs.setLastServerId(null)
        h.repo.refreshServers()
        h.repo.cachedServers().first()
    }

    private fun runVmTest(block: suspend TestScope.() -> Unit) = runTest {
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

    private suspend fun TestScope.warmReads(h: Harness) {
        h.repo.cachedServers().first()
        h.prefs.lastServerId.first()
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

    /**
     * Like [waitUntil] but NEVER advances virtual time: only runs
     * tasks already due. A bare `advanceUntilIdle()` fast-forwards
     * through every pending delay — including a parked connect
     * attempt's 35 s timeout — so the whole smart run finishes
     * (total failure) before the test even simulates the disconnect.
     * The user-disconnect test must use this: the run reaches the
     * parked attempt, the watcher sees the status flip, and the
     * cancel lands — all at the current virtual time.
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

    /**
     * Fake connect delegate: records ids, invokes the callback with a
     * blob — or parks it when [parkConnects] is set (the test then
     * invokes the parked callback itself). [errorCodeById] makes a
     * server fail with a panel error code (e.g. `subscription_expired`)
     * instead of succeeding.
     */
    private class FakeDelegate(
        val errorCodeById: Map<String, String> = emptyMap(),
    ) {
        val connects = mutableListOf<String>()
        var parkConnects = false
        val parked = mutableMapOf<String, ((ConnectAttemptResult?) -> Unit)?>()
        val delegate = ServerConnectDelegate { id, cb ->
            connects += id
            val result = errorCodeById[id]?.let { ConnectAttemptResult(null, it) }
                ?: ConnectAttemptResult("blob-$id")
            if (parkConnects) parked[id] = cb else cb?.invoke(result)
        }
    }

    /** VMs/bridges created by this class: their viewModelScope jobs
     * (the infinite bridge-status collect in init, ping-all / smart
     * jobs) run on the test Main dispatcher and NEVER stop on their
     * own — without this, a still-active Main job makes resetMain()
     * throw "Dispatchers.Main is used concurrently with setting it",
     * and a Main read racing a setMain/resetMain write arms a poison
     * in the (JVM-global) TestMainDispatcher that makes the NEXT
     * test's setMain() throw the same IllegalStateException (flaked
     * in CI run 48691707352 attempt 2:
     * smartConnect_picksLowestPingVerifiedServer +
     * pingAll_measuresEveryServerWithProgress). Cancelled in
     * runVmTest's finally, before resetMain(). */
    private val cleanups = mutableListOf<() -> Unit>()

    private fun viewModel(h: Harness, delegate: ServerConnectDelegate): ServersViewModel {
        val vm = ServersViewModel(h.repo, h.bridge, h.prefs, delegate)
        cleanups += { vm.viewModelScope.cancel(); h.bridge.close() }
        return vm
    }

    // -- A. Ping-all -----------------------------------------------------------

    @Test
    fun pingAll_measuresEveryServerWithProgress() = runVmTest {
        val h = harness(FakeService())
        h.bridge.pingMsById = mapOf(
            "601" to 42L, "602" to 87L, "603" to 15L,
            "604" to 200L, "605" to 66L, "606" to 33L,
        )
        seedCache(h)
        warmReads(h)
        val vm = viewModel(h, FakeDelegate().delegate)
        waitUntil { vm.state.value.leaves.size == 6 }
        vm.pingAll()
        waitUntil { !vm.state.value.pingAllRunning && vm.state.value.pings.size == 6 }
        val state = vm.state.value
        assertFalse(state.pingAllRunning)
        assertEquals(6, state.pingAllTotal)
        assertEquals(6, state.pingAllDone)
        assertEquals(42L, state.pings["601"])
        assertEquals(87L, state.pings["602"])
        assertEquals(15L, state.pings["603"])
        assertEquals(200L, state.pings["604"])
        assertEquals(66L, state.pings["605"])
        assertEquals(33L, state.pings["606"])
    }

    @Test
    fun pingAll_secondTapWhileRunningDoesNothing() = runVmTest {
        val h = harness(FakeService())
        seedCache(h)
        warmReads(h)
        val vm = viewModel(h, FakeDelegate().delegate)
        waitUntil { vm.state.value.leaves.size == 6 }
        // Park the probes: the first run starts 6 probes (max 5 in
        // flight, the 6th queued) and cannot finish.
        val gate = CompletableDeferred<Unit>()
        h.bridge.pingGate = gate
        vm.pingAll()
        waitUntil { vm.state.value.pingAllRunning }
        // Second tap while the run is in flight: must not start a
        // second run (no extra probes).
        vm.pingAll()
        advanceUntilIdle()
        assertTrue("only the first run's probes may have started", h.bridge.pingCalls <= 6)
        val callsDuringRun = h.bridge.pingCalls
        gate.complete(Unit)
        waitUntil { !vm.state.value.pingAllRunning }
        // The second tap started nothing: total probes == one run.
        assertEquals(6, h.bridge.pingCalls)
        assertTrue(callsDuringRun <= 6)
        assertEquals(6, vm.state.value.pingAllDone)
    }

    @Test
    fun pingAll_reusesFreshCache() = runVmTest {
        val h = harness(FakeService())
        seedCache(h)
        warmReads(h)
        val vm = viewModel(h, FakeDelegate().delegate)
        waitUntil { vm.state.value.leaves.size == 6 }
        vm.pingAll()
        waitUntil { vm.state.value.pings.size == 6 }
        val firstRunCalls = h.bridge.pingCalls
        assertTrue(firstRunCalls >= 6)
        // Immediate second run: every entry is fresh (60 s cache),
        // so no probe runs again.
        vm.pingAll()
        waitUntil { !vm.state.value.pingAllRunning }
        assertEquals(firstRunCalls, h.bridge.pingCalls)
        assertEquals(6, vm.state.value.pingAllDone)
    }

    // -- B. Smart auto-connect ---------------------------------------------------

    @Test
    fun smartConnect_picksLowestPingVerifiedServer() = runVmTest {
        val h = harness(FakeService())
        // Batch 1 (601..605) pings: lowest is 605 (15ms), then 603.
        h.bridge.pingMsById = mapOf(
            "601" to 120L, "602" to 90L, "603" to 42L,
            "604" to 200L, "605" to 15L, "606" to 33L,
        )
        // 605 verifies on the first try.
        h.bridge.verifyQueue.addAll(listOf(true))
        seedCache(h)
        warmReads(h)
        val delegate = FakeDelegate()
        val vm = viewModel(h, delegate.delegate)
        waitUntil { vm.state.value.leaves.size == 6 }
        val events = mutableListOf<ServersEvent>()
        val collectJob = launch { vm.events.collect { events += it } }
        vm.smartConnect()
        waitUntil { vm.state.value.smartConnect == null && delegate.connects.isNotEmpty() }
        collectJob.cancel()
        assertEquals("lowest-ping server tried first", listOf("605"), delegate.connects)
        assertEquals(1, h.bridge.verifyCalls)
        assertTrue(events.any { it is ServersEvent.NavigateHome })
        assertEquals("605", vm.state.value.selectedServerId)
    }

    @Test
    fun smartConnect_fallsThroughToNextBatch() = runVmTest {
        val h = harness(FakeService())
        h.bridge.pingMsById = mapOf(
            "601" to 120L, "602" to 90L, "603" to 42L,
            "604" to 200L, "605" to 15L, "606" to 33L,
        )
        // Whole first batch dead (5 falses), 606 verifies.
        h.bridge.verifyQueue.addAll(listOf(false, false, false, false, false, true))
        seedCache(h)
        warmReads(h)
        val delegate = FakeDelegate()
        val vm = viewModel(h, delegate.delegate)
        waitUntil { vm.state.value.leaves.size == 6 }
        val events = mutableListOf<ServersEvent>()
        val collectJob = launch { vm.events.collect { events += it } }
        vm.smartConnect()
        waitUntil { delegate.connects.size == 6 }
        // The run must finish (state cleared) once 606 verifies.
        waitUntil { vm.state.value.smartConnect == null }
        collectJob.cancel()
        // Batch 1 in ping order (605, 603, 602, 601, 604), then 606.
        assertEquals(
            listOf("605", "603", "602", "601", "604", "606"),
            delegate.connects,
        )
        assertEquals(6, h.bridge.verifyCalls)
        assertTrue(events.any { it is ServersEvent.NavigateHome })
        assertEquals("606", vm.state.value.selectedServerId)
    }

    @Test
    fun smartConnect_totalFailureLeavesTunnelDownWithHonestToast() = runVmTest {
        val h = harness(FakeService())
        h.bridge.pingMsById = mapOf(
            "601" to 120L, "602" to 90L, "603" to 42L,
            "604" to 200L, "605" to 15L, "606" to 33L,
        )
        h.bridge.verifyQueue.addAll(List(6) { false })
        seedCache(h)
        warmReads(h)
        val delegate = FakeDelegate()
        val vm = viewModel(h, delegate.delegate)
        waitUntil { vm.state.value.leaves.size == 6 }
        val events = mutableListOf<ServersEvent>()
        val collectJob = launch { vm.events.collect { events += it } }
        vm.smartConnect()
        waitUntil { vm.state.value.smartConnect == null && delegate.connects.size == 6 }
        waitUntil {
            events.any {
                it is ServersEvent.Toast && it.message == ServersViewModel.MSG_SMART_CONNECT_FAILED
            }
        }
        collectJob.cancel()
        assertEquals("every server tried", 6, delegate.connects.size)
        assertTrue("no fake success navigation", events.none { it is ServersEvent.NavigateHome })
        assertTrue(
            "honest failure toast",
            events.any {
                it is ServersEvent.Toast && it.message == ServersViewModel.MSG_SMART_CONNECT_FAILED
            },
        )
        assertTrue("tunnel torn down", h.bridge.disconnectCalls >= 1)
    }

    @Test
    fun smartConnect_userDisconnectCancelsTheRun() = runVmTest {
        val h = harness(FakeService())
        seedCache(h)
        warmReads(h)
        val delegate = FakeDelegate().apply { parkConnects = true }
        val vm = viewModel(h, delegate.delegate)
        waitUntil { vm.state.value.leaves.size == 6 }
        vm.smartConnect()
        // The first attempt parks in the delegate (connecting...) —
        // waitForCurrent, NOT waitUntil: advanceUntilIdle() would
        // fast-forward the parked attempt's 35 s timeout and finish
        // the whole run before the disconnect is even simulated.
        waitForCurrent {
            delegate.connects.size == 1 &&
                vm.state.value.smartConnect?.phase == SmartConnectPhase.CONNECTING
        }
        // The user hits power/disconnect: CONNECTING → DISCONNECTED.
        // runCurrent() lets the watcher see the flip without
        // advancing virtual time into the connect timeout.
        h.bridge.fakeStatus.value = TunnelBridge.VpnStatus(state = MetaVpnService.STATE_CONNECTING)
        runCurrent()
        h.bridge.fakeStatus.value = TunnelBridge.VpnStatus()
        waitForCurrent { vm.state.value.smartConnect == null }
        assertEquals("no further server tried after the disconnect", 1, delegate.connects.size)
        assertTrue("tunnel left down", h.bridge.disconnectCalls >= 1)
    }

    @Test
    fun smartConnect_expiredAccountAbortsAfterFirstServer() = runVmTest {
        val h = harness(FakeService())
        h.bridge.pingMsById = mapOf(
            "601" to 120L, "602" to 90L, "603" to 42L,
            "604" to 200L, "605" to 15L, "606" to 33L,
        )
        seedCache(h)
        warmReads(h)
        // Every server reports the expired-account code: the run must
        // stop after the first attempt — trying the rest is pointless.
        val delegate = FakeDelegate(
            errorCodeById = mapOf(
                "601" to "subscription_expired", "602" to "subscription_expired",
                "603" to "subscription_expired", "604" to "subscription_expired",
                "605" to "subscription_expired", "606" to "subscription_expired",
            ),
        )
        val vm = viewModel(h, delegate.delegate)
        waitUntil { vm.state.value.leaves.size == 6 }
        val events = mutableListOf<ServersEvent>()
        val collectJob = launch { vm.events.collect { events += it } }
        vm.smartConnect()
        waitUntil { vm.state.value.smartConnect == null && delegate.connects.size == 1 }
        waitUntil {
            events.any {
                it is ServersEvent.Toast && it.message == ServersViewModel.MSG_SUBSCRIPTION_EXPIRED
            }
        }
        collectJob.cancel()
        assertEquals("only the first (lowest-ping) server tried", listOf("605"), delegate.connects)
        assertEquals("no verification attempted on an expired account", 0, h.bridge.verifyCalls)
        assertTrue("no fake success navigation", events.none { it is ServersEvent.NavigateHome })
        assertTrue(
            "expiry/reseller toast, not the generic failure toast",
            events.any {
                it is ServersEvent.Toast && it.message == ServersViewModel.MSG_SUBSCRIPTION_EXPIRED
            },
        )
        assertTrue("tunnel left down", h.bridge.disconnectCalls >= 1)
    }

    // -- C. Smart auto-connect navigation (issue E, 2026-12-11) --------------

    /**
     * Screen-level navigation test: the VM emitting
     * `ServersEvent.NavigateHome` is already covered in section B,
     * but that does not prove the SCREEN acts on it. This renders
     * the real [ServersScreen] with the real ViewModel and asserts
     * the `onNavigateHome` callback (wired to `navigateTab(HOME)` in
     * MetaNavHost) fires when a smart run verifies a server.
     *
     * Note the manual row tap navigates IMMEDIATELY (the event is
     * emitted before the connect starts), while smart connect only
     * navigates on verified success — so this test scripts the
     * verification to pass and asserts the callback still fires.
     */
    @Test
    fun smartConnectSuccess_navigatesHomeThroughTheScreen() {
        val h = harness(FakeService())
        h.bridge.pingMsById = mapOf(
            "601" to 120L, "602" to 90L, "603" to 42L,
            "604" to 200L, "605" to 15L, "606" to 33L,
        )
        // 605 (lowest ping) verifies on the first try.
        h.bridge.verifyQueue.addAll(listOf(true))
        seedCache(h)
        runBlocking {
            h.repo.cachedServers().first()
            h.prefs.lastServerId.first()
        }
        val delegate = FakeDelegate()
        val vm = viewModel(h, delegate.delegate)
        val navigatedHome = AtomicBoolean(false)
        composeRule.setContent {
            MetaTheme(themeMode = ThemeMode.LIGHT, accent = AccentKey.MINT) {
                ServersScreen(viewModel = vm, onNavigateHome = { navigatedHome.set(true) })
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) { vm.state.value.leaves.size == 6 }
        vm.smartConnect()
        composeRule.waitUntil(timeoutMillis = 15_000) { navigatedHome.get() }
        assertTrue("smart-connect success must navigate Home", navigatedHome.get())
        assertEquals("lowest-ping server tried first", listOf("605"), delegate.connects)
        // No runVmTest here (real-time compose waits), so cancel the
        // VM scope + bridge explicitly: the init status-collect never
        // stops on its own and would otherwise keep reading
        // Dispatchers.Main into the next test's setMain() (same
        // poison as the CI run 48691707352 attempt-2 flake).
        vm.viewModelScope.cancel()
        h.bridge.close()
    }

    companion object {
        /** Synthetic panel payload — never real server data (6 leaves). */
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
                                    id = JsonPrimitive("601"),
                                    name = "آلمان · node-1",
                                    suggested = JsonPrimitive(true),
                                ),
                                ServerNode(id = JsonPrimitive("602"), name = "آلمان · node-2"),
                                ServerNode(id = JsonPrimitive("603"), name = "آلمان · node-3"),
                                ServerNode(id = JsonPrimitive("604"), name = "آلمان · node-4"),
                                ServerNode(id = JsonPrimitive("605"), name = "آلمان · node-5"),
                                ServerNode(id = JsonPrimitive("606"), name = "آلمان · node-6"),
                            ),
                        ),
                    ),
                ),
            ),
        )
    }
}
