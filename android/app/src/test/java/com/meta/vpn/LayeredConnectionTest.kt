package com.meta.vpn

import com.meta.vpn.data.api.ApiDns
import com.meta.vpn.data.api.ApiUserAgent
import com.meta.vpn.data.api.CleanCfIps
import com.meta.vpn.data.api.CleanIpProber
import com.meta.vpn.data.api.RemoteDomainRegistry
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayeredConnectionTest {

    @Test
    fun cleanPoolProbeReturnsFirstWorkingWithinCap() {
        var clock = 0L
        val prober = CleanIpProber(
            probe = { ip, _, _ -> clock += 2_000; ip == "104.18.1.1" },
            nowMs = { clock },
        )
        assertEquals(
            "104.18.1.1",
            prober.findWorking("meta.awmeiiir.cv", CleanCfIps.pool.take(4)),
        )
    }

    @Test
    fun cleanPoolProbeRespectsTotalCap() {
        var clock = 0L
        val prober = CleanIpProber(
            probe = { _, _, _ -> clock += 2_000; false },
            nowMs = { clock },
        )
        assertNull(prober.findWorking("meta.awmeiiir.cv"))
        assertTrue(clock <= CleanCfIps.TOTAL_CAP_MS + CleanCfIps.PER_IP_TIMEOUT_MS)
    }

    @Test
    fun cachedIpDialedFirstWithoutDuplicates() {
        val cached = InetAddress.getByName("104.16.1.1")
        val others = listOf(
            InetAddress.getByName("104.17.1.1"), cached,
        )
        assertEquals(
            listOf(cached, InetAddress.getByName("104.17.1.1")),
            ApiDns.prependCached(cached, others),
        )
        assertEquals(others, ApiDns.prependCached(null, others))
    }

    @Test
    fun userAgentIsBrowserLike() {
        assertTrue(ApiUserAgent.VALUE.startsWith("Mozilla/5.0"))
        assertTrue(ApiUserAgent.VALUE.contains("MetaVPN/1.3"))
    }

    @Test
    fun remoteRegistryParsesAndStaysDisabledUntilConfigured() {
        assertEquals(
            listOf("a.example", "b.example"),
            RemoteDomainRegistry.parse(
                """{"domains":["a.example","b.example",""]}""",
            ),
        )
        assertEquals(emptyList<String>(), RemoteDomainRegistry.parse("junk"))
        // No hosting/signing chosen yet: fetch must not hit network.
        assertEquals(
            emptyList<String>(),
            RemoteDomainRegistry.fetch { error("must not fetch") },
        )
    }
}
