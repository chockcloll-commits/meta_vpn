package com.meta.vpn.ui.profile

import com.meta.vpn.data.api.AuthUser
import com.meta.vpn.ui.settings.formatDays
import com.meta.vpn.ui.settings.formatGb
import com.meta.vpn.ui.settings.toFa

/**
 * Pure plan / volume display rules for the Profile screen (SPEC §2.6 +
 * §5.2). No Android dependencies — covered by plain JVM unit tests.
 *
 * Unlimited = `is_unlimited == true` OR (`total_quota_gb == null` AND
 * `remaining_gb == null`). Unlimited shows `نامحدود`, never a GB number,
 * never a bar, never a `0 GB` cap. A metered user with `remaining_gb = 0`
 * is a real `0` — shown, never treated as unlimited.
 */

/** Unlimited per SPEC §5.2 (null profile → not unlimited). */
fun isUnlimited(profile: AuthUser?): Boolean =
    profile != null &&
        (profile.isUnlimited == true ||
            (profile.totalQuotaGb == null && profile.remainingGb == null))

/** Status chip: the `plan_type` when logged in (fallback `وارد شده‌اید`); `مهمان` when logged out. */
fun statusChipText(profile: AuthUser?, loggedIn: Boolean): String =
    if (!loggedIn) "مهمان" else profile?.planType?.takeIf { it.isNotBlank() } ?: "وارد شده‌اید"

/**
 * Login / activation button visibility: shown ONLY when logged out.
 * When logged in it must not appear at all (logout lives in Settings
 * and is never duplicated here). Bug: the button used to render
 * unconditionally next to the subscription row, so a logged-in user
 * (e.g. STARTER, 29 days left) still saw «ورود / فعال‌سازی».
 */
fun showLoginButton(loggedIn: Boolean): Boolean = !loggedIn

/** Subscription row text (SPEC §2.6). */
fun planText(profile: AuthUser?, loggedIn: Boolean): String {
    if (!loggedIn) return "هنوز اشتراکی ثبت نشده است"
    if (profile == null) return "اشتراک شما پس از اتصال به سرور متا فعال می‌شود"
    val plan = profile.planType.orEmpty()
    val days = formatDays(profile.remainingDays)
    return if (isUnlimited(profile)) {
        // plan_type may be empty — the leading " — " is kept as-is.
        "$plan — نامحدود، $days روز مانده"
    } else {
        "$plan — ${formatGb(profile.remainingGb ?: 0.0)} گیگابایت، $days روز مانده"
    }
}

/** Usage-bar fill fraction, clamped 0–100% (metered only; 0 for unlimited). */
fun usageFraction(profile: AuthUser?): Float {
    if (profile == null || isUnlimited(profile)) return 0f
    val quota = profile.totalQuotaGb ?: return 0f
    if (quota <= 0) return 0f
    val used = profile.usedGb ?: 0.0
    return (used / quota).toFloat().coerceIn(0f, 1f)
}

/** Usage-bar text (metered) or `نامحدود` (unlimited); null when no profile. */
fun usageBarText(profile: AuthUser?): String? {
    if (profile == null) return null
    if (isUnlimited(profile)) return "نامحدود"
    return "${formatGb(profile.usedGb ?: 0.0)} از ${formatGb(profile.totalQuotaGb ?: 0.0)} گیگابایت مصرف شده"
}

/** Mini-stat «مصرف این دوره» — `—` when logged out. */
fun usedThisPeriodText(profile: AuthUser?, loggedIn: Boolean): String =
    if (!loggedIn) "—" else "${formatGb(profile?.usedGb ?: 0.0)} گیگابایت"

/** Mini-stat «دستگاه‌ها» — `—` when logged out. */
fun devicesText(profile: AuthUser?, loggedIn: Boolean): String =
    if (!loggedIn) "—" else "${toFa(profile?.activeDevices ?: 0)} از ${toFa(profile?.maxDevices ?: 0)}"

/** Avatar letter: first char of the username, `م` when logged out/empty. */
fun avatarLetter(username: String?): String {
    val first = username?.firstOrNull()
    return if (first == null) "م" else first.toString()
}

/**
 * Recomputes `used_gb` live from a tunnel `remainingGb` report
 * (SPEC §2.3.4): `used = total_quota_gb − remainingGb`, rounded to 4
 * decimals. Only for metered plans; unlimited never receives a number.
 */
fun withLiveRemaining(profile: AuthUser?, remainingGb: Double?): AuthUser? {
    if (profile == null || remainingGb == null || isUnlimited(profile)) return profile
    val total = profile.totalQuotaGb ?: return profile
    val used = Math.round((total - remainingGb) * 10_000.0) / 10_000.0
    return profile.copy(remainingGb = remainingGb, usedGb = maxOf(0.0, used))
}

/** Redeem error mapping (SPEC §3.10): HTTP status → exact Persian string. */
fun redeemErrorMessage(status: Int, code: String): String = when {
    code == "network" || status == 0 -> "به سرور متصل نشد؛ اینترنت را بررسی کنید"
    status == 404 -> "کد هدیه نامعتبر است یا منقضی شده است"
    status == 409 -> "شما قبلاً از این کد هدیه استفاده کرده‌اید"
    status == 410 -> "ظرفیت استفاده از این کد هدیه به پایان رسیده است"
    else -> "ثبت کد ناموفق بود"
}

// -- Invite friends («دعوت دوستان») ---------------------------------------
// The section is visible ONLY once the settings fetch has confirmed
// invites are enabled. `null` (still unknown/loading) and `false`
// both hide it — the section must never flash before the setting
// is known.
fun inviteVisible(inviteEnabled: Boolean?): Boolean = inviteEnabled == true

/** Banner subtitle: the real reward, or a generic line when the panel set none. */
fun inviteRewardText(rewardGb: Double): String =
    if (rewardGb > 0) "دریافت ${formatGb(rewardGb)} گیگابایت برای هر معرفی"
    else "دوستان خود را دعوت کنید و حجم هدیه بگیرید"

/** What the «کد دعوت من» row shows: the real code, a loading line, or nothing (retry). */
fun inviteCodeDisplay(code: String?, loading: Boolean): String = when {
    !code.isNullOrBlank() -> code
    loading -> "در حال دریافت…"
    else -> ""
}

/** Invite-redeem error mapping: same statuses as the gift flow, «کد دعوت» wording. */
fun inviteRedeemErrorMessage(status: Int, code: String): String = when {
    code == "network" || status == 0 -> "به سرور متصل نشد؛ اینترنت را بررسی کنید"
    status == 404 -> "کد دعوت نامعتبر است یا منقضی شده است"
    status == 409 -> "شما قبلاً از این کد دعوت استفاده کرده‌اید"
    status == 410 -> "ظرفیت استفاده از این کد دعوت به پایان رسیده است"
    else -> "ثبت کد ناموفق بود"
}
