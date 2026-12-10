package com.meta.vpn

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import com.meta.vpn.data.ApiException
import com.meta.vpn.data.InviteSettings
import com.meta.vpn.data.MetaRepository
import com.meta.vpn.data.PreferencesStore
import com.meta.vpn.data.api.AdsResponse
import com.meta.vpn.data.api.AuthUser
import com.meta.vpn.data.api.AuthUserResponse
import com.meta.vpn.data.api.ConnectResponse
import com.meta.vpn.data.api.InviteMineResponse
import com.meta.vpn.data.api.LoginResponse
import com.meta.vpn.data.api.MessagesResponse
import com.meta.vpn.data.api.MetaApiClient
import com.meta.vpn.data.api.MetaApiService
import com.meta.vpn.data.api.NotificationsResponse
import com.meta.vpn.data.api.OkResponse
import com.meta.vpn.data.api.RedeemResponse
import com.meta.vpn.data.api.ServersResponse
import com.meta.vpn.data.api.SettingsResponse
import com.meta.vpn.data.api.SplashResponse
import com.meta.vpn.ui.profile.inviteCodeDisplay
import com.meta.vpn.ui.profile.inviteRedeemErrorMessage
import com.meta.vpn.ui.profile.inviteRewardText
import com.meta.vpn.ui.profile.inviteVisible
import com.meta.vpn.ui.settings.formatGb
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

