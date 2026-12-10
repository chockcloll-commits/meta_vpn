package com.meta.vpn.data.api

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

/**
 * Panel API — Retrofit service, same endpoints/contract as www/app.js.
 * Every call returns Response<T> so the repository can map HTTP errors
 * to ApiException { code, status, message } exactly like api.request()
 * in app.js (retried once on network failure there — same here).
 *
 * Auth: the OkHttp interceptor in MetaApiClient adds
 * `Authorization: Bearer <JWT>` to every call EXCEPT the public
 * /api/v2/splash. device_info is always 'Meta VPN Android 1.0'.
 */
interface MetaApiService {

    // -- Auth -----------------------------------------------------------
    @POST("auth/login")
    suspend fun login(@Body body: Map<String, @JvmSuppressWildcards Any?>): Response<LoginResponse>

    @GET("auth/user")
    suspend fun authUser(): Response<AuthUserResponse>

    @POST("auth/logout")
    suspend fun logout(): Response<OkResponse>

    // -- Servers / messages / connect ------------------------------------
    @GET("servers")
    suspend fun servers(): Response<ServersResponse>

    @GET("messages")
    suspend fun messages(): Response<MessagesResponse>

    @POST("connect")
    suspend fun connect(@Body body: Map<String, @JvmSuppressWildcards Any?>): Response<ConnectResponse>

    /** Reads FORM data (parseBody), not JSON — like the web client. */
    @FormUrlEncoded
    @POST("off-code-check")
    suspend fun redeem(@Field("code") code: String): Response<RedeemResponse>

    // -- Invite friends («دعوت دوستان») ---------------------------------
    // GET /api/v2/invite/mine → { code } (null when no code issued yet).
    // POST /api/v2/invite-redeem (form: code) → same shape as the gift redeem.
    @GET("api/v2/invite/mine")
    suspend fun inviteMine(): Response<InviteMineResponse>

    /** Reads FORM data, mirroring [redeem]. */
    @FormUrlEncoded
    @POST("api/v2/invite-redeem")
    suspend fun redeemInvite(@Field("code") code: String): Response<RedeemResponse>

    // -- Settings / notifications / ads (base /api/v2) --------------------
    @GET("api/v2/settings")
    suspend fun fetchSettings(): Response<SettingsResponse>

    @POST("api/v2/settings")
    suspend fun pushSettings(@Body patch: Map<String, @JvmSuppressWildcards Any?>): Response<SettingsResponse>

    @GET("api/v2/notifications")
    suspend fun fetchNotifications(): Response<NotificationsResponse>

    @POST("api/v2/notifications/{id}/read")
    suspend fun markNotificationRead(@Path("id") id: String): Response<OkResponse>

    @GET("api/v2/ads")
    suspend fun fetchAds(): Response<AdsResponse>

    @POST("api/v2/fcm-token")
    suspend fun postFcmToken(@Body body: Map<String, @JvmSuppressWildcards Any?>): Response<OkResponse>

    /** Reads FORM data; fields current_password + password (new).
     * 422 auth_failed = wrong current password; 422 validation_error =
     * new password too short (< 4). The session is NOT invalidated. */
    @FormUrlEncoded
    @POST("profile/change-password")
    suspend fun changePassword(
        @Field("current_password") currentPassword: String,
        @Field("password") newPassword: String,
    ): Response<OkResponse>

    /** Public endpoint (no auth) — the panel's update policy + alert. */
    @GET("api/v2/splash")
    suspend fun fetchSplash(): Response<SplashResponse>
}
