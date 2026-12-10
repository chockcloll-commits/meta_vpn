package com.meta.vpn.ui.servers

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonElement
import com.meta.vpn.MetaVpnService
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.data.PreferencesStore
import com.meta.vpn.data.ServerCountry
import com.meta.vpn.data.ServerLeaf
import com.meta.vpn.data.ServerList
import com.meta.vpn.data.api.AdSlot
import com.meta.vpn.di.AppContainer
import com.meta.vpn.tunnel.TunnelBridge
import com.meta.vpn.ui.BaseViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Minimal contract the Servers screen needs from Home: the ONE
 * connect path ([HomeViewModel.connectToServer]). An interface (not
 * the concrete HomeViewModel) so unit tests can pass a fake delegate
 * without booting Home's network-driven init.
 *
 * The callback carries a [ConnectAttemptResult], not just a blob: a
 * failed attempt must say WHY it failed. In particular
 * `errorCode == "subscription_expired"` (panel 403, or an empty
 * config for an expired account) tells the smart auto-connect to
 * stop trying other servers — the account is expired, not the
 * server — and show the reseller message instead.
 */
data class ConnectAttemptResult(
    /** The `/connect` config blob on success, null on failure. */
    val blob: String?,
    /** Panel error code on failure (e.g. `subscription_expired`). */
    val errorCode: String? = null,
    /**
     * The honest one-line failure message for the user (already
     * mapped from the error code / panel message). The caller shows
     * it once, after all failover attempts are spent — intermediate
     * attempts stay silent.
     */
    val displayMessage: String? = null,
)

fun interface ServerConnectDelegate {
    fun connectToServer(serverId: String, onConnectResult: ((ConnectAttemptResult?) -> Unit)?)
}

/**
 * Servers screen state. One immutable snapshot; ping updates replace
 * only the [pings] map, and keyed LazyColumn items with unchanged
 * params skip recomposition, so a ping never rebuilds the whole list
 * (SPEC §2.4.2 / §6).
 */
data class ServersUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    /** Initial load failed and there is no stale list to show. */
    val loadError: Boolean = false,
    val countries: List<ServerCountry> = emptyList(),
    val leaves: List<ServerLeaf> = emptyList(),
    /** The panel's suggested server id (splash > flag > first real). */
    val suggestedId: String? = null,
    val selectedServerId: String? = null,
    val starredIds: Set<String> = emptySet(),
    val expandedIds: Set<String> = emptySet(),
    val search: String = "",
    val region: ServerRegion = ServerRegion.ALL,
    /** Measured ping per server id (ms) — real ICMP echo timing only. */
    val pings: Map<String, Long> = emptyMap(),
    /** Ping-all run in flight (header button): progress `done/total`. */
    val pingAllRunning: Boolean = false,
    val pingAllDone: Int = 0,
    val pingAllTotal: Int = 0,
    /** Smart auto-connect run in flight (null when idle). */
    val smartConnect: SmartConnectUiState? = null,
    /** True while the tunnel reports connected (bridge status flow). */
    val isConnected: Boolean = false,
    /** Server id a connect is currently in flight for (taps ignored). */
    val connectingServerId: String? = null,
    /** The `servers` house-ad slot, or null when empty/disabled. */
    val adSlot: AdSlot? = null,
) {
    /** The suggested leaf (exactly one, from the panel). */
    val suggestedLeaf: ServerLeaf? get() = leaves.find { it.id == suggestedId }
    /**
     * Pinned leaves matching the current filters, starred first.
     *
     * Item 6 (2026-12-10): starring used to flip only the icon —
     * `pinned` on ServerLeaf means the SUGGESTED server, and nothing
     * reordered the list by `starredIds`. Starred servers now pin to
     * the top of this section (stable list order within starred),
     * then the suggested server. A starred leaf still appears in its
     * country group too, like the suggested one does. The filter
     * still applies: a starred leaf that does not match the search /
     * region stays hidden.
     */
    val pinnedLeaves: List<ServerLeaf>
        get() {
            val matching = leaves.filter {
                (it.pinned || it.id in starredIds) && matchesServerFilters(
                    it,
                    countries.find { c -> c.id == it.countryId },
                    search,
                    region,
                    starredIds,
                )
            }
            // Stable sort: starred first (0), suggested after (1).
            return matching.sortedBy { if (it.id in starredIds) 0 else 1 }
        }
}

