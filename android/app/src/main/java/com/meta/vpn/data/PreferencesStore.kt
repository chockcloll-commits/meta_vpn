package com.meta.vpn.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Native persistence for the Compose app (replaces the web UI's
 * localStorage). DataStore Preferences — the keys deliberately MIRROR the
 * web UI's localStorage names (same spelling, same '1'/'0' semantics for
 * the toggles) so a screen builder reading www/app.js can map every
 * stored value 1:1. There is NO migration from the old WebView's
 * localStorage (it lives inside the WebView database and the new UI has
 * no WebView): upgrading users sign in once and the session is stored
 * here from then on.
 *
 * The tunnel itself keeps its own store ("meta-vpn-persist"
 * SharedPreferences, owned by MetaVpnService) for the live connect
 * params — TunnelBridge mirrors the three routing toggles there so the
 * boot receiver / service fallback keep working. This store is the
 * app-level source of truth.
 */
private val Context.composeDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "meta-vpn-compose")

class PreferencesStore(private val context: Context) {

    companion object {
        // Auth
        val KEY_TOKEN = stringPreferencesKey("meta-vpn-token")
        val KEY_DEVICE_ID = stringPreferencesKey("meta-vpn-device-id")
        val KEY_IDENTITY = stringPreferencesKey("meta-vpn-identity")
        // Theme / accent (web: meta-vpn-theme 'system'|'light'|'dark',
        // meta-vpn-accent, meta-vpn-custom-color)
        val KEY_THEME = stringPreferencesKey("meta-vpn-theme")
        val KEY_ACCENT = stringPreferencesKey("meta-vpn-accent")
        val KEY_CUSTOM_COLOR = stringPreferencesKey("meta-vpn-custom-color")
        // Tunnel toggles (web: '1'/'0' strings; stored natively as booleans)
        val KEY_ADBLOCK = booleanPreferencesKey("meta-vpn-adblock")
        val KEY_DIRECT_IR = booleanPreferencesKey("meta-vpn-direct-ir")
        val KEY_KILLSWITCH = booleanPreferencesKey("meta-vpn-killswitch")
        val KEY_AUTOCONNECT = booleanPreferencesKey("meta-vpn-autoconnect")
        // Pending settings patch (web: JSON string) — retried before the
        // next GET /api/v2/settings when a POST fails.
        val KEY_SETTINGS_PENDING = stringPreferencesKey("meta-vpn-settings-pending")
        // Tour / last server / reconnect state
        val KEY_TOUR_DONE = booleanPreferencesKey("meta-vpn-tour-done")
        val KEY_LAST_SERVER = stringPreferencesKey("meta-vpn-last-server")
        val KEY_WAS_CONNECTED = booleanPreferencesKey("meta-vpn-was-connected")
        // Split-tunnel bypass list (web: JSON array string)
        val KEY_SPLIT_BYPASS = stringPreferencesKey("meta-vpn-split-bypass")
        // FCM
        val KEY_FCM_TOKEN = stringPreferencesKey("meta-vpn-fcm-token")
        // Last-known-good servers (bug-3 fix, 2026-12-09): the raw
        // GET /servers response JSON + the epoch-ms it was fetched, so
        // the Servers screen and Home can render the list instantly
        // while a background refresh runs. Real panel data only —
        // never fabricated; an empty/absent cache means "no data yet".
        val KEY_CACHED_SERVERS = stringPreferencesKey("meta-vpn-cached-servers")
        val KEY_CACHED_SERVERS_AT = longPreferencesKey("meta-vpn-cached-servers-at")
    }

    private val dataStore get() = context.composeDataStore

    /** Layered-connection cache: last Cloudflare IP that served the
     *  API (friend's last_working_cf_ip). Sync SharedPreferences —
     *  read on the OkHttp dial path, must never block on DataStore. */
    val lastWorkingCfIpStore =
        object : com.meta.vpn.data.api.LastWorkingIpStore {
            private val sp get() = context.getSharedPreferences(
                "meta-vpn-api-net", Context.MODE_PRIVATE,
            )
            override fun get(): String? = sp.getString("last_working_cf_ip", null)
            override fun set(ip: String?) {
                sp.edit().apply {
                    if (ip == null) remove("last_working_cf_ip")
                    else putString("last_working_cf_ip", ip)
                }.apply()
            }
        }

    // -- Auth -----------------------------------------------------------
    val token: Flow<String?> get() = dataStore.data.map { it[KEY_TOKEN] }
    suspend fun setToken(token: String?) {
        dataStore.edit { if (token == null) it.remove(KEY_TOKEN) else it[KEY_TOKEN] = token }
    }
    suspend fun getToken(): String? = token.first()

    val identity: Flow<String?> get() = dataStore.data.map { it[KEY_IDENTITY] }
    suspend fun setIdentity(identity: String?) {
        dataStore.edit {
            if (identity == null) it.remove(KEY_IDENTITY) else it[KEY_IDENTITY] = identity
        }
    }

    /** Stable per-install device id (web: crypto.randomUUID, same shape). */
    suspend fun getDeviceId(): String {
        val existing = dataStore.data.map { it[KEY_DEVICE_ID] }.first()
        if (existing != null) return existing
        val id = UUID.randomUUID().toString()
        dataStore.edit { it[KEY_DEVICE_ID] = id }
        return id
    }

    // -- Theme / accent ---------------------------------------------------
    /** 'system' | 'light' | 'dark' (web default: 'system'). */
    val theme: Flow<String> get() = dataStore.data.map { it[KEY_THEME] ?: "system" }
    suspend fun setTheme(theme: String) {
        dataStore.edit { it[KEY_THEME] = theme }
    }

