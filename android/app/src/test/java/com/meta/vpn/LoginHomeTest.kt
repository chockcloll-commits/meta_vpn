package com.meta.vpn

import com.meta.vpn.ui.home.connectErrorMessage
import com.meta.vpn.ui.home.formatPingLine
import com.meta.vpn.ui.home.pingBars
import com.meta.vpn.ui.home.formatSpeedCompact
import com.meta.vpn.ui.home.formatSpeedPair
import com.meta.vpn.ui.home.formatTimer
import com.meta.vpn.ui.home.loginErrorMessage
import com.meta.vpn.ui.home.rippleRingPhase
import com.meta.vpn.ui.home.rippleRingScale
import com.meta.vpn.ui.home.serverDisplayName
import com.meta.vpn.ui.home.toFa
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for the Login + Home screens' pure logic (formatting and
 * error mapping). The ViewModels themselves depend on the Android
 * runtime (DataStore, Retrofit, MetaVpnService), so they are verified
 * through the CI debug build + a real device, not here.
 */
class LoginHomeTest {

    @Test
    fun toFa_convertsLatinDigitsOnly() {
        assertEquals("۳۶.۶ KB/s", toFa("36.6 KB/s"))
        assertEquals("۰۰:۰۱:۰۱", toFa("00:01:01"))
        assertEquals("نام کاربری", toFa("نام کاربری"))
    }

    @Test
    fun formatTimer_countsUp() {
        assertEquals("۰۰:۰۰:۰۰", formatTimer(0))
        assertEquals("۰۰:۰۱:۰۱", formatTimer(61))
        assertEquals("۰۱:۰۱:۰۱", formatTimer(3661))
        assertEquals("۰۰:۰۰:۰۰", formatTimer(-5))
    }

    @Test
    fun formatSpeedCompact_usesCompactUnitsOnly() {
        // The long web form ("کیلوبایت/ثانیه") must never appear here.
        assertEquals("۰ B/s", formatSpeedCompact(0))
        assertEquals("۵۱۲ B/s", formatSpeedCompact(512))
        assertEquals("۱.۰ KB/s", formatSpeedCompact(1024))
        assertEquals("۱.۵ KB/s", formatSpeedCompact(1536))
        assertEquals("۳۶.۶ KB/s", formatSpeedCompact(37500))
        assertEquals("۲.۴ MB/s", formatSpeedCompact(2_500_000))
    }

    @Test
    fun formatSpeedPair_matchesSpecExample() {
        assertEquals("↓ ۳۶.۶ KB/s ↑ ۸.۲ KB/s", formatSpeedPair(37500, 8400))
    }

    @Test
    fun formatPingLine_latinDigitsWithMsSuffix() {
        assertEquals("42ms", formatPingLine(42))
        assertEquals("160ms", formatPingLine(160))
    }

    @Test
    fun pingBars_reflectsMeasuredQuality() {
        assertEquals(4, pingBars(42))
        assertEquals(4, pingBars(100))
        assertEquals(3, pingBars(160))
        assertEquals(2, pingBars(300))
        assertEquals(1, pingBars(900))
    }

    @Test
    fun serverDisplayName_countryDashLabel() {
        assertEquals("آلمان – laada-ipfind", serverDisplayName("آلمان", "laada-ipfind"))
        assertEquals("laada-ipfind", serverDisplayName("", "laada-ipfind"))
    }

    @Test
    fun rippleRingPhase_matchesOldStaggeredDelays() {
        // Ring 0 starts at phase 0; ring 1 is 800 ms behind (2/3 through
        // its cycle at t=0); ring 2 is 1600 ms behind (1/3 through).
        assertEquals(0f, rippleRingPhase(0f, 0), 0.001f)
        assertEquals(2f / 3f, rippleRingPhase(0f, 1), 0.001f)
        assertEquals(1f / 3f, rippleRingPhase(0f, 2), 0.001f)
        // Half a cycle in: ring 0 at 0.5, ring 1 wrapped to 1/6.
        assertEquals(0.5f, rippleRingPhase(0.5f, 0), 0.001f)
        assertEquals(1f / 6f, rippleRingPhase(0.5f, 1), 0.001f)
        // A full cycle wraps back to the start.
        assertEquals(0f, rippleRingPhase(1f, 0), 0.001f)
    }

    @Test
    fun rippleRingScale_growsFromStartSizeToFull() {
        assertEquals(192f / 288f, rippleRingScale(0f, 0), 0.001f)
        assertEquals(240f / 288f, rippleRingScale(0f, 1), 0.001f)
        assertEquals(1f, rippleRingScale(0f, 2), 0.001f)
        assertEquals(1f, rippleRingScale(1f, 0), 0.001f)
        assertEquals(1f, rippleRingScale(1f, 2), 0.001f)
    }

    @Test
    fun loginErrorMessage_mapsPanelCodes() {
        assertEquals(
            "این اکانت در دستگاه دیگری فعال است",
            loginErrorMessage("device_locked", null),
        )
        assertEquals(
            "نام کاربری یا رمز عبور اشتباه است",
            loginErrorMessage("auth_failed", null),
        )
        assertEquals(
            "به سرور متصل نشد؛ اینترنت را بررسی کنید",
            loginErrorMessage("network", null),
        )
        assertEquals("پیام سرور", loginErrorMessage("something_else", "پیام سرور"))
        assertEquals("ورود ناموفق بود", loginErrorMessage("something_else", null))
        assertEquals("ورود ناموفق بود", loginErrorMessage("something_else", "  "))
    }

    @Test
    fun connectErrorMessage_mapsBridgeCodes() {
        assertEquals(
            "برای اتصال، اجازهٔ VPN را در پنجرهٔ سیستم تأیید کنید",
            connectErrorMessage("vpn_permission_required", null),
        )
        assertEquals(
            "به سرور متصل نشد؛ اینترنت را بررسی کنید",
            connectErrorMessage("network", null),
        )
        assertEquals(
            "تنظیمات اتصال دریافت شد؛ تونل فقط در اپ اندروید کار می‌کند",
            connectErrorMessage("no_native", null),
        )
        // Bridge messages surface verbatim (SPEC §8.2).
        assertEquals(
            "Timed out waiting for the tunnel to come up",
            connectErrorMessage("connect_timeout", "Timed out waiting for the tunnel to come up"),
        )
        assertEquals(
            "اتصال ناموفق بود؛ دوباره تلاش کنید",
            connectErrorMessage("connect_failed", null),
        )
    }
}
