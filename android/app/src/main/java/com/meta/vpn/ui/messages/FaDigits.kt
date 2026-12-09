package com.meta.vpn.ui.messages

/**
 * Persian-digit formatting for the Compose UI (SPEC §0: all UI numbers
 * use Persian digits ۰۱۲۳۴۵۶۷۸۹; technical values — IPs, ports, hex —
 * stay Latin). Shared by the messages / tour / update screens in this
 * round; other screen builders may import it from here until a common
 * ui/common home is agreed at merge time.
 */
private const val FA_DIGITS = "۰۱۲۳۴۵۶۷۸۹"

/** Replaces every ASCII digit with its Persian digit; leaves the rest untouched. */
fun String.toFaDigits(): String {
    if (none { it in '0'..'9' }) return this
    return buildString(length) {
        for (c in this@toFaDigits) {
            append(if (c in '0'..'9') FA_DIGITS[c - '0'] else c)
        }
    }
}

fun Int.toFaDigits(): String = toString().toFaDigits()

/**
 * Notification date from the panel's `created_at` ("YYYY-MM-DD
 * HH:MM:SS") → "YYYY-MM-DD HH:MM" in Persian digits, rendered
 * `dir="ltr"` (SPEC §5.4). Empty when the panel sent nothing.
 */
fun formatNotificationDate(createdAt: String?): String {
    if (createdAt.isNullOrBlank()) return ""
    return createdAt.trim().take(16).toFaDigits()
}
