package com.meta.vpn.data.api

import com.google.gson.GsonBuilder
import com.meta.vpn.data.PreferencesStore
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/**
 * Retrofit client for the Meta panel.
 *
 * API_BASE is UNCHANGED: https://meta.socialito.shop/meta-api.
 * Auth interceptor: adds `Authorization: Bearer <JWT>` from the stored
 * token to every call except the public GET /api/v2/splash. The token
 * lives in memory here (set on login / session restore) and in
 * DataStore (PreferencesStore) for persistence — the interceptor reads
 * the in-memory copy so it never blocks on DataStore.
 */
class MetaApiClient(
    @Suppress("unused") private val prefs: PreferencesStore,
) {
    companion object {
        const val API_BASE = "https://meta.socialito.shop/meta-api/"
        const val DEVICE_INFO = "Meta VPN Android 1.0"
    }

    @Volatile
    var token: String? = null

    private val gson = GsonBuilder().setLenient().create()

    private val authInterceptor = Interceptor { chain ->
        val request = chain.request()
        val isPublicSplash = request.url.encodedPath.endsWith("/api/v2/splash")
        val currentToken = token
        val builder = request.newBuilder()
        if (!isPublicSplash && currentToken != null) {
            builder.header("Authorization", "Bearer $currentToken")
        }
        chain.proceed(builder.build())
    }

    private val okHttp: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .apply {
            // Debug-only body logging; release builds stay silent (and
            // the JWT never lands in a release log).
            if (com.meta.vpn.BuildConfig.DEBUG) {
                addInterceptor(
                    HttpLoggingInterceptor().apply {
                        level = HttpLoggingInterceptor.Level.BASIC
                    },
                )
            }
        }
        .build()

    val service: MetaApiService = Retrofit.Builder()
        .baseUrl(API_BASE)
        .client(okHttp)
        .addConverterFactory(GsonConverterFactory.create(gson))
        .build()
        .create(MetaApiService::class.java)
}