/**
 * Unit tests for the invite-friends («دعوت دوستان») feature.
 *
 * Contract: GET api/v2/settings carries `invite_enabled` (bool) and
 * `invite_reward_gb` (GB); GET api/v2/invite/mine → { code }; POST
 * api/v2/invite-redeem (form: code) → same shape as the gift redeem.
 * Invite codes are SEPARATE from gift codes (POST off-code-check).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InviteTest {

    // -- Settings parsing (pure) -----------------------------------------
    @Test
    fun parseInviteSettings_absentKeysDefaultToDisabledZero() {
        assertEquals(InviteSettings(false, 0.0), MetaRepository.parseInviteSettings(emptyMap()))
        assertEquals(
            InviteSettings(false, 0.0),
            MetaRepository.parseInviteSettings(mapOf("auto_connect" to JsonPrimitive(true))),
        )
    }

    @Test
    fun parseInviteSettings_enabledVariants() {
        val enabled = mapOf<String, JsonElement>("invite_enabled" to JsonPrimitive(true))
        assertTrue(MetaRepository.parseInviteSettings(enabled).enabled)
        assertTrue(
            MetaRepository.parseInviteSettings(
                mapOf("invite_enabled" to JsonPrimitive(1)),
            ).enabled,
        )
        assertTrue(
            MetaRepository.parseInviteSettings(
                mapOf("invite_enabled" to JsonPrimitive("true")),
            ).enabled,
        )
        assertTrue(
            MetaRepository.parseInviteSettings(
                mapOf("invite_enabled" to JsonPrimitive("1")),
            ).enabled,
        )
        assertFalse(
            MetaRepository.parseInviteSettings(
                mapOf("invite_enabled" to JsonPrimitive(false)),
            ).enabled,
        )
        assertFalse(
            MetaRepository.parseInviteSettings(
                mapOf("invite_enabled" to JsonPrimitive(0)),
            ).enabled,
        )
    }

    @Test
    fun parseInviteSettings_rewardGbNumberAndString() {
        assertEquals(
            10.0,
            MetaRepository.parseInviteSettings(
                mapOf("invite_reward_gb" to JsonPrimitive(10)),
            ).rewardGb,
            0.0,
        )
        assertEquals(
            12.5,
            MetaRepository.parseInviteSettings(
                mapOf("invite_reward_gb" to JsonPrimitive("12.5")),
            ).rewardGb,
            0.0,
        )
        assertEquals(
            0.0,
            MetaRepository.parseInviteSettings(
                mapOf("invite_reward_gb" to JsonPrimitive("not a number")),
            ).rewardGb,
            0.0,
        )
    }

    // -- Profile section state (pure) --------------------------------------
    @Test
    fun inviteVisible_onlyWhenEnabledIsConfirmedTrue() {
        assertTrue(inviteVisible(true))
        // Unknown/loading (null) must NOT flash the section.
        assertFalse(inviteVisible(null))
        assertFalse(inviteVisible(false))
    }

    @Test
    fun inviteRewardText_usesRealRewardOrGenericLine() {
        assertEquals(
            "دریافت ${formatGb(10.0)} گیگابایت برای هر معرفی",
            inviteRewardText(10.0),
        )
        assertEquals(
            "دوستان خود را دعوت کنید و حجم هدیه بگیرید",
            inviteRewardText(0.0),
        )
    }

    @Test
    fun inviteRewardText_usesWhateverValueThePanelSets_noHardcodedNumber() {
        // Any panel value renders verbatim — never a fixed «۱۰ گیگابایت».
        assertEquals(
            "دریافت ${formatGb(25.0)} گیگابایت برای هر معرفی",
            inviteRewardText(25.0),
        )
        assertEquals(
            "دریافت ${formatGb(12.5)} گیگابایت برای هر معرفی",
            inviteRewardText(12.5),
        )
        // Unknown/absent reward (0 or negative) → generic line that
        // contains NO digit at all, Latin or Persian: no hardcoded
        // fallback number may sneak in.
        for (unknown in listOf(0.0, -1.0)) {
            val text = inviteRewardText(unknown)
            assertEquals("دوستان خود را دعوت کنید و حجم هدیه بگیرید", text)
            assertTrue(text.none { it.isDigit() })
        }
    }

    @Test
    fun inviteCodeDisplay_neverFakesACode() {
        assertEquals("META-ABC123", inviteCodeDisplay("META-ABC123", false))
        assertEquals("در حال دریافت…", inviteCodeDisplay(null, true))
        // No code and not loading → empty (the UI shows retry).
        assertEquals("", inviteCodeDisplay(null, false))
        assertEquals("", inviteCodeDisplay("", false))
    }

    @Test
    fun inviteRedeemErrorMessage_byStatus() {
        assertEquals(
            "کد دعوت نامعتبر است یا منقضی شده است",
            inviteRedeemErrorMessage(404, "http_error"),
        )
        assertEquals(
            "شما قبلاً از این کد دعوت استفاده کرده‌اید",
            inviteRedeemErrorMessage(409, "http_error"),
        )
        assertEquals(
            "ظرفیت استفاده از این کد دعوت به پایان رسیده است",
            inviteRedeemErrorMessage(410, "http_error"),
        )
        assertEquals(
            "به سرور متصل نشد؛ اینترنت را بررسی کنید",
            inviteRedeemErrorMessage(0, "network"),
        )
        assertEquals("ثبت کد ناموفق بود", inviteRedeemErrorMessage(500, "http_error"))
    }

    // -- Repository (fake service) -----------------------------------------
    private class FakeInviteService(
        var settings: Map<String, JsonElement> = emptyMap(),
        var myCode: String? = "META-ABC123",
        var redeemBehavior: () -> Response<RedeemResponse> = {
            Response.success(RedeemResponse(AuthUser(username = "app_test"), "کد دعوت با موفقیت ثبت شد"))
        },
    ) : MetaApiService {
        override suspend fun login(body: Map<String, Any?>): Response<LoginResponse> = TODO()
        override suspend fun authUser(): Response<AuthUserResponse> = TODO()
        override suspend fun logout(): Response<OkResponse> = TODO()
        override suspend fun servers(): Response<ServersResponse> = TODO()
        override suspend fun messages(): Response<MessagesResponse> = TODO()
        override suspend fun connect(body: Map<String, Any?>): Response<ConnectResponse> = TODO()
        override suspend fun redeem(code: String): Response<RedeemResponse> = TODO()
        override suspend fun inviteMine(): Response<InviteMineResponse> =
            Response.success(InviteMineResponse(myCode))
        override suspend fun redeemInvite(code: String): Response<RedeemResponse> = redeemBehavior()
        override suspend fun fetchSettings(): Response<SettingsResponse> =
            Response.success(SettingsResponse(settings))
        override suspend fun pushSettings(patch: Map<String, Any?>): Response<SettingsResponse> = TODO()
        override suspend fun fetchNotifications(): Response<NotificationsResponse> = TODO()
        override suspend fun markNotificationRead(id: String): Response<OkResponse> = TODO()
        override suspend fun fetchAds(): Response<AdsResponse> = TODO()
        override suspend fun postFcmToken(body: Map<String, Any?>): Response<OkResponse> = TODO()
        override suspend fun changePassword(
            currentPassword: String,
            newPassword: String,
        ): Response<OkResponse> = TODO()
        override suspend fun fetchSplash(): Response<SplashResponse> = TODO()
    }

    private fun repository(service: MetaApiService): MetaRepository {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesStore(ctx)
        return MetaRepository(MetaApiClient(prefs), prefs, service)
    }

    @Test
    fun fetchInviteSettings_readsKeysFromSettingsMap() = runTest {
        val repo = repository(
            FakeInviteService(
                settings = mapOf(
                    "invite_enabled" to JsonPrimitive(true),
                    "invite_reward_gb" to JsonPrimitive(10),
                ),
            ),
        )
        assertEquals(InviteSettings(true, 10.0), repo.fetchInviteSettings())
    }

    @Test
    fun fetchInviteSettings_defaultsWhenKeysAbsent() = runTest {
        val repo = repository(FakeInviteService(settings = emptyMap()))
        assertEquals(InviteSettings(false, 0.0), repo.fetchInviteSettings())
    }

    @Test
    fun fetchMyInviteCode_returnsCodeAndNull() = runTest {
        assertEquals("META-ABC123", repository(FakeInviteService()).fetchMyInviteCode())
        assertNull(repository(FakeInviteService(myCode = null)).fetchMyInviteCode())
    }

    @Test
    fun redeemInvite_successReturnsResponse() = runTest {
        val repo = repository(FakeInviteService())
        val response = repo.redeemInvite("FRIEND-1")
        assertEquals("app_test", response.authUser?.username)
        assertEquals("کد دعوت با موفقیت ثبت شد", response.message)
    }

    @Test
    fun redeemInvite_errorSurfacesStatus() = runTest {
        val repo = repository(
            FakeInviteService(
                redeemBehavior = {
                    Response.error(
                        404,
                        """{"code":"not_found","message":"کد دعوت نامعتبر است"}"""
                            .toResponseBody("application/json".toMediaType()),
                    )
                },
            ),
        )
        try {
            repo.redeemInvite("BAD-CODE")
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(404, e.status)
        }
    }
}
