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
import com.meta.vpn.tunnel.TunnelException
import com.meta.vpn.ui.home.HomeConnectionState
import com.meta.vpn.ui.home.HomeViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Failover + stuck-CONNECTING regression tests (2026-12-10, second
 * urgent bug): the Home screen OFTEN got stuck on «در حال اتصال...»
 * (CONNECTING spinner, timer 00:00:00) and never resolved, even
 * though the bridge has a 30 s timeout.
 *
 * Root causes fixed here:
 *  - Every failure path in `connectToSelectedInner` only reset the
 *    UI when the attempt still "owned" it (`ownsUi(selected)`). A
 *    list refresh landing mid-connect could move the selection, and
 *    then the failing attempt silently skipped the reset — the
 *    spinner had no live attempt behind it and never cleared.
 *  - There was no failover at all: a timeout ended in a bare
 *    failure toast, and the user had to tap again.
 *
 * Fix: the failure path always drops a CONNECTING UI that belongs to
 * no live attempt (inner final block + `connectToSelected`
 * backstop), and a failed attempt now fails over, silently, to the
 * next server in the SAME country that passes REAL traffic
 * (`verifyTunnelTraffic`) — at most 4 siblings — before an honest
 * failure. A server that never reports connected is bounded by the
 * bridge's 30 s timeout and then either fails over or fails honestly.
 *
 * Same harness pattern as HomeConnectCancelTest: the repository is
 * wired to a fake [MetaApiService]; the bridge is a scripted
 * subclass whose connect/verify are fully controlled. The fake
 * connect MIRRORS the real bridge's timeout: a parked attempt
 * throws `TunnelException("connect_timeout")` after 30 s of virtual
 * time, exactly like `TunnelBridge.awaitConnected`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeFailoverTest {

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

    /**
     * Scripted bridge: connect is per-server (a parked server mirrors
     * the real 30 s timeout), verify is scripted per last-connected
     * server (a candidate that "connects" but carries no traffic is
     * the fragment case — it must be skipped).
     */
    private class FakeBridge(ctx: Context) : TunnelBridge(ctx) {
        val fakeStatus = MutableStateFlow(VpnStatus())
        override val status: StateFlow<VpnStatus> get() = fakeStatus
        override fun getStatus(): VpnStatus = fakeStatus.value

        var connectCalls = 0
        val connectCallsById = mutableListOf<String>()
        var connectBehaviorById: Map<String, suspend () -> Unit> = emptyMap()
        var connectBehavior: suspend (ConnectParams) -> Unit = {}
        var disconnectCalls = 0
        var lastConnectedId: String? = null
        var verifyById: Map<String, Boolean> = emptyMap()

        override suspend fun connect(params: ConnectParams) {
            connectCalls++
            connectCallsById += params.serverId
            lastConnectedId = params.serverId
            connectBehaviorById[params.serverId]?.invoke() ?: connectBehavior(params)
        }

        override suspend fun disconnect() {
            disconnectCalls++
        }

        override suspend fun ping(config: String): PingResult =
            PingResult(42, "127.0.0.1", 443)

        override suspend fun verifyTunnelTraffic(timeoutMs: Long): Boolean =
            verifyById[lastConnectedId] ?: true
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

    /** Collects toasts into [out] (started before the tap). Cancelled via [cleanups]. */
    private fun TestScope.collectToasts(vm: HomeViewModel, out: MutableList<String>) {
        val job = launch { vm.toast.collect { out += it } }
        cleanups += { job.cancel() }
        runCurrent()
    }

    /** Germany with ONLY 599 (no same-country sibling) + Netherlands 602. */
    private fun singleGermanFixture() = ServersResponse(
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

    /** Germany with 599, 600, 601 (three same-country siblings) + Netherlands 602. */
    private fun threeGermanFixture() = ServersResponse(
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
                            ServerNode(
                                id = JsonPrimitive("601"),
                                name = "آلمان · node-3",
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

    /** Fixture WITHOUT 599: Germany has only 600 (suggested) + Netherlands 602. */
    private fun without599Fixture() = ServersResponse(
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
                                id = JsonPrimitive("600"),
                                name = "آلمان · node-2",
                                suggested = JsonPrimitive(true),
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

    /** A parked connect that mirrors the real bridge: 30 s, then `connect_timeout`. */
    private suspend fun parkedConnect(gate: CompletableDeferred<Unit>) {
        withTimeoutOrNull(30_000) { gate.await() }
            ?: throw TunnelException("connect_timeout", "Timed out waiting for the tunnel to come up")
    }

    // -- 1. Timeout → failover to the same-country sibling ------------------

    @Test
    fun timeoutOnFirstServer_failsOverToSameCountrySibling() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        val toasts = mutableListOf<String>()
        collectToasts(vm, toasts)
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        h.bridge.connectBehaviorById = mapOf(
            "599" to {
                started.complete(Unit)
                parkedConnect(gate)
            },
            "600" to {},
        )
        h.bridge.verifyById = mapOf("600" to true)
        vm.onPowerButton()
        // Wait until the attempt has REACHED the bridge (not just the
        // UI flip — the UI turns CONNECTING before the /connect fetch,
        // and advancing time before the attempt parks would race the
        // timeout it schedules).
        waitForCurrent { started.isCompleted }
        // The 30 s bridge timeout fires on virtual time; the failover
        // then tries the sibling in the same country.
        advanceTimeBy(30_000)
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTED }
        assertEquals(
            "the failover must land on the same-country sibling",
            "600", vm.ui.value.selectedServer?.id,
        )
        assertEquals(
            "exactly two attempts: the timed-out server, then its sibling",
            listOf("599", "600"), h.bridge.connectCallsById,
        )
        assertTrue(
            "a successful failover must not toast a failure",
            toasts.none { it.contains("ناموفق") },
        )
    }

    // -- 2. Timeout with no working sibling → honest failure, no retry loop --

    @Test
    fun timeoutWithNoWorkingSibling_failsHonestly() = runLoadTest {
        val service = FakeService()
        service.serversBehavior = { Response.success(singleGermanFixture()) }
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        val toasts = mutableListOf<String>()
        collectToasts(vm, toasts)
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        h.bridge.connectBehaviorById = mapOf(
            "599" to {
                started.complete(Unit)
                parkedConnect(gate)
            },
        )
        vm.onPowerButton()
        waitForCurrent { started.isCompleted }
        advanceTimeBy(30_000)
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.DISCONNECTED }
        assertEquals(
            "a server that never reports connected must leave CONNECTING within the timeout",
            HomeConnectionState.DISCONNECTED, vm.ui.value.connection,
        )
        assertTrue("the failure must be reported once, honestly", toasts.isNotEmpty())
        assertEquals("exactly one attempt — no retry loop", 1, h.bridge.connectCalls)
        // Grace period: nothing retries behind the user's back.
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("still exactly one attempt after the grace period", 1, h.bridge.connectCalls)
        assertEquals(HomeConnectionState.DISCONNECTED, vm.ui.value.connection)
    }

    // -- 3. A candidate that connects but carries no traffic is skipped ----

    @Test
    fun connectedButDeadCandidate_isSkippedForNextSibling() = runLoadTest {
        val service = FakeService()
        service.serversBehavior = { Response.success(threeGermanFixture()) }
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        h.bridge.connectBehaviorById = mapOf(
            "599" to {
                started.complete(Unit)
                parkedConnect(gate)
            },
            "600" to {},
            "601" to {},
        )
        // 600 "connects" but carries no traffic (the fragment case);
        // 601 carries real traffic.
        h.bridge.verifyById = mapOf("600" to false, "601" to true)
        vm.onPowerButton()
        waitForCurrent { started.isCompleted }
        advanceTimeBy(30_000)
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.CONNECTED }
        assertEquals(
            "the dead candidate must be skipped for the next sibling",
            "601", vm.ui.value.selectedServer?.id,
        )
        assertEquals(
            "all three siblings tried in order",
            listOf("599", "600", "601"), h.bridge.connectCallsById,
        )
        assertEquals(
            "the dead session must be torn down before moving on",
            1, h.bridge.disconnectCalls,
        )
    }

    // -- 4. The stuck-spinner root cause: selection moves mid-connect ------

    @Test
    fun stuckSpinnerClearedWhenSelectionMovesMidConnect() = runLoadTest {
        val service = FakeService()
        val h = harness(service)
        setupCache(h)
        val vm = loadedVm(h)
        val toasts = mutableListOf<String>()
        collectToasts(vm, toasts)
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        h.bridge.connectBehaviorById = mapOf(
            "599" to {
                started.complete(Unit)
                gate.await()
                throw TunnelException("connect_timeout", "Timed out waiting for the tunnel to come up")
            },
        )
        vm.onPowerButton()
        waitForCurrent { started.isCompleted }
        // A list refresh lands mid-connect and the panel no longer
        // lists 599: the selection moves to 600. Before the fix the
        // failing attempt then saw ownsUi(599) == false and left the
        // spinner up forever, with no toast.
        service.serversBehavior = { Response.success(without599Fixture()) }
        vm.retryServers()
        waitForCurrent { vm.ui.value.selectedServer?.id == "600" }
        assertEquals(
            "the selection really moved (else this is not the repro)",
            "600", vm.ui.value.selectedServer?.id,
        )
        assertEquals(
            "the spinner is still up while the attempt is in flight",
            HomeConnectionState.CONNECTING, vm.ui.value.connection,
        )
        gate.complete(Unit)
        waitForCurrent { vm.ui.value.connection == HomeConnectionState.DISCONNECTED }
        assertEquals(
            "the spinner must clear even though the selection moved mid-connect",
            HomeConnectionState.DISCONNECTED, vm.ui.value.connection,
        )
        assertTrue("the failure must still be reported once", toasts.isNotEmpty())
        assertEquals("no failover: the server is gone from the list", 1, h.bridge.connectCalls)
    }
}
