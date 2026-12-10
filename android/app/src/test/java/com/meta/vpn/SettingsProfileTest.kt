package com.meta.vpn

import com.meta.vpn.data.api.AuthUser
import com.meta.vpn.ui.color.SHADE_STOPS
import com.meta.vpn.ui.profile.avatarLetter
import com.meta.vpn.ui.profile.devicesText
import com.meta.vpn.ui.profile.isUnlimited
import com.meta.vpn.ui.profile.planText
import com.meta.vpn.ui.profile.redeemErrorMessage
import com.meta.vpn.ui.profile.showLoginButton
import com.meta.vpn.ui.profile.statusChipText
import com.meta.vpn.ui.profile.usageBarText
import com.meta.vpn.ui.profile.usageFraction
import com.meta.vpn.ui.profile.usedThisPeriodText
import com.meta.vpn.ui.profile.withLiveRemaining
import com.meta.vpn.ui.settings.SettingsViewModel
import com.meta.vpn.ui.settings.formatDays
import com.meta.vpn.ui.settings.formatGb
import com.meta.vpn.ui.settings.toFa
import com.meta.vpn.ui.splittunnel.SplitTunnelViewModel
import com.meta.vpn.ui.theme.deriveCustomAccent
import com.meta.vpn.ui.theme.hsvToColor
import com.meta.vpn.ui.theme.toHex
import com.meta.vpn.ui.theme.toHsv
import com.meta.vpn.ui.theme.toMetaColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the Settings / Profile / colour-picker / split-tunnel
 * screens' pure logic (formatting, plan rules, error mapping, JSON
 * helpers, custom-colour derivation). The ViewModels themselves depend
 * on the Android runtime (DataStore, Retrofit, MetaVpnService), so they
 * are verified through the CI debug build + a real device, not here.
 *
 * NOTE: the decimal separator stays the Latin `.` (SPEC §0), so the
 * expected strings below are built with [toFa] over ASCII decimals.
 */
class SettingsProfileTest {

    // -- Persian digits / GB formatting (SPEC §0, §5.2) -----------------
    @Test
    fun toFa_convertsLatinDigitsOnly() {
        assertEquals("۳۰ گیگابایت", toFa("30 گیگابایت"))
        assertEquals("نسخه ۱.۰", toFa("نسخه 1.0"))
        assertEquals("۱۲:۳۴", toFa("12:34"))
    }

    @Test
    fun formatGb_wholeNumbersHaveNoDecimal() {
        assertEquals(toFa("30"), formatGb(30.0))
        assertEquals(toFa("0"), formatGb(0.0))
        assertEquals(toFa("120"), formatGb(120.0))
    }

    @Test
    fun formatGb_trimsTrailingZeroes() {
        assertEquals(toFa("12.5"), formatGb(12.5))
        assertEquals(toFa("36.6"), formatGb(36.6))
        assertEquals(toFa("0.25"), formatGb(0.25))
    }

    @Test
    fun formatDays_rendersWholeDays() {
        assertEquals(toFa("7"), formatDays(7.0))
        assertEquals(toFa("0"), formatDays(null))
    }

    // -- Plan / volume rules (SPEC §5.2) --------------------------------
    private fun metered(
        remaining: Double? = 12.5,
        total: Double? = 30.0,
        used: Double? = 17.5,
        days: Double? = 7.0,
        plan: String? = "ماهانه",
    ) = AuthUser(
        username = "app_test",
        planType = plan,
        remainingGb = remaining,
        totalQuotaGb = total,
        usedGb = used,
        isUnlimited = false,
        remainingDays = days,
        activeDevices = 1,
        maxDevices = 2,
    )

    private fun unlimited(plan: String? = "نامحدود") = AuthUser(
        username = "app_test",
        planType = plan,
        remainingGb = null,
        totalQuotaGb = null,
        usedGb = 5.0,
        isUnlimited = true,
        remainingDays = 30.0,
        activeDevices = 1,
        maxDevices = 2,
    )

