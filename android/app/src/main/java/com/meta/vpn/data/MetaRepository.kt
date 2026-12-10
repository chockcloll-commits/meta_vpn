package com.meta.vpn.data

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.meta.vpn.data.api.AuthUser
import com.meta.vpn.data.api.MetaApiClient
import com.meta.vpn.data.api.MetaApiService
import com.meta.vpn.data.api.NotificationItem
import com.meta.vpn.data.api.ServersResponse
import com.meta.vpn.data.api.SplashSetting
import java.io.IOException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeout
import retrofit2.Response

/**
 * API error — same shape api.request() throws in www/app.js:
 * { code, status, message }. 'network' when the server cannot be
 * reached at all (retried once, like the web client).
 */
class ApiException(
    val code: String,
    val status: Int = 0,
    message: String,
) : Exception(message)

/** Domain model for a country folder in the server list. */
data class ServerCountry(
    val id: String,
    val name: String,
    val flag: String,
    val region: String, // 'europe' | 'asia' | 'america' | ''
    val serverCount: Int,
)

/** Domain model for one connectable server leaf. */
data class ServerLeaf(
    val id: String,
    val countryId: String,
    /** Display label after the ' · ' split (e.g. 'laada-ipfind'). */
    val city: String,
    val placeholder: Boolean = false,
    val badge: String = "",
    val description: String = "",
    val suggested: Boolean = false,
    val pinned: Boolean = false,
)

/** Parsed server list: countries + flattened leaves. */
data class ServerList(
    val countries: List<ServerCountry>,
    val leaves: List<ServerLeaf>,
    /** The suggested leaf id (splash id > /servers flag > first real). */
    val suggestedId: String?,
)

data class NotificationsResult(
    val items: List<NotificationItem>,
    val unreadCount: Int?,
)

/** Invite-friends settings from GET /api/v2/settings. */
data class InviteSettings(
    val enabled: Boolean = false,
    /** Reward in GB per successful invite (0 = the panel set none). */
    val rewardGb: Double = 0.0,
)

/**
 * Repository — the single place screens talk to the panel. Mirrors the
 * api*() functions in www/app.js (same endpoints, same bodies, same
 * error mapping, same retry-once on network failure).
 *
 * Settings sync (server wins, same as the web client): on login and on
 * a restored session GET /api/v2/settings wins over local storage. A
 * toggle change saves locally AND POSTs immediately (best-effort); a
 * failed POST is kept as a pending patch and retried on the next
 * launch, before the GET. Server defaults when no row exists:
 * adblock/direct_ir/kill_switch off, auto_connect on.
 */
