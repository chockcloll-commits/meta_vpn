package com.meta.vpn.ui.home

import java.util.Locale

/**
 * Pure formatting + error mapping for the Home (and Login error) screens.
 * No Android dependencies, so these are covered by plain JVM unit tests
 * (see LoginHomeTest). All UI numbers use Persian digits; technical
 * values (units B/s, KB/s, MB/s, the `ms` suffix) stay Latin, per SPEC §0.
 *
 * Speed display is COMPACT units only (SPEC §2.3, bug-4 rule): the web
 * UI's long form (`۳۶.۶ کیلوبایت/ثانیه`) overflowed the server-card chip
 * and clipped the server name — never reproduce it here.
 */

private val FA_DIGITS = "۰۱۲۳۴۵۶۷۸۹".toCharArray()

/** Latin digits → Persian digits, everything else untouched. */
fun toFa(input: String): String = buildString(input.length) {
    for (c in input) append(if (c in '0'..'9') FA_DIGITS[c - '0'] else c)
}

fun toFa(value: Long): String = toFa(value.toString())

/** `HH:MM:SS`, Persian digits, e.g. `۰۰:۰۱:۰۱`. */
fun formatTimer(totalSeconds: Long): String {
    val s = totalSeconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return toFa("%02d:%02d:%02d".format(Locale.US, h, m, sec))
}

/**
 * Compact speed: `< 1024` → `N B/s` (integer); `< 1 MiB` → `X.X KB/s`;
 * else `X.X MB/s`. One decimal, Persian digits.
 */
fun formatSpeedCompact(bytesPerSec: Long): String {
    val b = bytesPerSec.coerceAtLeast(0)
    return when {
        b < 1024 -> "${toFa(b)} B/s"
        b < 1024 * 1024 -> "${toFa("%.1f".format(Locale.US, b / 1024.0))} KB/s"
        else -> "${toFa("%.1f".format(Locale.US, b / (1024.0 * 1024.0)))} MB/s"
    }
}

/** Home server-card chip while connected: `↓ {down} ↑ {up}`. */
fun formatSpeedPair(downBytesPerSec: Long, upBytesPerSec: Long): String =
    "↓ ${formatSpeedCompact(downBytesPerSec)} ↑ ${formatSpeedCompact(upBytesPerSec)}"

/** Measured ping line under a server name: `160ms`, Latin digits
 * (Arshia's reference 2026-12-13 — no «پینگ» word). */
fun formatPingLine(ms: Long): String = "${ms}ms"

/** Signal bars (1..4) for a measured ping: lower is better. */
fun pingBars(ms: Long): Int = when {
    ms <= 100 -> 4
    ms <= 200 -> 3
    ms <= 350 -> 2
    else -> 1
}

/**
 * Days from [today] until the subscription [expiryDate] (panel
 * `expiry_date`, usually `YYYY-MM-DD` or `YYYY-MM-DD HH:MM:SS`; a
 * full ISO instant is also accepted). Null when there is no expiry
 * date or it cannot be parsed — the banner stays hidden then, never
 * a fake number. Negative = already expired.
 */
fun daysUntilExpiry(expiryDate: String?, today: java.time.LocalDate = java.time.LocalDate.now()): Int? {
    val raw = expiryDate?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val expiry: java.time.LocalDate = try {
        java.time.LocalDate.parse(raw.take(10))
    } catch (_: Exception) {
        try {
            java.time.Instant.parse(raw).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        } catch (_: Exception) {
            return null
        }
    }
    return (expiry.toEpochDay() - today.toEpochDay()).toInt()
}

/** The expiry banner shows only when expiry is within 3 days (expired included). */
fun shouldShowExpiryBanner(daysRemaining: Int?): Boolean =
    daysRemaining != null && daysRemaining <= 3

/** Banner text for a real remaining-days value (Persian digits). */
fun expiryBannerText(daysRemaining: Int): String = when {
    daysRemaining < 0 -> "اشتراکت تموم شده"
    daysRemaining == 0 -> "اشتراکت امروز تموم می‌شه"
    daysRemaining == 1 -> "اشتراکت فردا تموم می‌شه"
    else -> "اشتراکت ${toFa(daysRemaining.toLong())} روز دیگه تموم می‌شه"
}

/**
 * Ripple-ring animation math (Home power button, perf 2026-12-09).
 * One global progress float (0..1 over a 2400 ms cycle) drives all
 * three rings; ring [index] (0..2) is staggered by `index * 800` ms,
 * exactly like the old per-ring `delayMillis`. Pure functions so the
 * phase/scale math is unit-testable (see LoginHomeTest).
 */
fun rippleRingPhase(progress: Float, index: Int): Float {
    val elapsedMs = progress * 2400f - index * 800f
    return ((elapsedMs % 2400f) + 2400f) % 2400f / 2400f
}

/** Ring scale at [phase]: starts at (192 + 48·index)/288, grows to 1. */
fun rippleRingScale(phase: Float, index: Int): Float {
    val startScale = (192f + index * 48f) / 288f
    return startScale + (1f - startScale) * phase
}

/** Server display name: `{Country} – {label}` (en dash, SPEC §2.3). */
fun serverDisplayName(countryName: String, label: String): String =
    if (countryName.isBlank()) label else "$countryName – $label"

/**
 * Login error mapping (SPEC §3.10): panel `code` → exact Persian string.
 * `serverMessage` is used only for unlisted codes.
 */
fun loginErrorMessage(code: String, serverMessage: String?): String = when (code) {
    "device_locked" -> "این اکانت در دستگاه دیگری فعال است"
    "auth_failed" -> "نام کاربری یا رمز عبور اشتباه است"
    "network" -> "به سرور متصل نشد؛ اینترنت را بررسی کنید"
    else -> serverMessage?.takeIf { it.isNotBlank() } ?: "ورود ناموفق بود"
}

/**
 * Connect error mapping (SPEC §2.3.1 step 6 + §4.10). Bridge messages are
 * surfaced verbatim (SPEC §8.2 — do not invent Persian translations for
 * the native English strings).
 */
fun connectErrorMessage(code: String, bridgeMessage: String?): String = when (code) {
    "vpn_permission_required" -> "برای اتصال، اجازهٔ VPN را در پنجرهٔ سیستم تأیید کنید"
    "network" -> "به سرور متصل نشد؛ اینترنت را بررسی کنید"
    "no_native" -> "تنظیمات اتصال دریافت شد؛ تونل فقط در اپ اندروید کار می‌کند"
    else -> bridgeMessage?.takeIf { it.isNotBlank() } ?: "اتصال ناموفق بود؛ دوباره تلاش کنید"
}