    @Test
    fun isUnlimited_flagOrBothNullQuotas() {
        assertTrue(isUnlimited(unlimited()))
        assertTrue(isUnlimited(metered(remaining = null, total = null)))
        assertFalse(isUnlimited(metered()))
        // A metered user with 0 GB left is a real 0 — NOT unlimited.
        assertFalse(isUnlimited(metered(remaining = 0.0, total = 30.0, used = 30.0)))
        assertFalse(isUnlimited(null))
    }

    @Test
    fun planText_metered() {
        val expected = "ماهانه — ${toFa("12.5")} گیگابایت، ${toFa("7")} روز مانده"
        assertEquals(expected, planText(metered(), true))
    }

    @Test
    fun planText_unlimitedNeverShowsGb() {
        assertEquals("نامحدود — نامحدود، ${toFa("30")} روز مانده", planText(unlimited(), true))
        assertFalse(planText(unlimited(), true).contains("گیگابایت"))
    }

    @Test
    fun planText_emptyPlanTypeKeepsLeadingDash() {
        val expected = " — نامحدود، ${toFa("30")} روز مانده"
        assertEquals(expected, planText(unlimited(plan = ""), true))
        assertEquals(expected, planText(unlimited(plan = null), true))
    }

    @Test
    fun planText_loggedOutAndNoProfile() {
        assertEquals("هنوز اشتراکی ثبت نشده است", planText(null, false))
        assertEquals("اشتراک شما پس از اتصال به سرور متا فعال می‌شود", planText(null, true))
    }

    @Test
    fun statusChip_planTypeOrFallbacks() {
        assertEquals("ماهانه", statusChipText(metered(), true))
        assertEquals("وارد شده‌اید", statusChipText(metered(plan = null), true))
        assertEquals("مهمان", statusChipText(null, false))
    }

    // Login button visibility: the «ورود / فعال‌سازی» button next to the
    // subscription row must appear ONLY when logged out. A logged-in user
    // (e.g. STARTER, 29 days left) must never see it.
    @Test
    fun showLoginButton_hiddenWhenLoggedIn_shownWhenLoggedOut() {
        assertFalse(showLoginButton(true))
        assertTrue(showLoginButton(false))
    }

    @Test
    fun usageFraction_clampedAndUnlimitedIsZero() {
        assertEquals(17.5f / 30f, usageFraction(metered()), 0.001f)
        assertEquals(0f, usageFraction(unlimited()), 0.001f)
        assertEquals(1f, usageFraction(metered(remaining = 0.0, total = 30.0, used = 45.0)), 0.001f)
        assertEquals(0f, usageFraction(null), 0.001f)
        assertEquals(0f, usageFraction(metered(total = 0.0)), 0.001f)
    }

    @Test
    fun usageBarText_meteredAndUnlimited() {
        val expected = "${toFa("17.5")} از ${toFa("30")} گیگابایت مصرف شده"
        assertEquals(expected, usageBarText(metered()))
        assertEquals("نامحدود", usageBarText(unlimited()))
        assertNull(usageBarText(null))
    }

    @Test
    fun miniStats_loggedOutShowsDash() {
        assertEquals("—", usedThisPeriodText(null, false))
        assertEquals("—", devicesText(null, false))
        assertEquals("${toFa("17.5")} گیگابایت", usedThisPeriodText(metered(), true))
        assertEquals("${toFa("1")} از ${toFa("2")}", devicesText(metered(), true))
    }

    @Test
    fun avatarLetter_firstCharOrMeem() {
        assertEquals("a", avatarLetter("app_test"))
        assertEquals("م", avatarLetter(null))
        assertEquals("م", avatarLetter(""))
    }

