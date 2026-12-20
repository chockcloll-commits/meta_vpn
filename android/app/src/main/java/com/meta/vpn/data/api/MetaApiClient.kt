package com.meta.vpn.data.api

import com.google.gson.GsonBuilder
import com.meta.vpn.data.PreferencesStore
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/**
 * Retrofit client for the Meta panel.
 *
 * API_BASE: https://meta.awmeiiir.cv/meta-api
 * — Cloudflare Worker API (production since the 2026-12-20 final
 * switch; contract-compatible with the old VPS panel). The /meta-api
 * path prefix is kept: the Worker normalizes it to its /api routes,
 * so every relative Retrofit path resolves identically.
 * Auth interceptor: adds `Authorization: Bearer <JWT>` from the stored
 * token to every call except the public GET /api/v2/splash. The token
 * lives in memory here (set on login / session restore) and in
 * DataStore (PreferencesStore) for persistence — the interceptor reads
 * the in-memory copy so it never blocks on DataStore.
 */
class MetaApiClient(
    private val prefs: PreferencesStore,
) {
    companion object {
        const val API_BASE = ApiConfig.API_BASE
        const val DEVICE_INFO = "Meta VPN Android 1.3"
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

    /**
     * Reachability fallback (2026-12-20): on Iranian networks
     * `*.workers.dev` is DNS-poisoned and possibly SNI-filtered, so
     * the Worker host can be unreachable without another VPN even
     * though the same URL opens in the phone browser (DoH + ECH).
     * [ApiDns] fixes the DNS half; if the connection still fails,
     * replayable requests (GETs + login, see [ApiHosts.mayReplay])
     * are retried once against the fallback host with the identical
     * path. Outermost interceptor so the replay still passes through
     * the auth interceptor.
     */
    private val userAgentInterceptor = Interceptor { chain ->
        chain.proceed(
            chain.request().newBuilder()
                .header("User-Agent", ApiUserAgent.VALUE)
                .build(),
        )
    }

    private val cleanIpProber = CleanIpProber()

    private val fallbackInterceptor = Interceptor { chain ->
        val request = chain.request()
        try {
            chain.proceed(request)
        } catch (e: IOException) {
            // Layer 4: clean Cloudflare IP pool probe (2 s/IP, 12 s
            // cap); winner cached as last_working_cf_ip, retry once
            // on the same host (ApiDns dials the cached IP first).
            if (request.url.host == ApiHosts.WORKER_HOST &&
                ApiHosts.mayReplay(request.method, request.url.encodedPath)
            ) {
                val winner = cleanIpProber.findWorking(ApiHosts.WORKER_HOST)
                if (winner != null) {
                    prefs.lastWorkingCfIpStore.set(winner)
                    try {
                        return@Interceptor chain.proceed(request)
                    } catch (_: IOException) {
                        // Fall through to host fallback below.
                    }
                }
            }
            val nextHost = ApiHosts.nextAfter(request.url.host)
            if (nextHost == null ||
                !ApiHosts.mayReplay(request.method, request.url.encodedPath)
            ) {
                throw e
            }
            val retry = request.newBuilder()
                .url(request.url.newBuilder().host(nextHost).build())
                .build()
            chain.proceed(retry)
        }
    }

    private val okHttp: OkHttpClient = OkHttpClient.Builder()
        .dns(ApiDns(lastWorkingIp = prefs.lastWorkingCfIpStore))
        // Bug-3 fix (2026-12-09): the client previously relied on
        // OkHttp's 10 s defaults with NO explicit bound anywhere in
        // the app, and the repository retried once — so one stalled
        // endpoint could hold a screen for ~20 s, and three sequential
        // endpoints (splash → servers → ads) for ~60 s of bare
        // spinner. Timeouts are explicit now (15 s connect/read/write);
        // the repository additionally caps the whole servers fetch.
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .addInterceptor(fallbackInterceptor)
        .addInterceptor(userAgentInterceptor)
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
