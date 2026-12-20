package com.meta.vpn.data.api

/**
 * Single source of truth for the panel API endpoint.
 *
 * Production since the 2026-12-20 final switch: Cloudflare Worker,
 * fronted by the custom domain meta.awmeiiir.cv (attached 2026-12-20;
 * /health healthy, /meta-api/servers 401). The workers.dev hostname
 * is DNS-poisoned in-app from Iran, so it is NOT used here; ApiDns
 * DoH + the fallback host remain as safety nets. Change it HERE
 * only: Retrofit (MetaApiClient.API_BASE) and the usage-report URL
 * (ConfigTranslator.USAGE_URL) both derive from this constant.
 * The legacy web UI copy in www/app.js has its own API_BASE literal.
 *
 * The /meta-api path prefix is kept: the Worker normalizes it to its
 * /api routes, so every relative Retrofit path resolves identically
 * to the old VPS panel.
 */
object ApiConfig {
    const val API_BASE = "https://meta.awmeiiir.cv/meta-api/"
}
