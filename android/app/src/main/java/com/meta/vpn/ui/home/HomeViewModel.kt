package com.meta.vpn.ui.home

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonElement
import com.meta.vpn.MetaVpnService
import com.meta.vpn.data.ApiException
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.data.PreferencesStore
import com.meta.vpn.data.ServerLeaf
import com.meta.vpn.data.ServerList
import com.meta.vpn.data.api.AdSlot
import com.meta.vpn.data.api.MetaApiClient
import com.meta.vpn.di.AppContainer
import com.meta.vpn.tunnel.TunnelBridge
import com.meta.vpn.tunnel.TunnelException
import com.meta.vpn.ui.BaseViewModel
import com.meta.vpn.ui.servers.ServerConnectDelegate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/** One-shot toast hand-off from Login → Home (welcome / settings-sync). */
object HomeToastHandoff {
    var pendingToast: String? = null
}

enum class HomeConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
}

/** Selected server, as rendered on the Home card (SPEC §2.3 item 5). */
data class SelectedServer(
    val id: String,
    val countryName: String,
    val flag: String,
    val label: String,
    val isSuggested: Boolean,
) {
    /** `{Country} – {label}`. */
    val displayName: String get() = serverDisplayName(countryName, label)
}

data class HomeUiState(
    val connection: HomeConnectionState = HomeConnectionState.DISCONNECTED,
    val selectedServer: SelectedServer? = null,
    val serversLoading: Boolean = true,
    /**
     * The first server fetch failed with NO list at all (no cache):
     * the card shows the honest error state with retry — never the
     * empty state. False only when a list exists or a load is in
     * flight; a panel that truly returns zero servers leaves this
     * false (that is the only empty-state case).
     */
    val serversLoadError: Boolean = false,
    val adSlot: AdSlot? = null,
)

/**
 * Home ViewModel (SPEC §2.3 + §1.3 step 6 + §2.3.5).
 *
 * - Reads the REAL tunnel state from [TunnelBridge.getStatus] first, on
 *   cold start: if the service is already connected/connecting (app was
 *   closed while the VPN was on, or the service auto-resumed after boot)
 *   Home renders that state — it NEVER defaults to disconnected while
 *   the VPN icon is up (recorded real-user bug, SPEC §1.3 step 6).
 *   Caveat: the service's status JSON carries no connected-since, so a
 *   restored connection's timer restarts at `۰۰:۰۰:۰۰`.
 * - Live speed comes from the bridge's 1 s status flow (the service's
 *   1 s tick) — never polled faster, never animated per frame; the
 *   formatted strings are precomputed here, not in composition (SPEC §6).
 * - Ping: one probe per server per 60 s, on select/connect only; a
 *   failed probe releases the cache slot and leaves the ping hidden —
 *   never a made-up number (SPEC §2.3.3).
 * - Auto-connect runs at most once per launch, after the server list
 *   loads: server-synced `auto_connect` + `was-connected` flag + a
 *   non-empty list; target is the last server, else the suggested one.
 *
 * [connectToServer] is public so the Servers screen (built by another
 * agent) can route a row tap through it: select silently + go Home +
 * connect (if already connected, disconnect first). The coordinator
 * should share ONE HomeViewModel instance between the Home and Servers
 * graph entries so a server tap lands here.
 */
