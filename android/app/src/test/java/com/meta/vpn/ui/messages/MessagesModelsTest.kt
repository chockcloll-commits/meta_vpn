package com.meta.vpn.ui.messages

import com.google.gson.JsonPrimitive
import com.meta.vpn.data.api.NotificationItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessagesModelsTest {

    private fun item(
        id: Int = 1,
        title: String? = "سلام",
        body: String? = "متن",
        kind: String? = null,
        type: String? = null,
        createdAt: String? = "2026-12-09 00:22:49",
        read: Boolean? = false,
        buttonText: String? = "",
        buttonAction: String? = "dismiss",
        actionUrl: String? = "",
        actionLabel: String? = "",
    ) = NotificationItem(
        id = JsonPrimitive(id),
        title = title,
        body = body,
        type = type,
        kind = kind,
        createdAt = createdAt,
        read = read,
        buttonText = buttonText,
        buttonAction = buttonAction,
        actionUrl = actionUrl,
        actionLabel = actionLabel,
    )

    @Test
    fun `normalize uses kind first, falls back to type, unknown becomes info`() {
        assertEquals(NotificationKind.DIALOG, normalizeNotification(item(kind = "dialog")).kind)
        assertEquals(NotificationKind.BANNER, normalizeNotification(item(type = "banner")).kind)
        assertEquals(NotificationKind.INFO, normalizeNotification(item(kind = "weird")).kind)
        assertEquals(NotificationKind.INFO, normalizeNotification(item()).kind)
    }

    @Test
    fun `normalize falls back to server message title and formats the date in Persian digits`() {
        val normalized = normalizeNotification(item(title = "", createdAt = "2026-12-09 00:22:49"))
        assertEquals("پیام سرور", normalized.title)
        assertEquals("۲۰۲۶-۱۲-۰۹ ۰۰:۲۲", normalized.dateText)
    }

    @Test
    fun `normalize keeps numeric ids and blank dates`() {
        val normalized = normalizeNotification(item(id = 42, createdAt = null))
        assertEquals("42", normalized.id)
        assertEquals("", normalized.dateText)
    }

    @Test
    fun `kind labels are verbatim Persian`() {
        assertEquals("پیام", NotificationKind.INFO.labelFa())
        assertEquals("دیالوگ", NotificationKind.DIALOG.labelFa())
        assertEquals("بنر", NotificationKind.BANNER.labelFa())
    }

    @Test
    fun `newest unread dialog is the first unread dialog`() {
        val items = listOf(
            normalizeNotification(item(id = 1, kind = "dialog", read = true)),
            normalizeNotification(item(id = 2, kind = "info")),
            normalizeNotification(item(id = 3, kind = "dialog", read = false)),
            normalizeNotification(item(id = 4, kind = "dialog", read = false)),
        )
        assertEquals("3", newestUnreadDialog(items)?.id)
    }

    @Test
    fun `newest unread dialog is null when none waits`() {
        val items = listOf(normalizeNotification(item(id = 1, kind = "dialog", read = true)))
        assertNull(newestUnreadDialog(items))
    }

    @Test
    fun `banner override wins even after it was marked read`() {
        val items = listOf(
            normalizeNotification(item(id = 1, kind = "banner", read = true)),
            normalizeNotification(item(id = 2, kind = "banner", read = false)),
        )
        assertEquals("1", selectBanner(items, "1")?.id)
        assertEquals("2", selectBanner(items, null)?.id)
        assertEquals("2", selectBanner(items, "999")?.id)
    }

    @Test
    fun `no banner when none unread and no override`() {
        val items = listOf(normalizeNotification(item(id = 1, kind = "banner", read = true)))
        assertNull(selectBanner(items, null))
        assertNull(selectBanner(emptyList(), null))
    }

    @Test
    fun `toFaDigits converts ASCII digits only`() {
        assertEquals("۱۲۳", "123".toFaDigits())
        assertEquals("۲۰۲۶-۱۲-۰۹", "2026-12-09".toFaDigits())
        assertEquals("۱.۰", "1.0".toFaDigits())
        assertEquals("بدون عدد", "بدون عدد".toFaDigits())
        assertEquals("۷", 7.toFaDigits())
    }

    @Test
    fun `formatNotificationDate trims seconds and empty input`() {
        assertEquals("۲۰۲۶-۱۲-۰۹ ۰۰:۲۲", formatNotificationDate("2026-12-09 00:22:49"))
        assertEquals("", formatNotificationDate(null))
        assertEquals("", formatNotificationDate("  "))
    }
}
