package com.meta.vpn.data.api

import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps

/**
 * DNS for the panel API that survives Iranian-network filtering of
 * `*.workers.dev` (reported 2026-12-20: the Worker API opens in the
 * phone browser without a VPN, but the app cannot reach it unless
 * another VPN is on).
 *
 * Why the browser works and the app did not: Chrome resolves through
 * Secure DNS (DoH) and sends Encrypted Client Hello, so neither the
 * plain-DNS query nor the SNI hostname is visible to the filter.
 * OkHttp by default uses the system resolver (plain UDP/53, which
 * Iranian ISPs poison for blocked names — answers are hijacked to
 * 10.10.34.34) and a clear-text SNI.
 *
 * This resolver therefore answers `*.workers.dev` lookups over DoH
 * first (IP-literal endpoints, so no bootstrap DNS is needed and the
 * SNI is just "1.1.1.1"/"8.8.8.8"), falling back to the system
 * resolver. OkHttp still connects with SNI = the real hostname and
 * validates the certificate against it, so TLS stays fully verified;
 * only the address lookup changes. If the filter also RSTs the
 * workers.dev SNI itself, DoH alone cannot fix it — that is what the
 * fallback host in [MetaApiClient] (and, permanently, a custom
 * domain) is for.
 */
class ApiDns(
    private val systemDns: Dns = Dns.SYSTEM,
    private val dohProviders: List<Dns> = defaultDohProviders(),
    private val lastWorkingIp: LastWorkingIpStore? = null,
) : Dns {

    private data class CacheEntry(val addresses: List<InetAddress>, val expiresAtMs: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    override fun lookup(hostname: String): List<InetAddress> {
        if (!needsDoh(hostname)) return systemDns.lookup(hostname)

        val now = System.currentTimeMillis()
        // Layer 2: cached last_working_cf_ip dialed first (raw IP,
        // SNI + cert verification stay on the real hostname).
        val cachedIp = lastWorkingIp?.get()?.let {
            try { InetAddress.getByName(it) } catch (_: Exception) { null }
        }
        cache[hostname]?.takeIf { it.expiresAtMs > now }?.let {
            return prependCached(cachedIp, it.addresses)
        }

        var lastError: Exception? = null
        for (provider in dohProviders) {
            try {
                val addresses = provider.lookup(hostname).filterNot { isPoisoned(it) }
                if (addresses.isNotEmpty()) {
                    cache[hostname] = CacheEntry(addresses, now + CACHE_TTL_MS)
                    return prependCached(cachedIp, addresses)
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        // DoH unreachable (itself filtered): last resort is the system
        // resolver, minus known poison answers.
        val system = try {
            systemDns.lookup(hostname).filterNot { isPoisoned(it) }
        } catch (e: Exception) {
            lastError = e
            emptyList()
        }
        if (system.isNotEmpty()) return prependCached(cachedIp, system)
        if (cachedIp != null) return listOf(cachedIp)
        throw UnknownHostException(hostname).apply { initCause(lastError) }
    }

    companion object {
        fun prependCached(
            cached: InetAddress?,
            addresses: List<InetAddress>,
        ): List<InetAddress> =
            if (cached == null) addresses
            else listOf(cached) + addresses.filterNot { it == cached }

        private const val CACHE_TTL_MS = 5 * 60 * 1000L

        /** Hosts whose plain-DNS answers are poisoned on Iranian networks. */
        fun needsDoh(hostname: String): Boolean =
            hostname == "workers.dev" || hostname.endsWith(".workers.dev") ||
            hostname == "awmeiiir.cv" || hostname.endsWith(".awmeiiir.cv")

        /** Iran's DNS-hijack sinkhole address for blocked names. */
        fun isPoisoned(address: InetAddress): Boolean =
            address.hostAddress == "10.10.34.34"

        private fun defaultDohProviders(): List<Dns> {
            // Short timeouts: a filtered DoH endpoint must fail fast so
            // the next provider / fallback host gets its chance inside
            // the repository's overall fetch budget.
            val client = OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .writeTimeout(4, TimeUnit.SECONDS)
                .build()
            return listOf(
                // Alibaba DoH by IP literal (friend's layer 5; often
                // reachable where 1.1.1.1 is throttled).
                DnsOverHttps.Builder()
                    .client(client)
                    .url("https://223.5.5.5/dns-query".toHttpUrl())
                    .bootstrapDnsHosts(InetAddress.getByName("223.5.5.5"))
                    .build(),
                // Cloudflare DoH by IP literal (cert carries the IP SAN).
                DnsOverHttps.Builder()
                    .client(client)
                    .url("https://1.1.1.1/dns-query".toHttpUrl())
                    .bootstrapDnsHosts(
                        InetAddress.getByName("1.1.1.1"),
                        InetAddress.getByName("1.0.0.1"),
                    )
                    .build(),
                // Google DoH by IP literal as second provider.
                DnsOverHttps.Builder()
                    .client(client)
                    .url("https://8.8.8.8/dns-query".toHttpUrl())
                    .bootstrapDnsHosts(
                        InetAddress.getByName("8.8.8.8"),
                        InetAddress.getByName("8.8.4.4"),
                    )
                    .build(),
            )
        }
    }
}

/**
 * Ordered API hosts. The Worker (via [ApiDns] DoH) is primary and is
 * tried first on EVERY request — the fallback is not sticky, so the
 * app self-heals back to the Worker the moment it is reachable again
 * and can never silently stick to the old backend. Production (VPS)
 * is kept only as a last-resort safety net for networks where
 * the primary host is filtered despite DoH (DoH build f2b3e46
 * phone-tested 2026-12-20: app works with no other VPN; primary is
 * now the custom domain meta.awmeiiir.cv, resolved via DoH too).
 *
 * Why keeping it cannot mask a Worker failure harmfully: replay is
 * limited to GETs + login (see [mayReplay]); connect/config/redeem
 * POSTs are never replayed, so on a network where the Worker is
 * truly unreachable those fail loudly instead of double-applying on
 * the second backend. NOTE: the fallback serves the production
 * database, which is frozen/diverging from Worker D1 after the final
 * switch — a reachability safety net, not a data path. Once a custom
 * domain fronts the Worker, put it first and drop the production
 * entry.
 */
object ApiHosts {
    const val WORKER_HOST = "meta.awmeiiir.cv"
    const val FALLBACK_HOST = "meta.socialito.shop"
    val ordered: List<String> = listOf(WORKER_HOST, FALLBACK_HOST)

    /** Next host to try after [host] failed, or null if none remain. */
    fun nextAfter(host: String): String? {
        val index = ordered.indexOf(host)
        return if (index in 0 until ordered.lastIndex) ordered[index + 1] else null
    }

    /**
     * Whether a failed request may be replayed against the fallback
     * host. GETs are always safe; the only POST replayed is login
     * (no state change beyond a session). Connect/config/redeem
     * POSTs are never replayed — an ambiguous failure there must
     * surface, not double-apply on a second backend.
     */
    fun mayReplay(method: String, encodedPath: String): Boolean =
        method == "GET" || encodedPath.endsWith("/auth/login")
}