class MetaRepository(
    private val api: MetaApiClient,
    private val prefs: PreferencesStore,
    // Test seam (default = the client's live service): unit tests
    // inject a fake MetaApiService so the cache/loading logic can be
    // verified without the network. Production always uses the default.
    private val service: MetaApiService = api.service,
) {
    /** Lenient Gson for the cached-servers JSON (same settings as the client). */
    private val cacheGson = GsonBuilder().setLenient().create()

    /** In-memory splash memo (60 s, like AppViewModel + the web client). */
    @Volatile
    private var splashCache: SplashSetting? = null

    @Volatile
    private var splashCacheAt = 0L

    // -- internals --------------------------------------------------------
    private suspend fun <T> call(block: suspend () -> Response<T>): T {
        var lastError: IOException? = null
        repeat(2) { attempt ->
            try {
                val response = block()
                if (response.isSuccessful) {
                    return response.body()
                        ?: throw ApiException("empty_body", response.code(), "Empty response")
                }
                val (code, message) = parseError(response)
                throw ApiException(code, response.code(), message)
            } catch (e: ApiException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == 0) delay(400)
            }
        }
        throw ApiException("network", 0, "به سرور متصل نشد")
    }

    private fun <T> parseError(response: Response<T>): Pair<String, String> {
        val fallback = "خطای سرور (${response.code()})"
        return try {
            val raw = response.errorBody()?.string().orEmpty()
            val code = Regex("\"code\"\\s*:\\s*\"([^\"]+)\"").find(raw)?.groupValues?.get(1)
            val message = Regex("\"message\"\\s*:\\s*\"([^\"]+)\"").find(raw)?.groupValues?.get(1)
            (code ?: "http_error") to (message ?: fallback)
        } catch (_: Exception) {
            "http_error" to fallback
        }
    }

    /** Lenient boolean: true | 1 | '1' | 'true' (panel sends all four). */
    private fun JsonElement?.asLenientBoolean(default: Boolean = false): Boolean {
        if (this == null || isJsonNull) return default
        return when {
            isJsonPrimitive -> {
                val p = asJsonPrimitive
                when {
                    p.isBoolean -> p.asBoolean
                    p.isNumber -> p.asInt != 0
                    p.isString -> p.asString == "1" || p.asString.equals("true", true)
                    else -> default
                }
            }
            else -> default
        }
    }

    private fun JsonElement?.asStringOrNull(): String? {
        if (this == null || isJsonNull) return null
        return if (isJsonPrimitive) asJsonPrimitive.asString else null
    }

    /** Lenient number: 10 | 10.5 | "10" | "10.5" (panel sends all four). */
    private fun JsonElement?.asLenientDouble(default: Double = 0.0): Double {
        if (this == null || isJsonNull) return default
        return when {
            isJsonPrimitive -> {
                val p = asJsonPrimitive
                when {
                    p.isNumber -> p.asDouble
                    p.isString -> p.asString.toDoubleOrNull() ?: default
                    else -> default
                }
            }
            else -> default
        }
    }

    // -- auth ---------------------------------------------------------------
    suspend fun login(username: String, password: String, force: Boolean): AuthUser? {
        val data = call {
            service.login(
                mapOf(
                    "username" to username,
                    "password" to password,
                    "unique_id" to prefs.getDeviceId(),
                    "device_info" to MetaApiClient.DEVICE_INFO,
                    "force" to force,
                ),
            )
        }
        data.token?.let {
            api.token = it
            prefs.setToken(it)
        }
        prefs.setIdentity(username)
        return data.authUser
    }

    /** Returns the user for a stored token, or null (401 clears the token). */
    /**
     * Result of a session check — distinguished, not collapsed to
     * null. The old [validateSession] returned null for BOTH "no
     * session" and "the check itself failed" (network blip, slow
     * panel, timeout), so a transient failure on launch routed a
     * logged-in user to Login (2026-12-10 race: reopening the app
     * fixed it, because the second check succeeded).
     */
    sealed interface SessionCheck {
        /** A valid session: the panel accepted the stored token. */
        data class Authenticated(val user: AuthUser?) : SessionCheck
        /** No session: no token, or the panel 401'd it (token cleared). */
        data object NoSession : SessionCheck
        /** The check itself failed (network / timeout / 5xx) — the
         * session state is UNKNOWN, not logged-out. Callers must
         * retry, never route to Login on this. */
        data object TransientFailure : SessionCheck
    }

    /**
     * Session check that distinguishes "no session" from "check
     * failed". A 401 clears the stored token (genuinely logged out);
     * any other failure is [SessionCheck.TransientFailure].
     */
    suspend fun checkSession(): SessionCheck {
        if (api.token == null) return SessionCheck.NoSession
        return try {
            SessionCheck.Authenticated(call { service.authUser() }.authUser)
        } catch (e: ApiException) {
            if (e.status == 401) {
                api.token = null
                prefs.setToken(null)
                SessionCheck.NoSession
            } else {
                SessionCheck.TransientFailure
            }
        }
    }

    /** Backwards-compatible wrapper: null on both NoSession and TransientFailure. */
    suspend fun validateSession(): AuthUser? {
        return when (val check = checkSession()) {
            is SessionCheck.Authenticated -> check.user
            SessionCheck.NoSession, SessionCheck.TransientFailure -> null
        }
    }

    suspend fun logout() {
        try {
            call { service.logout() }
        } catch (_: Exception) {
            // Best effort — the web client ignores logout errors too.
        }
        api.token = null
        prefs.setToken(null)
        prefs.setIdentity(null)
    }

    // -- servers ------------------------------------------------------------
    /**
     * Last-known-good server list from DataStore (bug-3 fix, 2026-12-09):
     * the raw GET /servers JSON, re-mapped exactly like a fresh fetch.
     * Null when nothing was ever cached (or the cache is corrupt — a
     * bad cache must never crash the list). Screens render this
     * INSTANTLY and refresh in the background; the cache is real panel
     * data from the last successful fetch, never fabricated.
     */
    fun cachedServers(): Flow<ServerList?> =
        prefs.cachedServersJson.map { json ->
            if (json.isNullOrBlank()) return@map null
            runCatching {
                val data = cacheGson.fromJson(json, ServersResponse::class.java)
                mapServers(data.categories.orEmpty(), null)
            }.getOrNull()?.takeIf { it.leaves.isNotEmpty() }
        }

    /**
     * Network refresh of the server list. BOUNDED (bug-3 fix): the
     * whole fetch — including the repository's one retry — is capped
     * at [SERVERS_FETCH_TIMEOUT_MS], so a stalled connection can never
     * hold the spinner forever; a timeout surfaces as ApiException
     * ("network") like any other failure. On success the raw response
     * is persisted as the new cache before returning.
     */
    suspend fun refreshServers(suggestedIdFromSplash: String? = null): ServerList {
        val data = try {
            withTimeout(SERVERS_FETCH_TIMEOUT_MS) { call { service.servers() } }
        } catch (e: TimeoutCancellationException) {
            throw ApiException("network", 0, "به سرور متصل نشد")
        }
        runCatching {
            prefs.setCachedServers(cacheGson.toJson(data), System.currentTimeMillis())
        }
        return mapServers(data.categories.orEmpty(), suggestedIdFromSplash)
    }

    /** Network-only fetch (kept for existing callers): same as [refreshServers]. */
    suspend fun fetchServers(suggestedIdFromSplash: String? = null): ServerList =
        refreshServers(suggestedIdFromSplash)

    /**
     * Same flattening as applyServerData() in www/app.js: folders with
     * real (non-placeholder) children become countries; standalone nodes
     * (no children, with or without a config) become their own one-node
     * group — a config-less standalone folder still renders its name
     * (expired accounts get names only); a connect attempt on it shows
     * the expiry message instead.
     * Placeholder leaves are hidden entirely — they are not real
     * servers. Display names are 'Country · Label'; the row shows the
     * label as the title and the country as the subtitle.
     */
    private fun mapServers(
        categories: List<com.meta.vpn.data.api.ServerCategory>,
        suggestedIdFromSplash: String?,
    ): ServerList {
        val countries = mutableListOf<ServerCountry>()
        val leaves = mutableListOf<ServerLeaf>()
        var flaggedId: String? = null
        for (cat in categories) {
            for (folder in cat.servers.orEmpty()) {
                val kids = folder.children.orEmpty()
                val countryId = folder.id.asStringOrNull().orEmpty()
                val countryName = folder.name.orEmpty()
                val realKids = kids.filter { it.isPlaceholder != true }
                val addNode: (com.meta.vpn.data.api.ServerNode) -> Unit = { node ->
                    val displayName = node.name.orEmpty()
                    val city = if (" · " in displayName) displayName.substringAfterLast(" · ") else displayName
                    val suggested = node.suggested.asLenientBoolean()
                    if (suggested && flaggedId == null) flaggedId = node.id.asStringOrNull()
                    leaves.add(
                        ServerLeaf(
                            id = node.id.asStringOrNull().orEmpty(),
                            countryId = countryId,
                            city = city,
                            placeholder = node.isPlaceholder ?: false,
                            badge = node.badge.orEmpty(),
                            description = node.description.orEmpty(),
                            suggested = suggested,
                        ),
                    )
                }
                // A folder with no children and no config is a real,
                // expired-account server: its name still renders (the
                // panel strips the config, not the server). The old
                // `folder.link != null` requirement is dropped — a
                // config-less server must never vanish (2026-12-10).
                if (folder.suggested.asLenientBoolean() && kids.isEmpty()) {
                    if (flaggedId == null) flaggedId = countryId
                }
                if (realKids.isNotEmpty()) {
                    countries.add(
                        ServerCountry(
                            id = countryId,
                            name = countryName,
                            flag = flagForCountry(countryName, folder.image),
                            region = COUNTRY_REGIONS[countryName].orEmpty(),
                            serverCount = realKids.size,
                        ),
                    )
                    realKids.forEach(addNode)
                } else if (folder.isPlaceholder != true) {
                    countries.add(
                        ServerCountry(
                            id = countryId,
                            name = countryName,
                            flag = flagForCountry(countryName, folder.image),
                            region = COUNTRY_REGIONS[countryName].orEmpty(),
                            serverCount = 1,
                        ),
                    )
                    addNode(
                        com.meta.vpn.data.api.ServerNode(
                            id = folder.id,
                            name = folder.name,
                            link = folder.link,
                            suggested = folder.suggested,
                            isPlaceholder = folder.isPlaceholder,
                        ),
                    )
                }
            }
        }
        val splashId = suggestedIdFromSplash.orEmpty()
        val firstReal = leaves.firstOrNull { !it.placeholder }
        val suggested = (splashId.takeIf { it.isNotEmpty() }?.let { id -> leaves.find { it.id == id && !it.placeholder } }
            ?: flaggedId?.let { id -> leaves.find { it.id == id && !it.placeholder } }
            ?: firstReal)
        return ServerList(
            countries = countries,
            leaves = leaves.map { it.copy(pinned = suggested?.id == it.id) },
            suggestedId = suggested?.id,
        )
    }

    // -- messages / connect / redeem -----------------------------------------
    suspend fun fetchMessages(): List<com.meta.vpn.data.api.PanelMessage> {
        val data = call { service.messages() }
        val list = data.messages.orEmpty()
        if (list.isEmpty() && !data.current.isNullOrBlank()) {
            return listOf(
                com.meta.vpn.data.api.PanelMessage(id = null, body = data.current, date = "", time = ""),
            )
        }
        return list
    }

    suspend fun connect(serverId: String): String? {
        val data = call { service.connect(mapOf("server_id" to serverId)) }
        return data.info
    }

    suspend fun redeem(code: String): com.meta.vpn.data.api.RedeemResponse {
        return call { service.redeem(code) }
    }

    // -- invite friends («دعوت دوستان») ------------------------------------
    /** The caller's own invite code, or null when none issued yet. */
    suspend fun fetchMyInviteCode(): String? {
        return call { service.inviteMine() }.code
    }

    /** Redeems someone else's invite code (same shape as the gift redeem). */
    suspend fun redeemInvite(code: String): com.meta.vpn.data.api.RedeemResponse {
        return call { service.redeemInvite(code) }
    }

    /**
     * Invite settings from the same GET /api/v2/settings map the
     * toggles come from: `invite_enabled` (default false) and
     * `invite_reward_gb` in GB (default 0). Unknown/absent keys fall
     * back to the defaults — the section stays hidden, never faked.
     */
    suspend fun fetchInviteSettings(): InviteSettings {
        val data = call { service.fetchSettings() }
        return parseInviteSettings(data.settings.orEmpty())
    }

    // -- settings -------------------------------------------------------------
    suspend fun fetchSettings(): TunnelToggles {
        // Retry any pending patch first, then GET (server wins).
        pushPendingSettings()
        val data = call { service.fetchSettings() }
        val raw = data.settings.orEmpty()
        val toggles = TunnelToggles(
            adblock = raw["adblock"].asLenientBoolean(false),
            directIr = raw["direct_ir"].asLenientBoolean(false),
            killSwitch = raw["kill_switch"].asLenientBoolean(false),
            autoConnect = raw["auto_connect"].asLenientBoolean(true),
        )
        prefs.setToggles(toggles)
        return toggles
    }

    suspend fun pushSettings(patch: Map<String, Any?>): TunnelToggles {
        val data = call { service.pushSettings(patch) }
        val raw = data.settings.orEmpty()
        val toggles = TunnelToggles(
            adblock = raw["adblock"].asLenientBoolean(false),
            directIr = raw["direct_ir"].asLenientBoolean(false),
            killSwitch = raw["kill_switch"].asLenientBoolean(false),
            autoConnect = raw["auto_connect"].asLenientBoolean(true),
        )
        prefs.setToggles(toggles)
        return toggles
    }

    /** Best-effort push after a toggle change; on failure the patch stays pending. */
    suspend fun pushSettingsBestEffort(patch: Map<String, Any?>) {
        try {
            pushSettings(patch)
            prefs.setSettingsPending(null)
        } catch (_: Exception) {
            val pending = prefs.settingsPending.firstOrNull() ?: "{}"
            prefs.setSettingsPending(mergePendingJson(pending, patch))
        }
    }

    private suspend fun pushPendingSettings() {
        val pending = prefs.settingsPending.firstOrNull() ?: return
        if (pending.isBlank() || pending == "{}") return
        try {
            val map = parseSimpleJsonObject(pending)
            if (map.isNotEmpty()) call { service.pushSettings(map) }
            prefs.setSettingsPending(null)
        } catch (_: Exception) {
            // Keep the pending patch; the next launch retries again.
        }
    }

    private fun mergePendingJson(existingJson: String, patch: Map<String, Any?>): String {
        val merged = parseSimpleJsonObject(existingJson).toMutableMap()
        for ((k, v) in patch) merged[k] = v
        return buildString {
            append("{")
            merged.entries.joinTo(this, ",") { (k, v) ->
                "\"$k\":${if (v is String) "\"$v\"" else v}"
            }
            append("}")
        }
    }

    /** Minimal flat-JSON-object parser for the pending-settings patch. */
    private fun parseSimpleJsonObject(json: String): Map<String, Any?> {
        val out = mutableMapOf<String, Any?>()
        val body = json.trim().removePrefix("{").removeSuffix("}").trim()
        if (body.isEmpty()) return out
        for (part in body.split(",")) {
            val kv = part.split(":", limit = 2)
            if (kv.size != 2) continue
            val key = kv[0].trim().removeSurrounding("\"")
            val raw = kv[1].trim()
            out[key] = when {
                raw == "true" -> true
                raw == "false" -> false
                raw.startsWith("\"") -> raw.removeSurrounding("\"")
                else -> raw.toBooleanStrictOrNull() ?: raw
            }
        }
        return out
    }

    // -- notifications / ads / splash ------------------------------------------
    suspend fun fetchNotifications(): NotificationsResult {
        val data = call { service.fetchNotifications() }
        return NotificationsResult(
            items = data.notifications.orEmpty(),
            unreadCount = data.unreadCount,
        )
    }

    suspend fun markNotificationRead(id: String) {
        call { service.markNotificationRead(id) }
    }

    suspend fun fetchAds(): Map<String, com.meta.vpn.data.api.AdSlot> {
        return call { service.fetchAds() }.slots.orEmpty()
    }

    suspend fun postFcmToken(token: String) {
        call {
            service.postFcmToken(
                mapOf("token" to token, "device_info" to MetaApiClient.DEVICE_INFO),
            )
        }
    }

    suspend fun changePassword(currentPassword: String, newPassword: String) {
        call { service.changePassword(currentPassword, newPassword) }
    }

    suspend fun fetchSplash(): SplashSetting {
        // Bug-3 fix: memoize 60 s (same TTL as AppViewModel + the web
        // client). Startup already fetches splash, so the Servers/Home
        // loads that follow are cache hits instead of a second network
        // round-trip serialized in front of the server list.
        val now = System.currentTimeMillis()
        val cached = splashCache
        if (cached != null && now - splashCacheAt < SPLASH_CACHE_MS) return cached
        val fresh = call { service.fetchSplash() }.setting ?: SplashSetting()
        splashCache = fresh
        splashCacheAt = now
        return fresh
    }

    /**
     * Re-points a mapped list at the splash's suggested server (pure).
     * Used when the splash answer lands AFTER the list is already
     * shown: the /servers flag / first-real fallback applied first,
     * the splash id only refines it when it names a real leaf.
     */
    fun withSuggestedServer(list: ServerList, splashId: String): ServerList {
        val target = list.leaves.find { it.id == splashId && !it.placeholder }
            ?: return list
        if (target.id == list.suggestedId) return list
        return list.copy(
            leaves = list.leaves.map { it.copy(pinned = it.id == target.id) },
            suggestedId = target.id,
        )
    }

    companion object {
        /**
         * Pure parse of the invite keys out of a GET /api/v2/settings
         * map. Absent keys → defaults (disabled, 0 GB). Lenient like
         * the toggle parse: booleans arrive as true | 1 | '1' |
         * 'true', GB as a number or a numeric string.
         */
        fun parseInviteSettings(raw: Map<String, JsonElement>): InviteSettings {
            val enabledEl = raw["invite_enabled"]
            val enabled = when {
                enabledEl == null || enabledEl.isJsonNull -> false
                enabledEl.isJsonPrimitive -> {
                    val p = enabledEl.asJsonPrimitive
                    when {
                        p.isBoolean -> p.asBoolean
                        p.isNumber -> p.asInt != 0
                        p.isString -> p.asString == "1" || p.asString.equals("true", true)
                        else -> false
                    }
                }
                else -> false
            }
            val rewardEl = raw["invite_reward_gb"]
            val rewardGb = when {
                rewardEl == null || rewardEl.isJsonNull -> 0.0
                rewardEl.isJsonPrimitive -> {
                    val p = rewardEl.asJsonPrimitive
                    when {
                        p.isNumber -> p.asDouble
                        p.isString -> p.asString.toDoubleOrNull() ?: 0.0
                        else -> 0.0
                    }
                }
                else -> 0.0
            }
            return InviteSettings(enabled = enabled, rewardGb = rewardGb)
        }

        /**
         * Whole-fetch cap for GET /servers (bug-3 fix): 15 s OkHttp
         * timeouts × the repository's one retry = 30 s worst case.
         * A fetch slower than this is a failed refresh, not a reason
         * to keep the user on a spinner — the cached list stays up.
         */
        const val SERVERS_FETCH_TIMEOUT_MS = 30_000L
        private const val SPLASH_CACHE_MS = 60_000L

        // Country flags + regions, copied from www/app.js (COUNTRY_FLAGS /
        // COUNTRY_REGIONS). The panel may send a flag emoji in `image`;
        // a URL there is not a flag.
        private val COUNTRY_FLAGS = mapOf(
            "آلمان" to "🇩🇪", "Germany" to "🇩🇪",
            "هلند" to "🇳🇱", "Netherlands" to "🇳🇱",
            "فنلاند" to "🇫🇮", "Finland" to "🇫🇮",
            "فرانسه" to "🇫🇷", "France" to "🇫🇷",
            "انگلستان" to "🇬🇧", "بریتانیا" to "🇬🇧", "انگلیس" to "🇬🇧", "United Kingdom" to "🇬🇧",
            "ترکیه" to "🇹🇷", "Türkiye" to "🇹🇷", "Turkey" to "🇹🇷",
            "آمریکا" to "🇺🇸", "United States" to "🇺🇸",
            "کانادا" to "🇨🇦", "Canada" to "🇨🇦",
            "سوئیس" to "🇨🇭", "Switzerland" to "🇨🇭",
            "سوئد" to "🇸🇪", "Sweden" to "🇸🇪",
            "نروژ" to "🇳🇴", "Norway" to "🇳🇴",
            "لهستان" to "🇵🇱", "Poland" to "🇵🇱",
            "ایتالیا" to "🇮🇹", "Italy" to "🇮🇹",
            "اسپانیا" to "🇪🇸", "Spain" to "🇪🇸",
            "امارات" to "🇦🇪", "قطر" to "🇶🇦",
            "ژاپن" to "🇯🇵", "Japan" to "🇯🇵",
            "کره" to "🇰🇷", "Korea" to "🇰🇷",
            "سنگاپور" to "🇸🇬", "Singapore" to "🇸🇬",
            "هند" to "🇮🇳", "India" to "🇮🇳",
            "روسیه" to "🇷🇺", "Russia" to "🇷🇺",
        )

        private val COUNTRY_REGIONS = mapOf(
            "آلمان" to "europe", "Germany" to "europe",
            "هلند" to "europe", "Netherlands" to "europe",
            "فنلاند" to "europe", "Finland" to "europe",
            "فرانسه" to "europe", "France" to "europe",
            "انگلستان" to "europe", "بریتانیا" to "europe", "United Kingdom" to "europe",
            "ترکیه" to "asia", "Türkiye" to "asia", "Turkey" to "asia",
            "آمریکا" to "america", "United States" to "america",
            "کانادا" to "america", "Canada" to "america",
            "سوئیس" to "europe", "Switzerland" to "europe",
            "سوئد" to "europe", "Sweden" to "europe",
            "نروژ" to "europe", "Norway" to "europe",
            "لهستان" to "europe", "Poland" to "europe",
            "ایتالیا" to "europe", "Italy" to "europe",
            "اسپانیا" to "europe", "Spain" to "europe",
            "امارات" to "asia", "قطر" to "asia",
            "ژاپن" to "asia", "Japan" to "asia",
            "کره" to "asia", "Korea" to "asia",
            "سنگاپور" to "asia", "Singapore" to "asia",
            "هند" to "asia", "India" to "asia",
            "روسیه" to "europe", "Russia" to "europe",
        )

        fun flagForCountry(name: String, image: String?): String {
            if (!image.isNullOrEmpty() && !image.startsWith("http") && image.length <= 8) return image
            return COUNTRY_FLAGS[name] ?: "🌐"
        }

        /** Version codes arrive as strings ("1", "1.0.0") — only the leading integer counts. */
        fun versionCodeOf(raw: String?): Int =
            raw?.let { Regex("^\\d+").find(it.trim())?.value?.toIntOrNull() } ?: 1
    }
}
