package com.meta.vpn.ui.servers

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonElement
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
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
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Minimal contract the Servers screen needs from Home: the ONE
 * connect path ([HomeViewModel.connectToServer]). An interface (not
 * the concrete HomeViewModel) so unit tests can pass a fake delegate
 * without booting Home's network-driven init.
 */
fun interface ServerConnectDelegate {
    fun connectToServer(serverId: String, onConnectResult: ((String?) -> Unit)?)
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
     */
    private suspend fun applyList(list: ServerList) {
        val prev = _state.value
        val knownIds = list.countries.map { it.id }.toSet()
        var expanded = prev.expandedIds.intersect(knownIds)
        if (expanded.isEmpty() && list.countries.isNotEmpty()) {
            expanded = setOf(list.countries.first().id)
        }
        val lastServer = runCatching { prefs.lastServerId.first() }.getOrNull()
        val selected = when {
            prev.selectedServerId != null &&
                list.leaves.any { it.id == prev.selectedServerId } -> prev.selectedServerId
            lastServer != null &&
                list.leaves.any { it.id == lastServer } -> lastServer
            else -> list.suggestedId
        }
        _state.update {
            it.copy(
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
            homeViewModel.connectToServer(id) { blob ->
                if (blob != null) measurePing(id, blob)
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
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val last = pingAt[serverId]
            if (last != null && now - last < PING_CACHE_MS) return@launch
            if (!pingInFlight.add(serverId)) return@launch
            pingAt[serverId] = now
            try {
                val config = configOverride ?: repository.connect(serverId)
                if (config.isNullOrEmpty()) {
                    pingAt.remove(serverId)
                    return@launch
                }
                val result = bridge.ping(config)
                _state.update { it.copy(pings = it.pings + (serverId to result.ms)) }
            } catch (_: Exception) {
                pingAt.remove(serverId)
            } finally {
                pingInFlight.remove(serverId)
            }
        }
    }

    private fun emitToast(message: String) {
        viewModelScope.launch { _events.emit(ServersEvent.Toast(message)) }
    }

    companion object {
        const val MSG_NO_SERVER = "سروری برای اتصال در دسترس نیست"
        const val MSG_NETWORK = "به سرور متصل نشد؛ اینترنت را بررسی کنید"
        const val MSG_LIST_REFRESHED = "لیست سرورها به‌روز شد"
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
