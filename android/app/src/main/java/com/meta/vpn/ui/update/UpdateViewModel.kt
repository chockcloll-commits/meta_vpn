package com.meta.vpn.ui.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonElement
import com.meta.vpn.BuildConfig
import com.meta.vpn.data.api.SplashSetting
import com.meta.vpn.ui.AppViewModel
import com.meta.vpn.ui.BaseViewModel
import com.meta.vpn.ui.messages.toFaDigits
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Forced update + maintenance policy (SPEC §2.9, §3.7). Both read the
 * SAME `GET /api/v2/splash` setting; version codes arrive as strings
 * ("1", "1.0.0") and only the leading integer counts.
 *
 * Pure functions, unit-tested in UpdatePolicyTest.
 */

/** Display version, Persian digits (SPEC §0: `APP_VERSION = "۱.۰"`). */
const val APP_VERSION_FA = "۱.۰"

sealed interface UpdatePolicy {
    /** No update / no maintenance — the app runs normally. */
    data object None : UpdatePolicy
    /** `min_version_code` (fallback `force_update_version_code`) above this build: blocking, no dismiss. */
    data class Forced(val minVersion: Int, val link: String?) : UpdatePolicy
    /** `last_version_code` above this build: dismissible prompt. */
    data class Optional(val lastVersion: Int, val link: String?) : UpdatePolicy
    /** `maintenance_mode` truthy: blocking, no bypass. */
    data class Maintenance(val message: String?) : UpdatePolicy
}

/** Leading-integer version code (`"1.0.0"` → 1); null when absent / unparseable (app.js `parseVersionCode`). */
fun parseVersionCode(raw: String?): Int? {
    if (raw == null) return null
    return Regex("^\\d+").find(raw.trim())?.value?.toIntOrNull()
}

/** Lenient truthy flag: `true` | `1` | `"1"` | `"true"` (app.js `truthyFlag`). */
fun JsonElement?.asLenientBoolean(): Boolean {
    if (this == null || isJsonNull || !isJsonPrimitive) return false
    val p = asJsonPrimitive
    return when {
        p.isBoolean -> p.asBoolean
        p.isNumber -> p.asInt != 0
        p.isString -> p.asString == "1" || p.asString.equals("true", ignoreCase = true)
        else -> false
    }
}

fun evaluateUpdatePolicy(setting: SplashSetting?, appVersionCode: Int): UpdatePolicy {
    if (setting == null) return UpdatePolicy.None
    if (setting.maintenanceMode.asLenientBoolean()) {
        return UpdatePolicy.Maintenance(message = setting.maintenanceMessage)
    }
    val link = setting.linkUpdateApp?.trim().orEmpty().ifEmpty { null }
    val min = parseVersionCode(setting.minVersionCode)
        ?: parseVersionCode(setting.forceUpdateVersionCode)
    if (min != null && min > appVersionCode) {
        return UpdatePolicy.Forced(minVersion = min, link = link)
    }
    val last = parseVersionCode(setting.lastVersionCode)
    if (last != null && last > appVersionCode) {
        return UpdatePolicy.Optional(lastVersion = last, link = link)
    }
    return UpdatePolicy.None
}

/** Panel message when non-blank, else the SPEC default (verbatim). */
fun maintenanceMessageOrDefault(message: String?): String =
    message?.trim().takeUnless { it.isNullOrEmpty() }
        ?: "سرور متا موقتاً در دست تعمیر است؛ لطفاً کمی بعد دوباره تلاش کنید."

/** Forced-update version line: «نسخهٔ فعلی: ۱.۰ • حداقل نسخهٔ لازم: {min}» (Persian digits). */
fun forcedVersionLine(minVersion: Int?): String =
    "نسخهٔ فعلی: $APP_VERSION_FA • حداقل نسخهٔ لازم: ${minVersion?.toFaDigits() ?: "?"}"

/**
 * Update / maintenance ViewModel. The policy derives from the
 * app-level splash flow ([AppViewModel.splash] — fetched at startup
 * and re-checked on FCM tap), so this ViewModel never fetches on its
 * own; [retryMaintenance] forces a fresh splash fetch for the
 * maintenance «تلاش دوباره» button (SPEC §2.9: cache bypassed; if
 * maintenance is still on, the screen stays).
 *
 * `policy` is null until the first splash value arrives, so the graph
 * can show a loader instead of wrongly routing home on `None`.
 */
class UpdateViewModel(
    splash: StateFlow<SplashSetting?>,
    appVersionCode: Int = BuildConfig.VERSION_CODE,
    private val onRefreshSplash: suspend (Boolean) -> Unit = {},
) : BaseViewModel() {

    val policy: StateFlow<UpdatePolicy?> = splash
        // Null stays null: a missing splash means "not evaluated yet",
        // not "no update" — the graph shows a loader instead of
        // wrongly routing home on `None` before the splash arrives.
        .map { setting -> setting?.let { evaluateUpdatePolicy(it, appVersionCode) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _retrying = MutableStateFlow(false)
    val retrying: StateFlow<Boolean> = _retrying.asStateFlow()

    fun retryMaintenance() {
        if (_retrying.value) return
        viewModelScope.launch {
            _retrying.value = true
            try {
                onRefreshSplash(true)
            } catch (_: Exception) {
                // A failed re-check keeps the maintenance screen up.
            } finally {
                _retrying.value = false
            }
        }
    }
}

class UpdateViewModelFactory(private val appViewModel: AppViewModel) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(UpdateViewModel::class.java)) {
            return UpdateViewModel(
                splash = appViewModel.splash,
                appVersionCode = BuildConfig.VERSION_CODE,
                onRefreshSplash = { force -> appViewModel.refreshSplash(force) },
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}
