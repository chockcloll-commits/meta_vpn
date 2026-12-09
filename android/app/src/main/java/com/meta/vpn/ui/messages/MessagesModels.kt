package com.meta.vpn.ui.messages

import com.google.gson.JsonElement
import com.meta.vpn.data.api.NotificationItem

/**
 * Inbox domain model (SPEC §2.7.1, §5.4). The panel's notification
 * rows are normalised here once — kind from `kind` (legacy `type`
 * fallback), unknown kinds → `info`; empty title → «پیام سرور»;
 * `created_at` → "YYYY-MM-DD HH:MM" in Persian digits.
 *
 * Pure functions, unit-tested in MessagesModelsTest.
 */
enum class NotificationKind {
    INFO, DIALOG, BANNER;

    /** Inbox kind badge label (SPEC §5.4). */
    fun labelFa(): String = when (this) {
        INFO -> "پیام"
        DIALOG -> "دیالوگ"
        BANNER -> "بنر"
    }
}

data class InboxItem(
    val id: String,
    val title: String,
    val body: String,
    val kind: NotificationKind,
    /** Dialog action button text (fallback «باشه» is applied at render time). */
    val buttonText: String,
    /** `dismiss` | `update` | `link` (anything else behaves as `dismiss`). */
    val buttonAction: String,
    val actionUrl: String,
    val actionLabel: String,
    /** "YYYY-MM-DD HH:MM", Persian digits, rendered LTR. */
    val dateText: String,
    val read: Boolean,
)

/** Panel ids arrive as strings or numbers — read either leniently. */
fun JsonElement?.asIdString(): String? {
    if (this == null || isJsonNull || !isJsonPrimitive) return null
    return try {
        asJsonPrimitive.asString
    } catch (_: Exception) {
        null
    }
}

fun normalizeNotification(item: NotificationItem): InboxItem {
    val rawKind = (item.kind ?: item.type).orEmpty().trim().lowercase()
    val kind = when (rawKind) {
        "dialog" -> NotificationKind.DIALOG
        "banner" -> NotificationKind.BANNER
        else -> NotificationKind.INFO
    }
    return InboxItem(
        id = item.id.asIdString().orEmpty(),
        title = item.title?.takeIf { it.isNotBlank() } ?: "پیام سرور",
        body = item.body.orEmpty(),
        kind = kind,
        buttonText = item.buttonText.orEmpty(),
        buttonAction = item.buttonAction?.trim()?.lowercase().orEmpty().ifEmpty { "dismiss" },
        actionUrl = item.actionUrl.orEmpty(),
        actionLabel = item.actionLabel.orEmpty(),
        dateText = formatNotificationDate(item.createdAt),
        read = item.read == true,
    )
}

/** Newest unread dialog first (the inbox list is newest-first from the panel). */
fun newestUnreadDialog(items: List<InboxItem>): InboxItem? =
    items.firstOrNull { it.kind == NotificationKind.DIALOG && !it.read }

/**
 * Home banner selection (SPEC §2.7.3): an inbox tap pins that banner
 * (`overrideId`) so it shows even after the tap marked it read;
 * otherwise the newest unread banner wins; null when there is none.
 */
fun selectBanner(items: List<InboxItem>, overrideId: String?): InboxItem? {
    if (!overrideId.isNullOrEmpty()) {
        items.firstOrNull { it.id == overrideId }?.let { return it }
    }
    return items.firstOrNull { it.kind == NotificationKind.BANNER && !it.read }
}