    /** 'mint' | 'blue' | 'violet' | 'orange' | 'rose' | 'teal' | 'custom'. */
    val accent: Flow<String> get() = dataStore.data.map { it[KEY_ACCENT] ?: "mint" }
    suspend fun setAccent(accent: String) {
        dataStore.edit { it[KEY_ACCENT] = accent }
    }

    /** User-picked hex for accent='custom' (web default '#2dbe8c'). */
    val customColor: Flow<String>
        get() = dataStore.data.map { it[KEY_CUSTOM_COLOR] ?: "#2dbe8c" }
    suspend fun setCustomColor(hex: String) {
        dataStore.edit { it[KEY_CUSTOM_COLOR] = hex }
    }

    // -- Tunnel toggles (server defaults: off / off / off / on) ----------
    val adblock: Flow<Boolean> get() = dataStore.data.map { it[KEY_ADBLOCK] ?: false }
    val directIr: Flow<Boolean> get() = dataStore.data.map { it[KEY_DIRECT_IR] ?: false }
    val killSwitch: Flow<Boolean> get() = dataStore.data.map { it[KEY_KILLSWITCH] ?: false }
    val autoConnect: Flow<Boolean> get() = dataStore.data.map { it[KEY_AUTOCONNECT] ?: true }

    suspend fun setAdblock(v: Boolean) = dataStore.edit { it[KEY_ADBLOCK] = v }
    suspend fun setDirectIr(v: Boolean) = dataStore.edit { it[KEY_DIRECT_IR] = v }
    suspend fun setKillSwitch(v: Boolean) = dataStore.edit { it[KEY_KILLSWITCH] = v }
    suspend fun setAutoConnect(v: Boolean) = dataStore.edit { it[KEY_AUTOCONNECT] = v }

    suspend fun getToggles(): TunnelToggles = TunnelToggles(
        adblock = dataStore.data.map { it[KEY_ADBLOCK] ?: false }.first(),
        directIr = dataStore.data.map { it[KEY_DIRECT_IR] ?: false }.first(),
        killSwitch = dataStore.data.map { it[KEY_KILLSWITCH] ?: false }.first(),
        autoConnect = dataStore.data.map { it[KEY_AUTOCONNECT] ?: true }.first(),
    )

    suspend fun setToggles(t: TunnelToggles) {
        dataStore.edit {
            it[KEY_ADBLOCK] = t.adblock
            it[KEY_DIRECT_IR] = t.directIr
            it[KEY_KILLSWITCH] = t.killSwitch
            it[KEY_AUTOCONNECT] = t.autoConnect
        }
    }

    // -- Misc -------------------------------------------------------------
    val settingsPending: Flow<String?> get() = dataStore.data.map { it[KEY_SETTINGS_PENDING] }
    suspend fun setSettingsPending(json: String?) {
        dataStore.edit {
            if (json == null) it.remove(KEY_SETTINGS_PENDING) else it[KEY_SETTINGS_PENDING] = json
        }
    }

    val tourDone: Flow<Boolean> get() = dataStore.data.map { it[KEY_TOUR_DONE] ?: false }
    suspend fun setTourDone(done: Boolean) = dataStore.edit { it[KEY_TOUR_DONE] = done }

    val lastServerId: Flow<String?> get() = dataStore.data.map { it[KEY_LAST_SERVER] }
    suspend fun setLastServerId(id: String?) {
        dataStore.edit { if (id == null) it.remove(KEY_LAST_SERVER) else it[KEY_LAST_SERVER] = id }
    }

    val wasConnected: Flow<Boolean> get() = dataStore.data.map { it[KEY_WAS_CONNECTED] ?: false }
    suspend fun setWasConnected(v: Boolean) = dataStore.edit { it[KEY_WAS_CONNECTED] = v }

    val splitBypassJson: Flow<String?> get() = dataStore.data.map { it[KEY_SPLIT_BYPASS] }
    suspend fun setSplitBypassJson(json: String?) {
        dataStore.edit {
            if (json == null) it.remove(KEY_SPLIT_BYPASS) else it[KEY_SPLIT_BYPASS] = json
        }
    }

    val fcmToken: Flow<String?> get() = dataStore.data.map { it[KEY_FCM_TOKEN] }
    suspend fun setFcmToken(token: String?) {
        dataStore.edit { if (token == null) it.remove(KEY_FCM_TOKEN) else it[KEY_FCM_TOKEN] = token }
    }
    suspend fun getFcmToken(): String? = fcmToken.first()

    // -- Cached servers (bug-3 fix) --------------------------------------
    val cachedServersJson: Flow<String?> get() = dataStore.data.map { it[KEY_CACHED_SERVERS] }
    val cachedServersAt: Flow<Long?> get() = dataStore.data.map { it[KEY_CACHED_SERVERS_AT] }

    suspend fun setCachedServers(json: String?, fetchedAtMs: Long) {
        dataStore.edit {
            if (json == null) {
                it.remove(KEY_CACHED_SERVERS)
                it.remove(KEY_CACHED_SERVERS_AT)
            } else {
                it[KEY_CACHED_SERVERS] = json
                it[KEY_CACHED_SERVERS_AT] = fetchedAtMs
            }
        }
    }
}

/** The four tunnel toggles, same names/semantics as www/app.js. */
data class TunnelToggles(
    val adblock: Boolean = false,
    val directIr: Boolean = false,
    val killSwitch: Boolean = false,
    val autoConnect: Boolean = true,
)
