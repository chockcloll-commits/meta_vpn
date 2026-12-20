package com.meta.vpn.data.api

/**
 * Single source of truth for the panel API endpoint.
 *
 * Production since the 2026-12-20 final switch: Cloudflare Worker.
 * NOTE (2026-12-20): workers.dev in-app reachability from Iran is
 * unreliable (browser opens, app needs another VPN first) — a
 * reachability fix (DoH / fallback / custom hostname) is being
 * diagnosed separately and this endpoint may change. Change it HERE
 * only: Retrofit (MetaApiClient.API_BASE) and the usage-report URL
 * (ConfigTranslator.USAGE_URL) both derive from this constant.
 * The legacy web UI copy in www/app.js has its own API_BASE literal.
 *
 * The /meta-api path prefix is kept: the Worker normalizes it to its
 * /api routes, so every relative Retrofit path resolves identically
 * to the old VPS panel.
 */
object ApiConfig {
    const val API_BASE = "https://meta-api.zaramoklo.workers.dev/meta-api/"
}