/** Smart auto-connect progress (shown on the auto-connect card). */
enum class SmartConnectPhase {
    /** Measuring the batch's pings before trying any server. */
    MEASURING,
    /** Dialling this server (bounded by the bridge's connect timeout). */
    CONNECTING,
    /** Connected — verifying REAL traffic flows through the tunnel. */
    VERIFYING,
}

data class SmartConnectUiState(
    val phase: SmartConnectPhase,
    val currentServerName: String = "",
    /** Servers already tried in this batch (0-based; the card shows +1). */
    val testedInBatch: Int = 0,
    val batchSize: Int = SMART_BATCH_SIZE,
    val batchIndex: Int = 0,
)

sealed interface ServersEvent {
    data class Toast(val message: String) : ServersEvent
    /** A server tap asked for an immediate connect — show Home. */
    data object NavigateHome : ServersEvent
}

/**
 * Servers ViewModel (SPEC §2.4).
 *
 * Load (bug-3 fix, 2026-12-09): CACHE FIRST, then a parallel
 * background refresh. The last-known-good list (DataStore) renders
 * INSTANTLY on open — the user never waits on the wire for a list
 * they already had — while GET /servers (+ splash + ads, in
 * parallel, never serialized) refreshes behind a thin progress bar.
 * The servers fetch is bounded (repository timeout); a failed
 * refresh keeps the cached list + a toast, and only a failure with
 * NO cache shows the error state with retry.
 *
 * Connect (row tap / featured «اتصال» / auto-connect card): delegated
 * to the ONE connect path, [ServerConnectDelegate.connectToServer] on
 * the shared Home instance (select silently, go Home, disconnect first
 * when connected, then POST /connect → bridge.connect). The
 * `/connect` blob it reports back is reused for the ping probe — no
 * second /connect call. Ping is measured on select/connect only
 * (SPEC §2.3.3): one probe per server per 60 s; a failed probe leaves
 * the ping hidden, never a made-up number.
 *
 * Starred is local-only (not synced to the panel) and survives a list
 * refresh.
 */
