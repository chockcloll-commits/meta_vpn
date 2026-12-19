package com.meta.vpn.data.api

import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName

/**
 * Panel API DTOs — same endpoints and wire shapes as www/app.js
 * (API_BASE https://meta-api.zaramoklo.workers.dev/meta-api on worker-api branch).
 *
 * The panel is loosely typed: version codes arrive as strings ("1"),
 * settings values as booleans / 1 / 0 / "true" / "false", ids as
 * strings or numbers. Fields that vary are therefore JsonElement (or
 * String) and parsed leniently in MetaRepository — a single odd field
 * must never fail the whole response. Unknown fields are ignored by
 * Gson. ProGuard keeps these classes' fields (see proguard-rules.pro).
 */

// -- Auth ---------------------------------------------------------------
data class LoginResponse(
    val token: String? = null,
    @SerializedName("auth_user") val authUser: AuthUser? = null,
)

data class AuthUser(
    val username: String? = null,
    // Plan display name (SPEC §2.6/§3.1) — used by the Profile screen's
    // status chip + subscription row. Absent on older panel responses.
    @SerializedName("plan_type") val planType: String? = null,
    @SerializedName("remaining_gb") val remainingGb: Double? = null,
    @SerializedName("total_quota_gb") val totalQuotaGb: Double? = null,
    @SerializedName("used_gb") val usedGb: Double? = null,
    @SerializedName("is_unlimited") val isUnlimited: Boolean? = null,
    @SerializedName("expiry_date") val expiryDate: String? = null,
    @SerializedName("remaining_days") val remainingDays: Double? = null,
    @SerializedName("active_devices") val activeDevices: Int? = null,
    @SerializedName("max_devices") val maxDevices: Int? = null,
)

data class AuthUserResponse(
    @SerializedName("auth_user") val authUser: AuthUser? = null,
)

// -- Servers ------------------------------------------------------------
// GET /servers → { categories: [{ id, name,
//   servers: [{ id, name, image, link, children: [{ id, name, link,
//   suggested, is_placeholder, badge, description }] }] }] }.
// Parents with children are country folders; children are the nodes.
// Ping/load are NOT reported by the panel (render '—' until measured).
data class ServersResponse(
    val categories: List<ServerCategory>? = null,
)

data class ServerCategory(
    val id: JsonElement? = null,
    val name: String? = null,
    val servers: List<ServerFolder>? = null,
)

data class ServerFolder(
    val id: JsonElement? = null,
    val name: String? = null,
    val image: String? = null,
    val link: String? = null,
    val children: List<ServerNode>? = null,
    // 'suggested' is true | 1 | '1' | 'true' — parse leniently.
    val suggested: JsonElement? = null,
    @SerializedName("is_placeholder") val isPlaceholder: Boolean? = null,
)

data class ServerNode(
    val id: JsonElement? = null,
    val name: String? = null,
    val link: String? = null,
    val suggested: JsonElement? = null,
    @SerializedName("is_placeholder") val isPlaceholder: Boolean? = null,
    val badge: String? = null,
    val description: String? = null,
)

// -- Messages (legacy announcements) ------------------------------------
data class MessagesResponse(
    val messages: List<PanelMessage>? = null,
    val current: String? = null,
)

data class PanelMessage(
    val id: JsonElement? = null,
    val body: String? = null,
    val date: String? = null,
    val time: String? = null,
)

// -- Connect / redeem ---------------------------------------------------
// POST /connect { server_id } → { info: "<encrypted config blob>" }.
// The blob goes straight to the native tunnel — never decrypted in
// Kotlin (the AES key never leaves native code).
data class ConnectResponse(
    val info: String? = null,
)

// POST /off-code-check (form: code) → validates AND applies the gift,
// returns the updated user. 404 = invalid/expired, 409 = already used,
// 410 = capacity exhausted.
data class RedeemResponse(
    @SerializedName("auth_user") val authUser: AuthUser? = null,
    val message: String? = null,
)

// GET /api/v2/invite/mine → the caller's own invite code, or null when the
// panel has not issued one yet. Invite codes are SEPARATE from gift
// codes (POST /off-code-check).
data class InviteMineResponse(
    val code: String? = null,
)

// -- Settings / notifications / ads / splash (base /api/v2) -------------
// Errors are { success:false, message }; created_at "YYYY-MM-DD HH:MM:SS".
data class SettingsResponse(
    val settings: Map<String, JsonElement>? = null,
)

data class NotificationsResponse(
    val notifications: List<NotificationItem>? = null,
    @SerializedName("unread_count") val unreadCount: Int? = null,
)

// kind: 'info' | 'dialog' | 'banner'; type is the legacy field for the
// same. button_action: 'dismiss' | 'update' | 'link'. Marking a
// dialog/banner read IS dismissing it.
data class NotificationItem(
    val id: JsonElement? = null,
    val title: String? = null,
    val body: String? = null,
    val type: String? = null,
    val kind: String? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    val read: Boolean? = null,
    @SerializedName("button_text") val buttonText: String? = null,
    @SerializedName("button_action") val buttonAction: String? = null,
    @SerializedName("action_url") val actionUrl: String? = null,
    @SerializedName("action_label") val actionLabel: String? = null,
)

data class AdsResponse(
    val slots: Map<String, AdSlot>? = null,
)

// A slot is { enabled, title, text, image, link } or null
// (disabled/empty → hidden, never an empty box).
data class AdSlot(
    val enabled: Boolean? = null,
    val title: String? = null,
    val text: String? = null,
    val image: String? = null,
    val link: String? = null,
)

data class SplashResponse(
    val setting: SplashSetting? = null,
)

// GET /api/v2/splash is PUBLIC (no auth). Version codes arrive as
// strings ("1", "1.0.0") — only the leading integer is a version code.
// maintenance_mode + maintenance_message block the app; min_version_code
// (fallback force_update_version_code) above this build's versionCode
// blocks on the forced-update screen; a newer last_version_code only
// shows a dismissible prompt. Checked AFTER auth, before the main UI —
// never before login. (Maintenance is checked on launch AND after auth.)
data class SplashSetting(
    @SerializedName("min_version_code") val minVersionCode: String? = null,
    @SerializedName("force_update_version_code") val forceUpdateVersionCode: String? = null,
    @SerializedName("last_version_code") val lastVersionCode: String? = null,
    @SerializedName("latest_version") val latestVersion: String? = null,
    @SerializedName("link_update_app") val linkUpdateApp: String? = null,
    @SerializedName("update_url") val updateUrl: String? = null,
    @SerializedName("maintenance_mode") val maintenanceMode: JsonElement? = null,
    @SerializedName("maintenance_message") val maintenanceMessage: String? = null,
    @SerializedName("suggested_server_id") val suggestedServerId: JsonElement? = null,
    val alert: String? = null,
    @SerializedName("call_me") val callMe: String? = null,
    val support: String? = null,
)

data class OkResponse(
    val ok: Boolean? = null,
)
