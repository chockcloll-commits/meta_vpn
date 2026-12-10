package com.meta.vpn

import com.meta.vpn.ui.home.daysUntilExpiry
import com.meta.vpn.ui.home.expiryBannerText
import com.meta.vpn.ui.home.formatPingChip
import com.meta.vpn.ui.home.shouldShowExpiryBanner
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the Home subscription-expiry banner logic
 * (ui/home/HomeFormat.kt) — pure JVM, no Android. The banner shows
 * ONLY when `expiry_date` is within 3 days, with the REAL days
 * remaining; no expiry / far off / unparseable → hidden, never a
 * fake banner.
 */
class HomeExpiryTest {

    private val today = LocalDate.of(2026, 12, 10)

    // -- daysUntilExpiry -----------------------------------------------------

    @Test
    fun daysUntilExpiry_countsDateOnly() {
        assertEquals(2, daysUntilExpiry("2026-12-12", today))
    }

    @Test
    fun daysUntilExpiry_countsDatetime() {
        assertEquals(2, daysUntilExpiry("2026-12-12 23:59:59", today))
    }

    @Test
    fun daysUntilExpiry_todayIsZero() {
        assertEquals(0, daysUntilExpiry("2026-12-10", today))
    }

    @Test
    fun daysUntilExpiry_pastExpiryIsNegative() {
        assertEquals(-1, daysUntilExpiry("2026-12-09", today))
        assertEquals(-5, daysUntilExpiry("2026-12-05 10:00:00", today))
    }

    @Test
    fun daysUntilExpiry_farFuture() {
        assertEquals(30, daysUntilExpiry("2027-01-09", today))
    }

    @Test
    fun daysUntilExpiry_nullBlankOrGarbageIsNull() {
        assertNull(daysUntilExpiry(null, today))
        assertNull(daysUntilExpiry("", today))
        assertNull(daysUntilExpiry("   ", today))
        assertNull(daysUntilExpiry("soon", today))
        assertNull(daysUntilExpiry("12/12/2026", today))
    }

    // -- shouldShowExpiryBanner (within-3-days boundary) ---------------------

    @Test
    fun banner_showsAtThreeDays() {
        assertTrue(shouldShowExpiryBanner(3))
    }

    @Test
    fun banner_hidesAtFourDays() {
        assertFalse(shouldShowExpiryBanner(4))
    }

    @Test
    fun banner_showsTodayAndPast() {
        assertTrue(shouldShowExpiryBanner(0))
        assertTrue(shouldShowExpiryBanner(1))
        assertTrue(shouldShowExpiryBanner(-2))
    }

    @Test
    fun banner_hidesWithoutExpiry() {
        assertFalse(shouldShowExpiryBanner(null))
        assertFalse(shouldShowExpiryBanner(30))
    }

    // -- expiryBannerText ------------------------------------------------------

    @Test
    fun bannerText_showsRealDaysInPersianDigits() {
        assertEquals("اشتراکت ۲ روز دیگه تموم می‌شه", expiryBannerText(2))
        assertEquals("اشتراکت ۳ روز دیگه تموم می‌شه", expiryBannerText(3))
    }

    @Test
    fun bannerText_tomorrowAndToday() {
        assertEquals("اشتراکت فردا تموم می‌شه", expiryBannerText(1))
        assertEquals("اشتراکت امروز تموم می‌شه", expiryBannerText(0))
    }

    @Test
    fun bannerText_expired() {
        assertEquals("اشتراکت تموم شده", expiryBannerText(-1))
    }

    // -- Ping chip ---------------------------------------------------------------

    @Test
    fun pingChip_hasPersianDigitsAndLabel() {
        assertEquals("پینگ ۴۲ms", formatPingChip(42L))
    }
}
