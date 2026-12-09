package com.meta.vpn.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonElement
import com.meta.vpn.BuildConfig
import com.meta.vpn.data.api.AuthUser
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.data.TunnelToggles
import com.meta.vpn.data.api.SplashSetting
import com.meta.vpn.di.AppContainer
import com.meta.vpn.push.FcmManager
import com.meta.vpn.ui.theme.AccentKey
import com.meta.vpn.ui.theme.ThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * App-level ViewModel: startup, session restore, theme/accent state,
 * splash policy (forced update / maintenance) and FCM event reactions.
 * Screen builders get their own ViewModels; this one only owns what
 * every screen needs.
 *
 * Startup order (mirrors the web init in www/app.js):
 *  1. Restore the stored JWT and validate it via GET /auth/user.
 *     A 401 clears the token (the user lands on login).
 *  2. Fetch GET /api/v2/splash (public) — update policy + maintenance
 *     + suggested_server_id. Cached 60 s, like the web client.
 *  3. If logged in: GET /api/v2/settings wins over local storage
 *     (server is the source of truth) and the FCM token is registered.
 *  4. The splash route stays up at least ~1.2 s so the brand paints.
 *
 * Routing after startup (decided by the splash route):
 *  maintenance → tour (first run) → login → forced update → home.
 *  Forced update is checked AFTER auth, before the main UI — never
 *  before login; maintenance is checked on launch AND after auth.
 */
class AppViewModel(private val container: AppContainer) : BaseViewModel() {

    private val prefs = container.preferencesStore
    private val repository: MetaRepository = container.repository