    @Test
    fun withLiveRemaining_recomputesUsedForMeteredOnly() {
        val updated = withLiveRemaining(metered(), 10.0)
        assertEquals(10.0, updated?.remainingGb ?: -1.0, 0.0001)
        assertEquals(20.0, updated?.usedGb ?: -1.0, 0.0001)
        // Unlimited never receives a number.
        assertEquals(unlimited(), withLiveRemaining(unlimited(), 10.0))
        // Null remaining leaves the profile untouched.
        assertEquals(metered(), withLiveRemaining(metered(), null))
    }

    @Test
    fun redeemErrorMessage_byStatus() {
        assertEquals("کد هدیه نامعتبر است یا منقضی شده است", redeemErrorMessage(404, "http_error"))
        assertEquals("شما قبلاً از این کد هدیه استفاده کرده‌اید", redeemErrorMessage(409, "http_error"))
        assertEquals("ظرفیت استفاده از این کد هدیه به پایان رسیده است", redeemErrorMessage(410, "http_error"))
        assertEquals("به سرور متصل نشد؛ اینترنت را بررسی کنید", redeemErrorMessage(0, "network"))
        assertEquals("ثبت کد ناموفق بود", redeemErrorMessage(500, "http_error"))
    }

    // -- Pending-settings + bypass-list JSON helpers ----------------------
    @Test
    fun mergePendingPatch_keepsEarlierKeys() {
        val merged = SettingsViewModel.mergePendingPatch(
            """{"adblock":true}""", mapOf("direct_ir" to false),
        )
        assertTrue(merged.contains("\"adblock\":true"))
        assertTrue(merged.contains("\"direct_ir\":false"))
        val fresh = SettingsViewModel.mergePendingPatch(null, mapOf("kill_switch" to true))
        assertTrue(fresh.contains("\"kill_switch\":true"))
    }

    @Test
    fun removePendingKey_dropsOnlyThatKey() {
        // A successful POST for one toggle must not discard other
        // unsynced keys queued in the same pending patch.
        val kept = SettingsViewModel.removePendingKey(
            """{"adblock":true,"direct_ir":false}""", "adblock",
        )
        assertTrue(kept!!.contains("\"direct_ir\":false"))
        assertFalse(kept.contains("adblock"))
        // Last key out clears the store (null, not an empty "{}").
        assertNull(
            SettingsViewModel.removePendingKey("""{"adblock":true}""", "adblock"),
        )
        assertNull(SettingsViewModel.removePendingKey(null, "adblock"))
        assertNull(SettingsViewModel.removePendingKey("not json", "adblock"))
    }

    @Test
    fun splitBypassJson_roundTrip() {
        val pkgs = listOf("com.bank.app", "com.example.ir")
        val json = SplitTunnelViewModel.buildPackageJson(pkgs)
        assertEquals(pkgs, SplitTunnelViewModel.parsePackageList(json))
        assertEquals(emptyList<String>(), SplitTunnelViewModel.parsePackageList(null))
        assertEquals(emptyList<String>(), SplitTunnelViewModel.parsePackageList("not json"))
    }

    // -- Custom colour derivation (SPEC §5.3, bug-26 rule) ----------------
    @Test
    fun deriveCustomAccent_containerIsExactPick() {
        val (light, dark) = deriveCustomAccent("#3B82F6")
        assertEquals("#3b82f6", light.primaryContainer.toHex())
        assertEquals("#3b82f6", dark.primaryContainer.toHex())
        // Full strength: the derived primaries are NOT the mint ones.
        assertFalse(light.primary.toHex() == "#006c4c")
        assertFalse(dark.primary.toHex() == "#5fd6ae")
    }

    @Test
    fun hsv_roundTrip() {
        val hsv = "#F97316".toMetaColor().toHsv()
        assertEquals("#f97316", hsvToColor(hsv.h, hsv.s, hsv.v).toHex())
    }

    @Test
    fun shadeStops_areFiveOrderedStops() {
        assertEquals(5, SHADE_STOPS.size)
        assertEquals(0.85f, SHADE_STOPS[0].first, 0.001f)
        assertEquals(0.35f, SHADE_STOPS[0].second, 0.001f)
    }
}