class ServersViewModel(
    private val repository: MetaRepository,
    private val bridge: TunnelBridge,
    private val prefs: PreferencesStore,
    private val homeViewModel: ServerConnectDelegate,
) : BaseViewModel() {

    private val _state = MutableStateFlow(ServersUiState())
    val state: StateFlow<ServersUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<ServersEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<ServersEvent> = _events.asSharedFlow()

    /** server id → timestamp of the last ping probe (60 s cache). */
    private val pingAt = mutableMapOf<String, Long>()
    private val pingInFlight = mutableSetOf<String>()

    /** Ping-all run; a second tap while it runs does nothing. */
    private var pingAllJob: Job? = null
    /** Smart auto-connect run (cancelled by the power/disconnect path). */
    private var smartJob: Job? = null
    /** Watches the bridge for a user disconnect during a smart run. */
    private var smartWatcherJob: Job? = null
    /** True while the flow itself is tearing the tunnel down (total failure). */
    private var flowDisconnecting = false

    /**
     * Screenshot-test freeze (visual gate, 2026-12-09): once a test
     * installs a state via [setScreenshotState], the network-driven
     * load and the bridge-status collector stop overwriting it.
     * Test-only — production never sets it.
     */
    private var screenshotFrozen = false

    /** Install a screenshot state (populated list / empty / error) and freeze network updates. */
    @VisibleForTesting
    fun setScreenshotState(state: ServersUiState) {
        screenshotFrozen = true
        _state.value = state
    }

    init {
        viewModelScope.launch {
            bridge.status.collect { status ->
                if (screenshotFrozen) return@collect
                _state.update {
                    if (it.isConnected == status.isConnected) it
                    else it.copy(isConnected = status.isConnected)
                }
            }
        }
        load(initial = true)
    }

    // -- loading ------------------------------------------------------------

    /** The in-flight load; a new load (retry / pull-to-refresh) cancels the old one. */
    private var loadJob: Job? = null

    fun retryLoad() = load(initial = true)

    /** User-initiated refresh: refresh button + pull-to-refresh. */
    fun refresh() = load(initial = false, userInitiated = true)

    /**
     * Cache-first load (bug-3 fix, 2026-12-09).
     *
     * 1. The last-known-good list renders INSTANTLY from DataStore —
     *    no network, no spinner — with a refresh indicator while the
     *    background refresh runs. Only when there is NO cache does
     *    the screen show the full loading spinner, and that wait is
     *    bounded by the repository's servers-fetch timeout.
     * 2. The refresh fetches servers + splash + ads IN PARALLEL
     *    (never serialized): the fresh list applies the moment the
     *    servers fetch lands; the splash id only refines the
     *    suggested server afterwards (short bound, best effort —
     *    the /servers flag / first-real fallback already picked one),
     *    and the ad slot likewise. A failed refresh keeps the cached
     *    list + an honest toast; only a failure with no cache at all
     *    shows the error state with retry.
     */
    private fun load(initial: Boolean, userInitiated: Boolean = false) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (screenshotFrozen) return@launch
            val cached = runCatching { repository.cachedServers().first() }.getOrNull()
            if (cached != null && cached.leaves.isNotEmpty()) {
                // Screenshot freeze (visual gate, same pattern as
                // HomeViewModel.loadServers): an in-flight init load
                // that started before setScreenshotState ran must not
                // overwrite the installed capture state on resume.
                if (!screenshotFrozen) {
                    applyList(cached)
                    _state.update { it.copy(isLoading = false, isRefreshing = true, loadError = false) }
                    _state.value.selectedServerId?.let { measurePing(it) }
                }
            } else if (initial) {
                if (!screenshotFrozen) {
                    _state.update { it.copy(isLoading = true, loadError = false) }
                }
            } else {
                if (!screenshotFrozen) {
                    _state.update { it.copy(isRefreshing = true) }
                }
            }
            try {
                coroutineScope {
                    val servers = async { repository.refreshServers() }
                    val splash = async { runCatching { repository.fetchSplash() }.getOrNull() }
                    val ads = async { runCatching { repository.fetchAds()["servers"] }.getOrNull() }
                    val list = servers.await()
                    if (!screenshotFrozen) {
                        applyList(list)
                        _state.update {
                            it.copy(isLoading = false, isRefreshing = true, loadError = false)
                        }
                    }
                    // Splash refinement (best effort, short bound).
                    val splashId = withTimeoutOrNull(REFINE_WAIT_MS) {
                        splash.await()?.suggestedServerId?.let(::splashIdString)
                    }
                    if (splashId != null && !screenshotFrozen) {
                        val current = _state.value
                        val refined = repository.withSuggestedServer(
                            ServerList(current.countries, current.leaves, current.suggestedId),
                            splashId,
                        )
                        if (refined.suggestedId != current.suggestedId) {
                            _state.update {
                                it.copy(
                                    leaves = refined.leaves,
                                    suggestedId = refined.suggestedId,
                                )
                            }
                        }
                    }
                    // Ad-slot refinement (best effort, short bound).
                    val ad = withTimeoutOrNull(REFINE_WAIT_MS) { ads.await() }
                        ?.takeIf { slot ->
                            slot.enabled == true &&
                                (!slot.title.isNullOrBlank() || !slot.text.isNullOrBlank() ||
                                    !slot.image.isNullOrBlank() || !slot.link.isNullOrBlank())
                        }
                    if (!screenshotFrozen) {
                        _state.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                loadError = false,
                                adSlot = ad,
                            )
                        }
                        if (userInitiated) emitToast(MSG_LIST_REFRESHED)
                        // Measure the selected server's real ping (select path).
                        _state.value.selectedServerId?.let { measurePing(it) }
                    }
                }
            } catch (e: CancellationException) {
                // A superseding load cancelled this one — never swallow it.
                throw e
            } catch (_: Exception) {
                if (!screenshotFrozen) {
                    val hadData = _state.value.leaves.isNotEmpty()
                    _state.update {
                        it.copy(isLoading = false, isRefreshing = false, loadError = !hadData)
                    }
                    // With stale data, keep showing it + the honest toast
                    // (same pattern as the Messages screen). With no data
                    // the error state below carries the same message, so no
                    // toast is needed there.
                    if (hadData) emitToast(MSG_NETWORK)
                }
            }
        }
    }

    /**
     * Applies a fetched/cached list to the state. Selected server =
     * last server when still listed, else the suggested server.
     * First country expanded by default.
     *
     * The selection is decided INSIDE the atomic update, from the
     * state at update time — never from a snapshot taken before the
     * suspending lastServer read. A refresh landing mid-run (its
     * DataStore read resumes on a real thread while the UI races
     * ahead on virtual time) used to clobber the live selection
     * with the stale snapshot — e.g. a smart auto-connect that
     * verified 606 ended selected on 604 (2026-12-10).
     */
    private suspend fun applyList(list: ServerList) {
        val knownIds = list.countries.map { it.id }.toSet()
        val lastServer = runCatching { prefs.lastServerId.first() }.getOrNull()
        _state.update { prev ->
            var expanded = prev.expandedIds.intersect(knownIds)
            if (expanded.isEmpty() && list.countries.isNotEmpty()) {
                expanded = setOf(list.countries.first().id)
            }
            val selected = when {
                prev.selectedServerId != null &&
                    list.leaves.any { it.id == prev.selectedServerId } -> prev.selectedServerId
                lastServer != null &&
                    list.leaves.any { it.id == lastServer } -> lastServer
                else -> list.suggestedId
            }
            prev.copy(
                countries = list.countries,
                leaves = list.leaves,
                suggestedId = list.suggestedId,
                selectedServerId = selected,
                expandedIds = expanded,
            )
        }
    }

    private fun splashIdString(el: JsonElement?): String? {
        if (el == null || el.isJsonNull || !el.isJsonPrimitive) return null
        val p = el.asJsonPrimitive
        return if (p.isString) p.asString.takeIf { it.isNotBlank() } else p.toString()
    }

    // -- filters / expansion / star ------------------------------------------

    fun setSearch(query: String) {
        _state.update { it.copy(search = query) }
    }

    fun setRegion(region: ServerRegion) {
        _state.update { it.copy(region = region) }
    }

    fun toggleCountry(countryId: String) {
        _state.update {
            it.copy(
                expandedIds = if (countryId in it.expandedIds) {
                    it.expandedIds - countryId
                } else {
                    it.expandedIds + countryId
                },
            )
        }
    }

    /** Star toggles are local-only; they never call the panel. */
    fun toggleStar(serverId: String) {
        _state.update {
            it.copy(
                starredIds = if (serverId in it.starredIds) {
                    it.starredIds - serverId
                } else {
                    it.starredIds + serverId
                },
            )
        }
    }

    // -- connect ---------------------------------------------------------------

    /** Auto-connect card: instant-connect to the suggested server. */
    fun connectSuggested() {
        val id = _state.value.suggestedId ?: _state.value.leaves.firstOrNull()?.id
        if (id == null) {
            emitToast(MSG_NO_SERVER)
            return
        }
        connectToServer(id)
    }

    /**
     * Tap a server → connect immediately and go Home (owner order,
     * SPEC §2.4.3). There is no select-only tap. Selecting is silent:
     * no «سرور … انتخاب شد» toast on this path.
     *
     * Delegates to the shared [HomeViewModel.connectToServer] — the
     * ONE connect path. The `/connect` blob it reports back is reused
     * for this server's ping probe (no second /connect call); the
     * in-flight flag clears on any outcome (success or failure) so a
     * failed tap never leaves the list unresponsive.
     */
    fun connectToServer(id: String) {
        val snapshot = _state.value
        if (snapshot.leaves.isEmpty()) {
            emitToast(MSG_NO_SERVER)
            return
        }
        if (snapshot.leaves.none { it.id == id }) return
        if (snapshot.connectingServerId != null) return
        viewModelScope.launch {
            _state.update { it.copy(selectedServerId = id, connectingServerId = id) }
            _events.emit(ServersEvent.NavigateHome)
            homeViewModel.connectToServer(id) { result ->
                if (result?.blob != null) measurePing(id, result.blob)
                _state.update { it.copy(connectingServerId = null) }
            }
        }
    }

    // -- ping ------------------------------------------------------------------

    /**
     * Real latency for one server (SPEC §2.3.3). One probe per server
     * per 60 s; concurrent calls skip. With no config override the blob
     * is fetched first (used only to extract host:port natively — it
     * does not start a connection). A failed probe releases the cache
     * slot and leaves the ping hidden.
     */
    fun measurePing(serverId: String, configOverride: String? = null) {
        viewModelScope.launch { measurePingOnce(serverId, configOverride) }
    }

    /**
     * Suspending form of [measurePing] (shared by ping-all and the
     * smart-connect batch measurement): returns the measured ms, a
     * fresh cached value, or null when the probe failed. Same 60 s
     * cache — a fresh entry is returned without probing, so a
     * ping-all run never re-measures servers probed moments ago.
     */
    private suspend fun measurePingOnce(serverId: String, configOverride: String? = null): Long? {
        val now = System.currentTimeMillis()
        val last = pingAt[serverId]
        val cached = _state.value.pings[serverId]
        if (last != null && now - last < PING_CACHE_MS && cached != null) return cached
        if (!pingInFlight.add(serverId)) return cached
        pingAt[serverId] = now
        try {
            val config = configOverride ?: repository.connect(serverId)
            if (config.isNullOrEmpty()) {
                pingAt.remove(serverId)
                return null
            }
            val result = bridge.ping(config)
            _state.update { it.copy(pings = it.pings + (serverId to result.ms)) }
            return result.ms
        } catch (_: Exception) {
            pingAt.remove(serverId)
            return null
        } finally {
            pingInFlight.remove(serverId)
        }
    }

    // -- ping-all (header button) ------------------------------------------

    /**
     * Measure REAL ICMP ping for EVERY server in the list, max 5
     * probes in flight. Fresh (60 s) entries are skipped, stale ones
     * re-measured; results land in [ServersUiState.pings] so each row
     * shows its ping. The button is disabled while a run is in
     * flight and a second tap does nothing — overlapping runs are
     * impossible by construction ([pingAllJob] guard + state flag).
     */
    fun pingAll() {
        val ids = _state.value.leaves.map { it.id }
        if (ids.isEmpty()) {
            emitToast(MSG_NO_SERVER)
            return
        }
        if (pingAllJob?.isActive == true || _state.value.pingAllRunning) return
        pingAllJob = viewModelScope.launch {
            _state.update {
                it.copy(pingAllRunning = true, pingAllDone = 0, pingAllTotal = ids.size)
            }
            try {
                val semaphore = Semaphore(PING_ALL_MAX_IN_FLIGHT)
                coroutineScope {
                    ids.map { id ->
                        async {
                            semaphore.withPermit { measurePingOnce(id) }
                            _state.update { it.copy(pingAllDone = it.pingAllDone + 1) }
                        }
                    }.awaitAll()
                }
            } finally {
                _state.update { it.copy(pingAllRunning = false) }
            }
        }
    }

    // -- smart auto-connect (auto-connect card) ------------------------------

    /**
     * Smart auto-connect — replaces the old «connect to the suggested
     * server» behaviour of the card ([connectSuggested] stays for
     * other callers). Batches of 5, lowest ping first within a batch
     * (pings measured first, cache reused), first server with a REAL
     * verified connection wins; otherwise the next batch is tried.
     * Bounded per attempt: connect 35 s + verification 10 s
     * ([TunnelBridge.VERIFY_TRAFFIC_WINDOW_MS]). On total failure the
     * tunnel is left DOWN and an honest toast is shown — never a fake
     * success. Cancellable: the power/disconnect path (bridge status
     * dropping while the flow is live) cancels the whole run via the
     * watcher below, and tapping the running card calls
     * [cancelSmartConnect].
     */
    fun smartConnect() {
        if (smartJob?.isActive == true) return
        val leaves = _state.value.leaves
        if (leaves.isEmpty()) {
            emitToast(MSG_NO_SERVER)
            return
        }
        smartJob = viewModelScope.launch {
            smartWatcherJob?.cancel()
            smartWatcherJob = launch { watchForUserDisconnect() }
            try {
                runSmartConnect(leaves)
            } catch (e: CancellationException) {
                // Cancelled (user power/disconnect, or a superseding
                // run): leave the app disconnected, no toast — the
                // user asked to stop, and the cancelling side already
                // owns the UI state. Never swallow the cancellation.
                flowDisconnecting = true
                runCatching { bridge.disconnect() }
                flowDisconnecting = false
                throw e
            } finally {
                smartWatcherJob?.cancel()
                smartWatcherJob = null
                _state.update { it.copy(smartConnect = null, connectingServerId = null) }
            }
        }
    }

    /** Stop a smart auto-connect run and leave the app disconnected. */
    fun cancelSmartConnect() {
        smartJob?.cancel()
        smartJob = null
        viewModelScope.launch {
            flowDisconnecting = true
            runCatching { bridge.disconnect() }
            flowDisconnecting = false
        }
    }

    /**
     * Watches the bridge while a smart run is live: if the tunnel was
     * up/connecting and drops WITHOUT the flow asking for it, the user
     * hit power/disconnect (the existing disconnect-while-connecting
     * behaviour) — the whole flow stops and the app stays
     * disconnected. The flow's own teardown sets [flowDisconnecting]
     * first, so it never trips this.
     */
    private suspend fun watchForUserDisconnect() {
        var sawLive = false
        bridge.status.collect { status ->
            if (status.isConnected || status.isConnecting) {
                sawLive = true
            } else if (sawLive &&
                status.state == MetaVpnService.STATE_DISCONNECTED &&
                !flowDisconnecting
            ) {
                smartJob?.cancel()
            }
        }
    }

    private suspend fun runSmartConnect(leaves: List<ServerLeaf>) {
        val batches = smartConnectBatches(leaves)
        val countriesById = _state.value.countries.associateBy { it.id }
        for ((batchIndex, batch) in batches.withIndex()) {
            // 1. Measure the batch first (cache reused, max 5 in flight).
            _state.update {
                it.copy(
                    smartConnect = SmartConnectUiState(
                        phase = SmartConnectPhase.MEASURING,
                        batchIndex = batchIndex,
                        batchSize = batch.size,
                    ),
                )
            }
            val semaphore = Semaphore(PING_ALL_MAX_IN_FLIGHT)
            coroutineScope {
                batch.map { leaf ->
                    async { semaphore.withPermit { measurePingOnce(leaf.id) } }
                }.awaitAll()
            }
            // 2. Try in ping order; the first REAL connection wins.
            val ordered = orderBatchByPing(batch, _state.value.pings)
            for ((index, leaf) in ordered.withIndex()) {
                val country = countriesById[leaf.countryId]?.name.orEmpty()
                val displayName = if (country.isBlank()) leaf.city else "$country – ${leaf.city}"
                _state.update {
                    it.copy(
                        smartConnect = SmartConnectUiState(
                            phase = SmartConnectPhase.CONNECTING,
                            currentServerName = displayName,
                            testedInBatch = index,
                            batchIndex = batchIndex,
                            batchSize = batch.size,
                        ),
                        selectedServerId = leaf.id,
                        connectingServerId = leaf.id,
                    )
                }
                val attempt = connectAttempt(leaf.id)
                if (attempt?.errorCode == ERROR_SUBSCRIPTION_EXPIRED) {
                    // Expired account, not a bad server: trying the
                    // other servers is pointless — stop the whole run
                    // and show the reseller message (same wording as
                    // the row-tap path), staying disconnected.
                    flowDisconnecting = true
                    runCatching { bridge.disconnect() }
                    flowDisconnecting = false
                    emitToast(MSG_SUBSCRIPTION_EXPIRED)
                    return
                }
                val blob = attempt?.blob
                if (blob == null) continue
                _state.update {
                    it.copy(smartConnect = it.smartConnect?.copy(phase = SmartConnectPhase.VERIFYING))
                }
                if (bridge.verifyTunnelTraffic()) {
                    // Real traffic flowed through this server — stay
                    // connected to it and go Home, like a row tap.
                    _state.update { it.copy(connectingServerId = null) }
                    _events.emit(ServersEvent.NavigateHome)
                    return
                }
                // Up-but-dead: the next connect switches straight over
                // (the service tears the dead session down itself).
            }
        }
        // Nothing in any batch carried real traffic: leave the tunnel
        // DOWN and say so honestly — never a fake success.
        flowDisconnecting = true
        runCatching { bridge.disconnect() }
        flowDisconnecting = false
        emitToast(MSG_SMART_CONNECT_FAILED)
    }

    /**
     * One connect attempt through the ONE connect path (the shared
     * Home delegate). The callback form is wrapped in a deferred with
     * a 35 s bound (the bridge's own connect timeout is 30 s); a
     * user disconnect mid-attempt never invokes the callback, so the
     * watcher + job cancellation — not this timeout — is what stops
     * the wait promptly.
     */
    private suspend fun connectAttempt(serverId: String): ConnectAttemptResult? {
        val deferred = CompletableDeferred<ConnectAttemptResult?>()
        homeViewModel.connectToServer(serverId) { result ->
            deferred.complete(result)
        }
        return withTimeoutOrNull(CONNECT_ATTEMPT_TIMEOUT_MS) { deferred.await() }
    }

    private fun emitToast(message: String) {
        viewModelScope.launch { _events.emit(ServersEvent.Toast(message)) }
    }

    companion object {
        const val MSG_NO_SERVER = "سروری برای اتصال در دسترس نیست"
        const val MSG_NETWORK = "به سرور متصل نشد؛ اینترنت را بررسی کنید"
        const val MSG_LIST_REFRESHED = "لیست سرورها به‌روز شد"
        /** Smart auto-connect tried every server and none carried real traffic. */
        const val MSG_SMART_CONNECT_FAILED = "هیچ سروری اتصال پایدار نداد؛ دوباره تلاش کنید"
        /** Subscription expired (panel 403 `subscription_expired` or an empty config). */
        const val MSG_SUBSCRIPTION_EXPIRED =
            "اشتراک شما به پایان رسیده است. برای تمدید، با فروشندهٔ خود تماس بگیرید"
        /** Panel error code for an expired subscription (see [MSG_SUBSCRIPTION_EXPIRED]). */
        const val ERROR_SUBSCRIPTION_EXPIRED = "subscription_expired"
        /** Max concurrent ping probes (ping-all + batch measurement). */
        const val PING_ALL_MAX_IN_FLIGHT = 5
        /** Per-server connect bound (bridge connect timeout is 30 s). */
        const val CONNECT_ATTEMPT_TIMEOUT_MS = 35_000L
        private const val PING_CACHE_MS = 60_000L
        /**
         * How long the fresh list waits for the splash / ad
         * refinements (bug-3 fix): the list is already on screen by
         * then, so a slow splash/ads must never hold the refresh
         * indicator — 5 s is plenty for a (usually cached) splash.
         */
        private const val REFINE_WAIT_MS = 5_000L
    }
}

class ServersViewModelFactory(
    private val container: AppContainer,
    private val homeViewModel: ServerConnectDelegate,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ServersViewModel::class.java)) {
            return ServersViewModel(
                container.repository,
                container.tunnelBridge,
                container.preferencesStore,
                homeViewModel,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
