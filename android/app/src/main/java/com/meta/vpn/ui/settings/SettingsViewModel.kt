package com.meta.vpn.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.meta.vpn.data.TunnelToggles
import com.meta.vpn.data.api.AuthUser
import com.meta.vpn.di.AppContainer
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.BaseViewModel
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings ViewModel (SPEC §2.5 + §3.5).
 *
 * - Theme / accent are applied through [AppViewModel] (the single
 *   owner of the stored theme state) with the exact SPEC toasts.
 * - Each toggle saves locally immediately, applies to the native
 *   tunnel live (`TunnelBridge.setOptions`, §4.5) and POSTs the patch
 *   to the panel. The toast is honest about which happened: server
 *   confirmed → `تنظیم با موفقیت به‌روزرسانی شد`; otherwise →
 *   `تنظیم ذخیره شد؛ همگام‌سازی با سرور در ورود بعد انجام می‌شود`
 *   and the patch is kept pending, retried on the next launch before
 *   the GET (the repository owns that retry).
 * - Devices come from the real panel profile (counts only — the panel
 *   exposes no per-device list; other devices are counted honestly,
 *   never named).
 */
class SettingsViewModel(
    private val container: AppContainer,
    private val appViewModel: AppViewModel,
) : BaseViewModel() {

    private val prefs = container.preferencesStore
    private val repository = container.repository

    // -- Theme / accent (owned by AppViewModel) --------------------------
    val themeMode: StateFlow<ThemeMode> = appViewModel.themeMode
    val accent: StateFlow<AccentKey> = appViewModel.accent
    val customColor: StateFlow<String> = appViewModel.customColor

    // -- Toggles (DataStore, server defaults off/off/off/on) -------------
    val toggles: StateFlow<TunnelToggles> = combine(
        prefs.adblock, prefs.directIr, prefs.killSwitch, prefs.autoConnect,
    ) { adblock, directIr, killSwitch, autoConnect ->
        TunnelToggles(adblock, directIr, killSwitch, autoConnect)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, TunnelToggles())

    // -- Profile / devices -------------------------------------------------
    private val _profile = MutableStateFlow<AuthUser?>(null)
    val profile: StateFlow<AuthUser?> = _profile.asStateFlow()

    private val _deviceId = MutableStateFlow("")
    val deviceId: StateFlow<String> = _deviceId.asStateFlow()

    val loggedIn: StateFlow<Boolean> = appViewModel.loggedIn

    /** Number of apps selected for split tunneling (Settings row subtitle). */
    val splitBypassCount: StateFlow<Int> = prefs.splitBypassJson
        .map { parsePackageList(it).size }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Unread inbox count for the «پیام‌های روز» badge. */
    val unreadCount: StateFlow<Int> = appViewModel.unreadCount

    val toast = ToastState(viewModelScope)

    private val _logoutEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val logoutEvent = _logoutEvent.asSharedFlow()

    init {
        refresh()
    }

    /** Re-reads the profile from the panel (best effort) + the device id. */
    fun refresh() {
        viewModelScope.launch {
            _profile.value = appViewModel.profile.value ?: runCatching {
                repository.validateSession()
            }.getOrNull()
            _deviceId.value = prefs.getDeviceId()
        }
    }

    // -- Theme / accent ------------------------------------------------------
    fun setTheme(mode: ThemeMode) {
        appViewModel.setThemeMode(mode)
        toast.show(
            when (mode) {
                ThemeMode.SYSTEM -> "تم روی حالت سیستم تنظیم شد"
                ThemeMode.DARK -> "تم تیره فعال شد"
                ThemeMode.LIGHT -> "تم روشن فعال شد"
            },
        )
    }

    /** Preset accent: apply immediately + toast. Custom goes to the picker. */
    fun setAccent(key: AccentKey) {
        if (key == AccentKey.CUSTOM) return
        appViewModel.setAccent(key)
        toast.show("رنگ تم به ${key.persianName} تغییر کرد")
    }

    // -- Toggles ---------------------------------------------------------------
    /**
     * One toggle change: local save + live native apply + panel POST.
     * `autoConnect` is NOT part of `setOptions` (SPEC §4.5) — it is
     * stored with the connect params and read at connect/boot time.
     */
    fun setToggle(key: ToggleKey, value: Boolean) {
        viewModelScope.launch {
            val current = prefs.getToggles()
            val updated = when (key) {
                ToggleKey.ADBLOCK -> current.copy(adblock = value)
                ToggleKey.DIRECT_IR -> current.copy(directIr = value)
                ToggleKey.KILL_SWITCH -> current.copy(killSwitch = value)
                ToggleKey.AUTO_CONNECT -> current.copy(autoConnect = value)
            }
            prefs.setToggles(updated)
            container.tunnelBridge.setOptions(
                updated.adblock, updated.directIr, updated.killSwitch,
            )
            try {
                repository.pushSettings(mapOf(key.panelKey to value))
                // Drop ONLY the key that just synced — clearing the whole
                // pending patch here used to silently discard other
                // unsynced toggle changes queued in the meantime.
                prefs.setSettingsPending(
                    removePendingKey(prefs.settingsPending.first(), key.panelKey),
                )
                toast.show("تنظیم با موفقیت به‌روزرسانی شد")
            } catch (_: Exception) {
                val pending = mergePendingPatch(
                    prefs.settingsPending.first(),
                    mapOf(key.panelKey to value),
                )
                prefs.setSettingsPending(pending)
                toast.show("تنظیم ذخیره شد؛ همگام‌سازی با سرور در ورود بعد انجام می‌شود")
            }
        }
    }

    // -- Logout ------------------------------------------------------------------
    /** Real logout (SPEC §2.6): POST /auth/logout (best effort) → clear
     *  token + identity + FCM registration → Login, toast
     *  `از حساب خارج شدید`. */
    fun logout() {
        viewModelScope.launch {
            repository.logout()
            prefs.setFcmToken(null)
            appViewModel.logout()
            toast.show("از حساب خارج شدید")
            _logoutEvent.emit(Unit)
        }
    }

    /** The four toggles, with their panel keys (§2.5). */
    enum class ToggleKey(val panelKey: String) {
        ADBLOCK("adblock"),
        DIRECT_IR("direct_ir"),
        KILL_SWITCH("kill_switch"),
        AUTO_CONNECT("auto_connect"),
    }

    companion object {
        /** Parses the stored split-bypass JSON array (package names). */
        fun parsePackageList(json: String?): List<String> {
            if (json.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(json)
                List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
            } catch (_: Exception) {
                emptyList()
            }
        }

        /** Merges one patch into the stored pending-settings JSON object. */
        fun mergePendingPatch(existingJson: String?, patch: Map<String, Boolean>): String {
            val obj = try {
                JSONObject(existingJson ?: "{}")
            } catch (_: Exception) {
                JSONObject()
            }
            for ((k, v) in patch) obj.put(k, v)
            return obj.toString()
        }

        /**
         * Removes one key from the stored pending-settings JSON object.
         * Returns null when nothing is left pending, so the store is
         * cleared instead of holding an empty `{}`.
         */
        fun removePendingKey(existingJson: String?, key: String): String? {
            val obj = try {
                JSONObject(existingJson ?: "{}")
            } catch (_: Exception) {
                return null
            }
            obj.remove(key)
            return if (obj.length() == 0) null else obj.toString()
        }
    }
}

class SettingsViewModelFactory(
    private val container: AppContainer,
    private val appViewModel: AppViewModel,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SettingsViewModel::class.java)) {
            return SettingsViewModel(container, appViewModel) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