class HomeViewModel(
    private val repository: MetaRepository,
    private val bridge: TunnelBridge,
    private val prefs: PreferencesStore,
    private val apiClient: MetaApiClient,
) : BaseViewModel(), ServerConnectDelegate {

    /** Production convenience: dependencies come from the app container. */
    constructor(container: AppContainer) : this(
        container.repository,
        container.tunnelBridge,
        container.preferencesStore,
        container.apiClient,
    )

    private val _ui = MutableStateFlow(HomeUiState())
    val ui: StateFlow<HomeUiState> = _ui.asStateFlow()

    /**
     * Hot 1 s state, split OUT of [ui] on purpose (perf, 2026-12-09):
     * the bridge ticks every second while connected and the timer ticks
     * every second, and every [ui] emission used to recompose the WHOLE
     * Home screen (header, power button + rings, server card — 2–3
     * full recompositions/sec while connected). These two flows are
     * collected only by the pill / chip that render them, so a tick
     * recomposes two Text nodes and nothing else. StateFlow dedupes
     * equal values, so a tick whose formatted text did not change
     * emits nothing at all.
     */
    /** Precomputed `HH:MM:SS` (Persian digits) — no formatting in composition. */
    private val _timerText = MutableStateFlow(formatTimer(0))
    val timerText: StateFlow<String> = _timerText.asStateFlow()

    /** Precomputed chip text: live speed pair while connected, ping while disconnected, else null. */
    private val _chipText = MutableStateFlow<String?>(null)
    val chipText: StateFlow<String?> = _chipText.asStateFlow()

    /** Last rates seen on the 1 s bridge tick (plain fields — never state). */
    private var lastDownBytesPerSec: Long = 0
    private var lastUpBytesPerSec: Long = 0
    /** Measured ping per server id (ms) — plain map, never state. */
    private val pingByServer = mutableMapOf<String, Long>()

    /** One toast at a time; the screen shows it for 2200 ms (SPEC §0). */
    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val toast: SharedFlow<String> = _toast.asSharedFlow()

    private var leaves: List<ServerLeaf> = emptyList()
    private var countries: List<com.meta.vpn.data.ServerCountry> = emptyList()
    private var suggestedId: String? = null
    private var lastConfig: String? = null
    private val pingAt = mutableMapOf<String, Long>()
    private var timerJob: Job? = null
    private var autoConnectTried = false
    private var connectedSeconds: Long = 0

    /**
     * The in-flight connect, if any (item 2, 2026-12-10): the launched
     * job until [connectToSelected] starts, then the child job it runs
     * in — so [disconnectNow] can cancel a pending connect no matter
     * which launch site started it (power tap, server tap, pending
     * drain, auto-connect). Cancelling only the launcher would leave a
     * drain connect — which runs inside the server-load job — alive.
     */
    private var connectJob: Job? = null
    /**
     * A disconnect landed while a start was in flight (item 2): the
     * service's start intent is already queued ahead of the stop on
     * its single-thread executor, so the start still lands first and
     * its CONNECTING/CONNECTED broadcasts must NOT be adopted as a
     * live connection (no UI flip, no wasConnected write) — the queued
     * stop tears it down right after. Cleared when the bridge reports
     * DISCONNECTED/ERROR, or when a new connect starts.
     */
    private var disconnectPending = false
    /**
     * The user disconnected by hand this launch (item 2): auto-connect
     * must not resurrect the tunnel afterwards (e.g. the tail of a
     * load that was still running when the disconnect landed).
     */
    private var manualDisconnect = false

    /** The in-flight server load; a new load (retry / ensure) cancels or skips it. */
    private var serversJob: Job? = null
    /**
     * True only while a load is genuinely fetching (flipped in the
     * job's `finally`, BEFORE the tail — the pending-connect drain +
     * auto-connect — so [ensureServersLoaded] called during the tail
     * starts a fresh load instead of skipping on a finished fetch).
     */
    private var serversLoadInFlight = false
    /** A power-button tap that arrived with no list yet: connect when the load lands. */
    private var pendingPowerConnect = false
    /** A Servers-row tap that arrived with no list yet: connect to this id when it lands. */
    private var pendingConnectServerId: String? = null
    private var pendingConnectCallback: ((String?) -> Unit)? = null

    /**
     * Screenshot-test freeze (visual gate, 2026-12-09): once a test
     * installs a state via [setScreenshotState], the network-driven
     * updates below (server fetch, ad slot, bridge status, 1 s timer)
     * are discarded instead of overwriting the installed state. The
     * freeze is test-only — production never sets it, so behaviour is
     * unchanged outside screenshot tests.
     */
    private var screenshotFrozen = false

    /**
     * Install a screenshot state (connected / connecting /
     * disconnected-with-server) and freeze network updates. The 1 s
     * timer is stopped so a seeded `timer` text stays put for the
     * capture instead of ticking away from it.
     */
    @VisibleForTesting
    fun setScreenshotState(ui: HomeUiState, timer: String? = null, chip: String? = null) {
        screenshotFrozen = true
        stopTimer()
        _ui.value = ui
        timer?.let { _timerText.value = it }
        chip?.let { _chipText.value = chip }
    }

    init {
        viewModelScope.launch { collectBridgeStatus() }
        viewModelScope.launch {
            // 1. Real tunnel state FIRST (bug-5 rule) — before any
            //    assumption about being disconnected.
            adoptBridgeState(bridge.getStatus(), restored = true)
            // 2. Server list, cache-first (bug-3 fix): the cached list
            //    renders at once and the refresh runs behind it, so
            //    3. auto-connect can run against the cache immediately
            //    (and retries after the refresh lands, once per launch),
            //    then 4. the house ad slot.
            // The Home banner is owned by the Messages agent's
            // `com.meta.vpn.ui.messages.HomeBanner` (shared MessagesViewModel),
            // not by this ViewModel.
            loadServers()
            maybeAutoConnect()
            refreshAdSlot()
        }
    }

    // -- Tunnel status ------------------------------------------------------

    private suspend fun collectBridgeStatus() {
        bridge.status.collect { status -> adoptBridgeState(status, restored = false) }
    }

    /**
     * Applies a bridge status. Transitions driven by the service (an
     * unexpected death, a boot resume) are adopted here; transitions
     * driven by our own connect()/disconnect() calls are set by those
     * methods and this stays idempotent for them.
     */
    private fun adoptBridgeState(status: TunnelBridge.VpnStatus, restored: Boolean) {
        if (screenshotFrozen) return
        if (disconnectPending) {
            // A start the user cancelled is still landing (see
            // [disconnectPending]): ignore its CONNECTING/CONNECTED
            // broadcasts. Only a terminal state clears the flag — the
            // queued stop has landed and the tunnel is really down.
            if (status.isError || status.state == MetaVpnService.STATE_DISCONNECTED) {
                disconnectPending = false
            } else {
                return
            }
        }
        // Item 3: a CONNECTED broadcast for a server that is no
        // longer selected is a superseded attempt's session coming up
        // (its start was already queued when the user tapped another
        // server) — never adopt it, or the UI would show connected to
        // the wrong server. No selection yet (boot restore) still
        // adopts: there is nothing to mismatch against.
        if (status.isConnected && status.serverId.isNotEmpty()) {
            val selectedId = _ui.value.selectedServer?.id
            if (selectedId != null && status.serverId != selectedId) return
        }
        // Live speed (1 s tick): update the chip ONLY when the raw
        // rates changed, and never touch _ui — the tick must not
        // recompose the whole Home screen. _chipText dedupes equal
        // formatted strings, so a tick with unchanged display text
        // emits nothing at all.
        if (status.isConnected) {
            if (status.downlinkRate != lastDownBytesPerSec ||
                status.uplinkRate != lastUpBytesPerSec
            ) {
                lastDownBytesPerSec = status.downlinkRate
                lastUpBytesPerSec = status.uplinkRate
                refreshChipText()
            }
        }
        when {
            status.isConnected -> {
                if (_ui.value.connection != HomeConnectionState.CONNECTED) {
                    setConnected(restored = restored)
                }
            }
            status.isConnecting -> {
                if (_ui.value.connection == HomeConnectionState.DISCONNECTED) {
                    _ui.update { it.copy(connection = HomeConnectionState.CONNECTING) }
                }
            }
            status.isError || status.state == MetaVpnService.STATE_DISCONNECTED -> {
                if (_ui.value.connection == HomeConnectionState.CONNECTED) {
                    // Unexpected tunnel death while connected.
                    viewModelScope.launch { prefs.setWasConnected(false) }
                    stopTimer()
                    connectedSeconds = 0
                    lastDownBytesPerSec = 0
                    lastUpBytesPerSec = 0
                    _timerText.value = formatTimer(0)
                    _ui.update {
                        it.copy(connection = HomeConnectionState.DISCONNECTED)
                    }
                    refreshChipText()
                    showToast(status.error?.takeIf { it.isNotBlank() } ?: "اتصال قطع شد")
                }
            }
        }
    }

    private fun setConnected(restored: Boolean) {
        connectedSeconds = 0
        _timerText.value = formatTimer(0)
        _ui.update { it.copy(connection = HomeConnectionState.CONNECTED) }
        refreshChipText()
        startTimer()
        if (!restored) {
            viewModelScope.launch { prefs.setWasConnected(true) }
        }
    }

    private fun startTimer() {
        if (screenshotFrozen) return
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (true) {
                delay(1000)
                if (_ui.value.connection != HomeConnectionState.CONNECTED) break
                connectedSeconds += 1
                // Timer-only flow: the tick recomposes the pill's Text,
                // never the screen.
                _timerText.value = formatTimer(connectedSeconds)
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    /** Chip: live speed pair while connected, measured ping while disconnected, else hidden. */
    private fun refreshChipText() {
        val state = _ui.value
        val chip = when (state.connection) {
            HomeConnectionState.CONNECTED ->
                formatSpeedPair(lastDownBytesPerSec, lastUpBytesPerSec)
            HomeConnectionState.DISCONNECTED ->
                state.selectedServer?.let { pingByServer[it.id] }?.let(::formatPing)
            HomeConnectionState.CONNECTING -> null
        }
        // StateFlow assignment dedupes equal strings — no emission
        // when the displayed chip did not change.
        _chipText.value = chip
    }

    // -- Power button / connect / disconnect --------------------------------

    fun onPowerButton() {
        when (_ui.value.connection) {
            HomeConnectionState.DISCONNECTED ->
                launchConnect { connectToSelected() }
            HomeConnectionState.CONNECTED -> disconnectNow()
            // Item 2 (2026-12-10): a tap while connecting used to be
            // ignored (`Unit`) — the button did nothing and the tunnel
            // came up anyway. It is a disconnect, like any other.
            HomeConnectionState.CONNECTING -> disconnectNow()
        }
    }

    /**
     * Starts a connect flow as the one tracked in-flight connect; a
     * new connect cancels any previous one (a tap supersedes a
     * pending drain/auto-connect instead of racing it).
     */
    private fun launchConnect(block: suspend () -> Unit) {
        connectJob?.cancel()
        connectJob = viewModelScope.launch { block() }
    }

    /**
     * Server tap (Servers row / featured `اتصال` / auto-connect card):
     * select silently (no `سرور … انتخاب شد` toast), measure its ping,
     * and connect — disconnecting first if already connected.
     *
     * This is the ONE connect path: the Servers screen delegates here
     * (see [ServerConnectDelegate]). The `/connect` blob it reports
     * back is reused for this server's ping probe (no second
     * `/connect` call); the in-flight flag clears on any outcome
     * (success or failure) so a failed tap never leaves the list
     * unresponsive.
     */
    override fun connectToServer(serverId: String, onConnectResult: ((String?) -> Unit)?) {
        launchConnect {
            if (leaves.none { it.id == serverId }) {
                if (leaves.isEmpty()) {
                    // Bug-3 (2026-12-10): the list is not loaded yet —
                    // fresh install: Home's first load ran BEFORE login
                    // and the panel 401'd it, so `leaves` is still
                    // empty even though the Servers screen (loaded
                    // after login) shows the server. Refresh first and
                    // connect when it lands, instead of the false
                    // «no server» toast.
                    pendingConnectServerId = serverId
                    pendingConnectCallback = onConnectResult
                    showToast(MSG_LOADING_SERVERS)
                    if (_ui.value.serversLoadError) retryServers() else ensureServersLoaded()
                } else {
                    // List loaded, but this id is gone — honest answer.
                    showToast(MSG_NO_SERVER)
                    onConnectResult?.invoke(null)
                }
                return@launchConnect
            }
            val blob = connectToLeaf(serverId)
            onConnectResult?.invoke(blob)
        }
    }

    /**
     * Selects [serverId] and connects; returns the `/connect` blob on success, null otherwise.
     * Shared by [connectToServer] and the pending-connect drain below.
     *
     * Item 3 (2026-12-10): a switch no longer awaits the old tunnel's
     * teardown. The service's `handleStart` tears the old session
     * down itself (the usage delta stays pending via
     * `capturePendingDelta`, reported by the new session) — awaiting
     * `bridge.disconnect()` first paid for the same teardown twice,
     * plus the synchronous usage POST inside `handleStop`. The UI
     * flips straight to CONNECTING (never a DISCONNECTED flicker,
     * never shown connected to the old server) and
     * `bridge.connect()`'s server-aware wait settles on the NEW
     * server. The same applies mid-connect: a tap on another server
     * while one is still connecting supersedes it instead of doing
     * nothing (the old guard returned null while CONNECTING).
     */
    private suspend fun connectToLeaf(serverId: String): String? {
        selectServer(serverId)
        val switching = _ui.value.connection == HomeConnectionState.CONNECTED ||
            _ui.value.connection == HomeConnectionState.CONNECTING
        if (switching) {
            _ui.update { it.copy(connection = HomeConnectionState.CONNECTING) }
        }
        return connectToSelected(allowConnecting = switching)
    }

    /**
     * Connects to the selected server; returns the `/connect` blob on success, null otherwise.
     *
     * Runs in a child job of the caller's scope ([connectJob], item 2):
     * a disconnect cancels this job — and with it the in-flight
     * `repository.connect()` / `bridge.connect()` awaits — no matter
     * which launch site started it (power tap, server tap, pending
     * drain inside the server-load job, auto-connect). The child stays
     * attached to its parent, so cancelling the parent (e.g. a server
     * retry cancelling the load) still cancels the connect too.
     *
     * @param allowConnecting item 3: a switch starts while the UI is
     * CONNECTING (from CONNECTED, or superseding another connect);
     * every other caller must start from DISCONNECTED.
     */
    private suspend fun connectToSelected(allowConnecting: Boolean = false): String? {
        val childJob = Job(coroutineContext[Job])
        connectJob = childJob
        try {
            return withContext(childJob) { connectToSelectedInner(allowConnecting) }
        } finally {
            if (connectJob === childJob) connectJob = null
        }
    }

    private suspend fun connectToSelectedInner(allowConnecting: Boolean = false): String? {
        disconnectPending = false
        val selected = _ui.value.selectedServer
        if (selected == null || leaves.isEmpty()) {
            if (leaves.isEmpty()) {
                // No list yet: refresh first and connect when it lands
                // (bug-3, 2026-12-10) instead of the false «no server»
                // toast. A panel that truly returns zero servers still
                // gets the honest toast below — this branch only runs
                // while the list was never loaded.
                pendingPowerConnect = true
                showToast(MSG_LOADING_SERVERS)
                if (_ui.value.serversLoadError) retryServers() else ensureServersLoaded()
            } else {
                showToast(MSG_NO_SERVER)
            }
            return null
        }
        if (_ui.value.connection != HomeConnectionState.DISCONNECTED && !allowConnecting) return null
        _ui.update { it.copy(connection = HomeConnectionState.CONNECTING) }
        try {
            val info = repository.connect(selected.id)
            if (info.isNullOrBlank()) {
                if (ownsUi(selected)) {
                    setDisconnectedUi()
                    showToast(MSG_NO_SERVER)
                }
                return null
            }
            lastConfig = info
            prefs.setLastServerId(selected.id)
            val toggles = prefs.getToggles()
            bridge.connect(
                TunnelBridge.ConnectParams(
                    config = info,
                    serverName = selected.displayName,
                    serverId = selected.id,
                    token = apiClient.token ?: "",
                    adblock = toggles.adblock,
                    directIr = toggles.directIr,
                    killSwitch = toggles.killSwitch,
                    autoConnect = toggles.autoConnect,
                ),
            )
            // A superseding tap may have moved the selection on while
            // this attempt was in flight: the blob is still returned,
            // but the UI belongs to the newer attempt now — never mark
            // it connected to this (old) server.
            if (!ownsUi(selected)) return info
            prefs.setWasConnected(true)
            setConnected(restored = false)
            // Measure the connected server's latency with the same blob —
            // no second /connect call.
            measurePing(selected.id, configOverride = info)
            return info
        } catch (e: CancellationException) {
            // A disconnect (or a superseding connect) cancelled this
            // attempt: never swallow it as a failure and never toast —
            // the cancelling side already owns the UI state.
            throw e
        } catch (e: ApiException) {
            if (ownsUi(selected)) {
                setDisconnectedUi()
                showToast(
                    if (e.code == "network") {
                        "به سرور متصل نشد؛ اینترنت را بررسی کنید"
                    } else {
                        e.message?.takeIf { it.isNotBlank() }
                            ?: "اتصال ناموفق بود؛ دوباره تلاش کنید"
                    },
                )
            }
            return null
        } catch (e: TunnelException) {
            if (ownsUi(selected)) {
                setDisconnectedUi()
                showToast(connectErrorMessage(e.code, e.message))
            }
            return null
        } catch (_: Exception) {
            if (ownsUi(selected)) {
                setDisconnectedUi()
                showToast("اتصال ناموفق بود؛ دوباره تلاش کنید")
            }
            return null
        }
    }

    /**
     * Item 3: does this attempt still own the UI? The selection is
     * the user's current intent — once a newer tap moved it on, a
     * stale attempt must not flip the UI or toast for its own server.
     */
    private fun ownsUi(selected: SelectedServer): Boolean =
        _ui.value.selectedServer?.id == selected.id

    /**
     * Instant UI flip + stop. Always cancels a pending connect first
     * (item 2): the tap wins over a connect that is still handshaking
     * — the tunnel must not come up after the user asked to stop. The
     * service stop is requested for CONNECTED and for CONNECTING alike:
     * while connecting, the start intent is already queued ahead of the
     * stop on the service's single-thread executor, so the stop runs
     * right after the start lands and tears the session down; the UI
     * flips instantly and never waits on that teardown.
     */
    fun disconnectNow() {
        if (_ui.value.connection == HomeConnectionState.DISCONNECTED) return
        val wasConnecting = _ui.value.connection == HomeConnectionState.CONNECTING
        // Cancel the in-flight connect before anything else, so a
        // connect that is parked in `repository.connect()` or in
        // `bridge.connect()`'s wait never resumes into setConnected().
        connectJob?.cancel()
        connectJob = null
        manualDisconnect = true
        if (wasConnecting) disconnectPending = true
        setDisconnectedUi()
        viewModelScope.launch { prefs.setWasConnected(false) }
        viewModelScope.launch {
            try {
                bridge.disconnect()
            } catch (_: Exception) {
                // Best effort.
            }
        }
    }

    private fun setDisconnectedUi() {
        stopTimer()
        connectedSeconds = 0
        lastDownBytesPerSec = 0
        lastUpBytesPerSec = 0
        _timerText.value = formatTimer(0)
        _ui.update { it.copy(connection = HomeConnectionState.DISCONNECTED) }
        refreshChipText()
    }

    // -- Servers --------------------------------------------------------------

    /**
     * Ensures a server list is loaded (bug-3 fix, 2026-12-10): Home
     * is created once, at app launch — BEFORE login on a fresh
     * install — so the `init` load runs with no token, the panel
     * 401s it, and the list was never retried after login. HomeScreen
     * calls this every time it enters composition, and the connect
     * paths call it when they find no list: a no-op once a list (or
     * a load) exists, a fresh load otherwise.
     */
    fun ensureServersLoaded() {
        if (leaves.isNotEmpty()) return
        if (serversLoadInFlight) return
        loadServers()
    }

    /** Error-card retry: cancels any in-flight load and starts fresh. */
    fun retryServers() {
        serversJob?.cancel()
        loadServers()
    }

    /**
     * Cache-first server load (bug-3 fix, 2026-12-09; states fixed
     * 2026-12-10): the last-known-good list renders INSTANTLY from
     * DataStore and the network refresh runs in the background, never
     * blocking this call. The states are now honest and distinct:
     * loading (spinner) while the first fetch is in flight, an ERROR
     * state with retry when it fails with no list at all, and the
     * empty state ONLY when the panel truly returns zero servers — a
     * failed fetch must never masquerade as «no servers yet». A
     * failed refresh with a cache keeps the cached list + a toast,
     * exactly like before.
     */
    private fun loadServers() {
        serversJob = viewModelScope.launch {
            if (screenshotFrozen) return@launch
            serversLoadInFlight = true
            val cached = runCatching { repository.cachedServers().first() }.getOrNull()
            if (cached != null && cached.leaves.isNotEmpty()) {
                applyServers(cached)
                if (!screenshotFrozen) {
                    _ui.update { it.copy(serversLoading = false, serversLoadError = false) }
                }
            } else {
                // Screenshot freeze (visual gate): the installed state
                // must survive — an in-flight init load that started
                // before setScreenshotState ran would otherwise overwrite
                // the failed/empty capture with the loading spinner.
                if (!screenshotFrozen) {
                    _ui.update { it.copy(serversLoading = true, serversLoadError = false) }
                }
            }
            var loadFailed = false
            try {
                val list = repository.refreshServers()
                if (!screenshotFrozen) applyServers(list)
                // Splash refinement (best effort, short bound): the
                // splash id only re-points the suggested server.
                val splashId = withTimeoutOrNull(REFINE_WAIT_MS) {
                    runCatching { repository.fetchSplash() }.getOrNull()
                        ?.suggestedServerId?.let(::idString)
                }
                if (splashId != null && !screenshotFrozen) {
                    val refined = repository.withSuggestedServer(
                        ServerList(countries, leaves, suggestedId),
                        splashId,
                    )
                    if (refined.suggestedId != suggestedId) applyServers(refined)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!screenshotFrozen && leaves.isEmpty()) {
                    // No list at all: honest error state, NOT the empty
                    // state — the panel may simply be unreachable (or,
                    // on a fresh install, this load ran before login
                    // and the token was not there yet). The error card
                    // carries the message; no toast is needed (same
                    // pattern as the Servers screen).
                    loadFailed = true
                    _ui.update { it.copy(serversLoading = false, serversLoadError = true) }
                } else if (!screenshotFrozen) {
                    showToast(MSG_NETWORK)
                }
            } finally {
                serversLoadInFlight = false
                if (!screenshotFrozen) _ui.update { it.copy(serversLoading = false) }
            }
            if (screenshotFrozen) return@launch
            // The load settled: a connect tap that waited on it gets
            // its answer now — connect when a list exists, an honest
            // failure otherwise (never a hang, never a false toast).
            if (_ui.value.selectedServer != null) {
                drainPendingConnect()
            } else if (loadFailed) {
                failPendingConnect(MSG_NETWORK)
            } else {
                // The panel truly returned zero servers.
                failPendingConnect(MSG_NO_SERVER)
            }
            // The refresh may have been the first list this launch:
            // retry auto-connect against it (once-per-launch guard).
            maybeAutoConnect()
        }
    }

    /**
     * A connect tap waited on the load that just settled: connect now
     * that a list exists. Consumes the pending flags first so a
     * re-entrant tap cannot double-connect.
     */
    private suspend fun drainPendingConnect() {
        val pendingId = pendingConnectServerId
        if (pendingId != null) {
            pendingConnectServerId = null
            val callback = pendingConnectCallback
            pendingConnectCallback = null
            val blob = if (leaves.any { it.id == pendingId }) {
                connectToLeaf(pendingId)
            } else {
                showToast(MSG_NO_SERVER)
                null
            }
            callback?.invoke(blob)
            return
        }
        if (pendingPowerConnect) {
            pendingPowerConnect = false
            connectToSelected()
        }
    }

    /**
     * The load settled with no list: a waiting connect tap gets an
     * honest answer ([message]) instead of hanging. No-op when nothing
     * was waiting.
     */
    private fun failPendingConnect(message: String) {
        var hadPending = false
        if (pendingConnectServerId != null) {
            pendingConnectServerId = null
            pendingConnectCallback?.invoke(null)
            pendingConnectCallback = null
            hadPending = true
        }
        if (pendingPowerConnect) {
            pendingPowerConnect = false
            hadPending = true
        }
        if (hadPending) showToast(message)
    }

    /** Applies a fetched/cached list: leaves, selection, chip, ping. */
    private suspend fun applyServers(list: ServerList) {
        leaves = list.leaves.filter { !it.placeholder }
        countries = list.countries
        suggestedId = list.suggestedId
        val lastId = prefs.lastServerId.firstOrNull()
        val target = leaves.find { it.id == lastId }
            ?: leaves.find { it.id == list.suggestedId }
            ?: leaves.firstOrNull()
        val selected = target?.let { toSelectedServer(it) }
        if (!screenshotFrozen) {
            _ui.update {
                it.copy(serversLoading = false, serversLoadError = false, selectedServer = selected)
            }
            refreshChipText()
            selected?.let { measurePing(it.id) }
        }
    }

    private fun toSelectedServer(leaf: ServerLeaf): SelectedServer {
        val country = countries.find { it.id == leaf.countryId }
        return SelectedServer(
            id = leaf.id,
            countryName = country?.name.orEmpty(),
            flag = country?.flag ?: "🌐",
            label = leaf.city,
            isSuggested = leaf.id == suggestedId,
        )
    }

    private fun selectServer(serverId: String) {
        val leaf = leaves.find { it.id == serverId } ?: return
        val selected = toSelectedServer(leaf)
        _ui.update { it.copy(selectedServer = selected) }
        refreshChipText()
        measurePing(serverId)
    }

    private suspend fun maybeAutoConnect() {
        if (screenshotFrozen) return
        if (autoConnectTried) return
        if (manualDisconnect) return
        if (_ui.value.connection != HomeConnectionState.DISCONNECTED) return
        val toggles = try {
            prefs.getToggles()
        } catch (_: Exception) {
            return
        }
        val wasConnected = try {
            prefs.wasConnected.firstOrNull() ?: false
        } catch (_: Exception) {
            false
        }
        if (!toggles.autoConnect || !wasConnected || leaves.isEmpty()) return
        // Bug-3 fix: the attempt is only consumed once there is a list
        // to connect to — with cache-first loading the first call can
        // run before the refresh lands (empty leaves), and the
        // post-refresh retry must still get its chance.
        autoConnectTried = true
        val lastId = prefs.lastServerId.firstOrNull()
        val target = leaves.find { it.id == lastId }
            ?: leaves.find { it.id == suggestedId }
            ?: return
        connectToServer(target.id, null)
    }

    // -- Ping (SPEC §2.3.3) -----------------------------------------------------

    /**
     * One probe per server per 60 s, on select/connect only. Without a
     * cached blob the probe first calls POST /connect for that server
     * (the blob is used only to extract host:port natively; it does not
     * start a connection). A failed probe releases the cache slot and
     * leaves the ping hidden.
     */
    fun measurePing(serverId: String, configOverride: String? = null) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val last = pingAt[serverId]
            if (last != null && now - last < PING_CACHE_MS) return@launch
            pingAt[serverId] = now // Reserve the slot; concurrent calls skip.
            try {
                val config = configOverride
                    ?: repository.connect(serverId)?.takeIf { it.isNotBlank() }
                    ?: run {
                        pingAt.remove(serverId)
                        return@launch
                    }
                val result = bridge.ping(config)
                pingByServer[serverId] = result.ms
                refreshChipText()
            } catch (_: Exception) {
                pingAt.remove(serverId)
            }
        }
    }

    // -- House ad slot (SPEC §2.7.4) ---------------------------------------------

    private suspend fun refreshAdSlot() {
        if (screenshotFrozen) return
        try {
            val slot = repository.fetchAds()["home"]
            if (!screenshotFrozen) {
                _ui.update {
                    it.copy(
                        adSlot = slot?.takeIf {
                            it.enabled == true &&
                                (!it.title.isNullOrBlank() || !it.text.isNullOrBlank() ||
                                    !it.image.isNullOrBlank())
                        },
                    )
                }
            }
        } catch (_: Exception) {
            // Ad slot stays hidden.
        }
    }

    // -- Helpers ---------------------------------------------------------------

    private fun showToast(message: String) {
        _toast.tryEmit(message)
    }

    private fun idString(element: JsonElement?): String? {
        if (element == null || element.isJsonNull) return null
        return if (element.isJsonPrimitive) element.asJsonPrimitive.asString else null
    }

    companion object {
        /** No server to connect to (list loaded, selection empty / blob empty). */
        const val MSG_NO_SERVER = "سروری برای اتصال در دسترس نیست"
        /** The panel could not be reached (kept-cached-list toast + error state). */
        const val MSG_NETWORK = "به سرور متصل نشد؛ اینترنت را بررسی کنید"
        /** A connect tap arrived with no list yet — a refresh is running first. */
        const val MSG_LOADING_SERVERS = "در حال دریافت لیست سرورها…"
        private const val PING_CACHE_MS = 60_000L
        /**
         * How long the fresh list waits for the splash refinement
         * (bug-3 fix): the list is already on screen by then, so a
         * slow splash must never hold anything up.
         */
        private const val REFINE_WAIT_MS = 5_000L
    }
}

class HomeViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(HomeViewModel::class.java)) {
            return HomeViewModel(container) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
