package com.meta.vpn.data.api

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.json.JSONObject

/**
 * Layered API connection (friend's method, adapted 2026-12-20).
 *
 * Friend's layers vs our architecture (Retrofit/OkHttp, TUN-only
 * tunnel with the app itself disallowed — there is NO local SOCKS
 * proxy inbound at 127.0.0.1:10809 in this app, so layer 1 does not
 * exist here and is not faked; when our VPN is on, API traffic goes
 * direct by design and the layers below apply):
 *
 *  2. Cached last_working_cf_ip first — [ApiDns] prepends it, OkHttp
 *     dials it raw with SNI + hostname verification on the real
 *     domain, no system DNS involved.
 *  3. Normal HTTPS — OkHttp system-DNS path remains in the address
 *     list after DoH answers.
 *  5. Internal DoH (223.5.5.5 Alibaba + 1.1.1.1 + 8.8.8.8) — [ApiDns].
 *     OkHttp tries the merged address list sequentially, which is
 *     layers 2/3/5 in one dial sequence.
 *  4. Clean Cloudflare IP pool — on primary failure, [CleanIpProber]
 *     raw-Socket + SSLSocket probes (SNI + strict hostname
 *     verification, GET /health) each pool IP, 2 s per IP, 12 s cap;
 *     the winner is cached as last_working_cf_ip and the request is
 *     retried once.
 *  6. Remote domain registry — [RemoteDomainRegistry] fetch+parse of
 *     a domains.json; disabled until Arshia picks hosting + signing
 *     (no fake signature verification). Pinned fallback hosts remain.
 *
 * Arvan front (meta-api.socialito.shop) joins [ApiHosts.ordered]
 * only once its /health verifies — at build time 2026-12-20 it
 * returned 502, so it is deliberately NOT an endpoint yet.
 */
object CleanCfIps {
    /** Curated Cloudflare anycast addresses; each verified 2026-12-20
     *  to serve meta.awmeiiir.cv/health with valid TLS for the domain. */
    val pool: List<String> = listOf(
        "104.16.1.1", "104.17.1.1", "104.18.1.1", "104.19.1.1",
        "104.20.1.1", "104.21.1.1", "104.22.1.1", "104.24.1.1",
        "172.64.1.1", "172.65.1.1", "172.66.1.1", "172.67.1.1",
        "162.159.1.1", "188.114.96.1", "141.101.64.1", "108.162.192.1",
    )
    const val PER_IP_TIMEOUT_MS = 2_000
    const val TOTAL_CAP_MS = 12_000L
}

/** Persistence for last_working_cf_ip (sync, tiny). */
interface LastWorkingIpStore {
    fun get(): String?
    fun set(ip: String?)
}

class CleanIpProber(
    private val probe: (ip: String, host: String, timeoutMs: Int) -> Boolean =
        ::sslHealthProbe,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /**
     * First pool IP that serves [host] over verified TLS, or null.
     * 2 s per IP, 12 s total cap (friend's spec).
     */
    fun findWorking(
        host: String,
        pool: List<String> = CleanCfIps.pool,
        perIpTimeoutMs: Int = CleanCfIps.PER_IP_TIMEOUT_MS,
        totalCapMs: Long = CleanCfIps.TOTAL_CAP_MS,
    ): String? {
        val deadline = nowMs() + totalCapMs
        for (ip in pool) {
            val remaining = deadline - nowMs()
            if (remaining <= 0) return null
            val timeout = minOf(perIpTimeoutMs.toLong(), remaining).toInt()
            if (timeout <= 0) return null
            try {
                if (probe(ip, host, timeout)) return ip
            } catch (_: Exception) {
                // Next IP.
            }
        }
        return null
    }
}

/**
 * Raw Socket to [ip]:443 + SSLSocket with SNI and strict hostname
 * verification against [host], then GET /health. True only on a
 * 200/401 HTTP status from our own API surface.
 */
fun sslHealthProbe(ip: String, host: String, timeoutMs: Int): Boolean {
    Socket().use { raw ->
        raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), timeoutMs)
        raw.soTimeout = timeoutMs
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        (factory.createSocket(raw, host, 443, true) as SSLSocket).use { ssl ->
            ssl.soTimeout = timeoutMs
            ssl.sslParameters = ssl.sslParameters.apply {
                serverNames = listOf(SNIHostName(host))
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.startHandshake()
            val out = ssl.outputStream
            out.write(
                ("GET /health HTTP/1.1\r\nHost: $host\r\n" +
                    "User-Agent: ${ApiUserAgent.VALUE}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
            )
            out.flush()
            val statusLine = ssl.inputStream.bufferedReader().readLine()
                ?: return false
            return statusLine.contains(" 200 ") || statusLine.contains(" 401 ")
        }
    }
}

object ApiUserAgent {
    /** Valid browser-like UA: CF Bot Fight can block default mobile
     *  client UAs while letting browsers through (friend's note). */
    const val VALUE =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 MetaVPN/1.3"
}

/**
 * Layer 6: backup domains from a remote domains.json
 * (GitHub/jsDelivr). Fetch+parse implemented; DISABLED until
 * Arshia chooses hosting and a signing scheme — an unsigned
 * registry anyone could poison is worse than none, and we do not
 * fake signature verification. Pinned hosts in [ApiHosts] are the
 * current fallback list.
 */
object RemoteDomainRegistry {
    /** Set to the jsDelivr/GitHub raw URL once hosting+signing exist. */
    const val REGISTRY_URL: String = ""

    fun parse(json: String): List<String> = try {
        val arr = JSONObject(json).optJSONArray("domains") ?: return emptyList()
        (0 until arr.length()).mapNotNull { i ->
            arr.optString(i).takeIf { it.isNotBlank() }
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun fetch(fetchText: (String) -> String): List<String> {
        if (REGISTRY_URL.isBlank()) return emptyList()
        return try {
            parse(fetchText(REGISTRY_URL))
        } catch (_: IOException) {
            emptyList()
        }
    }
}
