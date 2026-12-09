package com.meta.vpn.ui.splittunnel

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.meta.vpn.di.AppContainer
import com.meta.vpn.tunnel.TunnelBridge
import com.meta.vpn.ui.BaseViewModel
import com.meta.vpn.ui.settings.ToastState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray

/**
 * Split-tunneling ViewModel (SPEC §2.8).
 *
 * - The list comes from the real `TunnelBridge.getInstalledApps()`
 *   (launchable apps, own package excluded by the bridge); search
 *   filters in memory, never re-queries the PackageManager.
 * - The list lives per-device only (local storage + native prefs) — no
 *   panel change, no sync.
 * - Toggle: update the local list immediately + persist + call native
 *   `setSplitBypass`. If the tunnel is up the service reconnects and
 *   the app toasts `در حال اعمال — اتصال دوباره برقرار می‌شود`. If the
 *   bridge call fails, the list stays stored locally and applies at
 *   the next connect (no error toast).
 */
class SplitTunnelViewModel(
    private val container: AppContainer,
) : BaseViewModel() {

    private val prefs = container.preferencesStore
    private val bridge = container.tunnelBridge

    private val _appsState = MutableStateFlow<UiState<List<TunnelBridge.InstalledApp>>>(UiState.Loading)
    val appsState: StateFlow<UiState<List<TunnelBridge.InstalledApp>>> = _appsState.asStateFlow()

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    val toast = ToastState(viewModelScope)

    /**
     * Screenshot-test freeze (visual gate, 2026-12-09): once a test
     * installs an app list via [setScreenshotApps], the PackageManager
     * load stops overwriting it. Test-only.
     */
    private var screenshotFrozen = false

    /** Install a screenshot app list (with a selection) and freeze the real load. */
    @VisibleForTesting
    fun setScreenshotApps(apps: List<TunnelBridge.InstalledApp>, selected: Set<String>) {
        screenshotFrozen = true
        _selected.value = selected
        _appsState.value = UiState.Success(apps)
    }

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            if (screenshotFrozen) return@launch
            _appsState.value = UiState.Loading
            val result: UiState<List<TunnelBridge.InstalledApp>> = try {
                val apps = bridge.getInstalledApps()
                val sel = parsePackageList(prefs.splitBypassJson.first()).toSet()
                if (!screenshotFrozen) _selected.value = sel
                UiState.Success(apps)
            } catch (_: Exception) {
                UiState.Error(Exception("apps_failed"))
            }
            // A freeze that landed mid-load must not overwrite the
            // seeded state with this stale result.
            if (!screenshotFrozen) _appsState.value = result
        }
    }

    fun setQuery(q: String) {
        _query.value = q
    }

    fun toggle(packageName: String, on: Boolean) {
        viewModelScope.launch {
            val updated = if (on) {
                _selected.value + packageName
            } else {
                _selected.value - packageName
            }
            _selected.value = updated
            prefs.setSplitBypassJson(buildPackageJson(updated.toList()))
            try {
                val result = bridge.setSplitBypass(updated.toList())
                if (result.reconnecting) {
                    toast.show("در حال اعمال — اتصال دوباره برقرار می‌شود")
                }
            } catch (_: Exception) {
                // List stays stored locally; applies at the next connect.
            }
        }
    }

    companion object {
        fun parsePackageList(json: String?): List<String> {
            if (json.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(json)
                List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
            } catch (_: Exception) {
                emptyList()
            }
        }

        fun buildPackageJson(packages: List<String>): String {
            val arr = JSONArray()
            for (p in packages) arr.put(p)
            return arr.toString()
        }
    }
}

class SplitTunnelViewModelFactory(
    private val container: AppContainer,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SplitTunnelViewModel::class.java)) {
            return SplitTunnelViewModel(container) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
