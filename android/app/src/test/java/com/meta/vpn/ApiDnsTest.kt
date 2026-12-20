package com.meta.vpn

import com.meta.vpn.data.api.ApiDns
import com.meta.vpn.data.api.ApiHosts
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ApiDnsTest {

    private fun addr(ip: String): InetAddress = InetAddress.getByName(ip)

    private fun dnsOf(vararg ips: String): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = ips.map { addr(it) }
    }

    private val failingDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            throw UnknownHostException(hostname)
    }

    @Test
    fun workersDevHostsNeedDoh() {
        assertTrue(ApiDns.needsDoh("meta-api.zaramoklo.workers.dev"))
        assertTrue(ApiDns.needsDoh("workers.dev"))
        assertFalse(ApiDns.needsDoh("meta.socialito.shop"))
        assertFalse(ApiDns.needsDoh("notworkers.dev"))
    }

    @Test
    fun poisonedSinkholeIsDetected() {
        assertTrue(ApiDns.isPoisoned(addr("10.10.34.34")))
        assertFalse(ApiDns.isPoisoned(addr("104.21.56.133")))
    }

    @Test
    fun dohAnswerWinsOverPoisonedSystemDns() {
        val dns = ApiDns(
            systemDns = dnsOf("10.10.34.34"),
            dohProviders = listOf(dnsOf("104.21.56.133", "172.67.152.25")),
        )
        val result = dns.lookup("meta-api.zaramoklo.workers.dev")
        assertEquals(listOf("104.21.56.133", "172.67.152.25"), result.map { it.hostAddress })
    }

    @Test
    fun secondDohProviderUsedWhenFirstFails() {
        val dns = ApiDns(
            systemDns = dnsOf("10.10.34.34"),
            dohProviders = listOf(failingDns, dnsOf("8.8.8.8")),
        )
        assertEquals("8.8.8.8", dns.lookup("meta-api.zaramoklo.workers.dev")[0].hostAddress)
    }

    @Test
    fun systemDnsIsLastResortAndPoisonIsFiltered() {
        val dns = ApiDns(
            systemDns = dnsOf("10.10.34.34", "104.21.56.133"),
            dohProviders = listOf(failingDns),
        )
        val result = dns.lookup("meta-api.zaramoklo.workers.dev")
        assertEquals(listOf("104.21.56.133"), result.map { it.hostAddress })
    }

    @Test
    fun allResolversPoisonedThrows() {
        val dns = ApiDns(
            systemDns = dnsOf("10.10.34.34"),
            dohProviders = listOf(failingDns),
        )
        try {
            dns.lookup("meta-api.zaramoklo.workers.dev")
            fail("expected UnknownHostException")
        } catch (expected: UnknownHostException) {
            // expected
        }
    }

    @Test
    fun nonWorkersDevUsesSystemDnsOnly() {
        val dns = ApiDns(
            systemDns = dnsOf("179.237.77.253"),
            dohProviders = listOf(failingDns),
        )
        assertEquals("179.237.77.253", dns.lookup("meta.socialito.shop")[0].hostAddress)
    }

    @Test
    fun fallbackHostOrdering() {
        assertEquals(ApiHosts.FALLBACK_HOST, ApiHosts.nextAfter(ApiHosts.WORKER_HOST))
        assertNull(ApiHosts.nextAfter(ApiHosts.FALLBACK_HOST))
        assertNull(ApiHosts.nextAfter("example.com"))
    }

    @Test
    fun replayRules() {
        assertTrue(ApiHosts.mayReplay("GET", "/meta-api/servers"))
        assertTrue(ApiHosts.mayReplay("POST", "/meta-api/auth/login"))
        assertFalse(ApiHosts.mayReplay("POST", "/meta-api/connect"))
        assertFalse(ApiHosts.mayReplay("POST", "/meta-api/api/v2/invite-redeem"))
    }
}