    // -- Theme / accent (driven by DataStore, like the web localStorage) --
    val themeMode: StateFlow<ThemeMode> = prefs.theme
        .map { ThemeMode.fromStored(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.SYSTEM)

    val accent: StateFlow<AccentKey> = prefs.accent
        .map { AccentKey.fromStored(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AccentKey.MINT)

    val customColor: StateFlow<String> = prefs.customColor
        .stateIn(viewModelScope, SharingStarted.Eagerly, "#2dbe8c")

    // -- Session ------------------------------------------------------------
    private val _profile = MutableStateFlow<AuthUser?>(null)
    val profile: StateFlow<AuthUser?> = _profile.asStateFlow()

    private val _loggedIn = MutableStateFlow(false)
    val loggedIn: StateFlow<Boolean> = _loggedIn.asStateFlow()

    // -- Splash policy --------------------------------------------------------
    private val _splash = MutableStateFlow<SplashSetting?>(null)
    val splash: StateFlow<SplashSetting?> = _splash.asStateFlow()

    private var lastSplashAt = 0L

    /** min_version_code (fallback force_update_version_code) above this build blocks the app. */
    val forceUpdateRequired: StateFlow<Boolean> = _splash
        .map { setting ->
            val min = MetaRepository.versionCodeOf(
                setting?.minVersionCode ?: setting?.forceUpdateVersionCode,
            )
            min > BuildConfig.VERSION_CODE
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val maintenanceActive: StateFlow<Boolean> = _splash
        .map { it?.maintenanceMode.asLenientBoolean() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    // -- Startup / tour / inbox ----------------------------------------------
    private val _startupDone = MutableStateFlow(false)
    val startupDone: StateFlow<Boolean> = _startupDone.asStateFlow()

    val tourDone: StateFlow<Boolean> = prefs.tourDone
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _unreadCount = MutableStateFlow(0)
    val unreadCount: StateFlow<Int> = _unreadCount.asStateFlow()

    init {
        viewModelScope.launch { startup() }
        viewModelScope.launch { collectFcmEvents() }
    }

    private suspend fun startup() {
        val startedAt = System.currentTimeMillis()
        // 1. Restore session.
        val storedToken = prefs.getToken()
        if (storedToken != null) {
            container.apiClient.token = storedToken
            val user = repository.validateSession()
            _profile.value = user
            _loggedIn.value = user != null
        }
        // 2. Splash policy (public; best effort — a failed fetch must
        // not brick the launch, the app just runs without the policy).
        refreshSplash(force = true)
        // 3. Logged-in follow-ups.
        if (_loggedIn.value) {
            try {
                repository.fetchSettings()
            } catch (_: Exception) {
                // Toggles stay at their locally stored values.
            }
            container.fcmManager.registerTokenIfNeeded()
            refreshNotifications()
        }
        // 4. Minimum splash paint time.
        val elapsed = System.currentTimeMillis() - startedAt
        if (elapsed < MIN_SPLASH_MS) delay(MIN_SPLASH_MS - elapsed)
        _startupDone.value = true
    }

    /** One splash fetch per minute unless forced (same cache as the web client). */
    suspend fun refreshSplash(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && _splash.value != null && now - lastSplashAt < SPLASH_CACHE_MS) return
        try {
            _splash.value = repository.fetchSplash()
            lastSplashAt = now
        } catch (_: Exception) {
            // Keep the previous setting (or null); the app still works.
        }
    }

    suspend fun refreshNotifications() {
        if (!_loggedIn.value) return
        try {
            val result = repository.fetchNotifications()
            _unreadCount.value = result.unreadCount ?: result.items.count { it.read != true }
        } catch (_: Exception) {
            // Inbox badge stays as-is; the Messages screen retries.
        }
    }

    private suspend fun collectFcmEvents() {
        container.fcmManager.events.collect { event ->
            when (event) {
                is FcmManager.FcmEvent.MessageReceived,
                is FcmManager.FcmEvent.MessageTapped,
                -> {
                    // A received push refreshes the inbox (so a pushed
                    // dialog/banner appears without reopening the app)
                    // and a tapped push re-checks /splash (forced update).
                    refreshNotifications()
                    refreshSplash(force = true)
                }
                is FcmManager.FcmEvent.TokenRefreshed -> Unit
            }
        }
    }

    // -- Mutations --------------------------------------------------------------
    /**
     * Called once on a successful sign-in (login half of SPEC §1.3
     * step 5): marks the session live and stores the profile. The
     * inbox refresh now works ([refreshNotifications] is a no-op until
     * [_loggedIn] is true), and MainActivity's `LaunchedEffect(loggedIn)`
     * asks for the Android 13+ notification permission on this flip.
     */
    fun onLogin(profile: AuthUser?) {
        _profile.value = profile
        _loggedIn.value = true
        viewModelScope.launch { refreshNotifications() }
    }

    /** Replaces the stored profile (e.g. after a gift-code redeem). */
    fun setProfile(profile: AuthUser?) {
        _profile.value = profile
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefs.setTheme(mode.storageName) }
    }

    fun setAccent(key: AccentKey) {
        viewModelScope.launch { prefs.setAccent(key.storageName) }
    }

    /** Applies a picked hex as the custom accent (validates like the web setCustomAccent). */
    fun setCustomColor(hex: String) {
        val normalized = normalizeHex(hex) ?: return
        viewModelScope.launch {
            prefs.setCustomColor(normalized)
            prefs.setAccent(AccentKey.CUSTOM.storageName)
        }
    }

    fun setTourDone() {
        viewModelScope.launch { prefs.setTourDone(true) }
    }

    /** Persists a toggle change locally AND pushes it (best-effort) — server wins on next login. */
    fun setTunnelToggles(toggles: TunnelToggles) {
        viewModelScope.launch {
            prefs.setToggles(toggles)
            container.tunnelBridge.setOptions(toggles.adblock, toggles.directIr, toggles.killSwitch)
            repository.pushSettingsBestEffort(
                mapOf(
                    "adblock" to toggles.adblock,
                    "direct_ir" to toggles.directIr,
                    "kill_switch" to toggles.killSwitch,
                    "auto_connect" to toggles.autoConnect,
                ),
            )
        }
    }

    fun logout() {
        viewModelScope.launch {
            repository.logout()
            _profile.value = null
            _loggedIn.value = false
            _unreadCount.value = 0
        }
    }

    companion object {
        private const val MIN_SPLASH_MS = 1_200L
        private const val SPLASH_CACHE_MS = 60_000L

        fun normalizeHex(hex: String): String? {
            val cleaned = hex.trim().removePrefix("#")
            if (!Regex("^[0-9a-fA-F]{6}$").matches(cleaned)) return null
            return "#${cleaned.lowercase()}"
        }
    }
}

private fun JsonElement?.asLenientBoolean(default: Boolean = false): Boolean {
    if (this == null || isJsonNull) return default
    if (!isJsonPrimitive) return default
    val p = asJsonPrimitive
    return when {
        p.isBoolean -> p.asBoolean
        p.isNumber -> p.asInt != 0
        p.isString -> p.asString == "1" || p.asString.equals("true", true)
        else -> default
    }
}

class AppViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(AppViewModel::class.java)) {
            return AppViewModel(container) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
