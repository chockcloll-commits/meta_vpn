package com.meta.vpn.tunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Item-4 tests (2026-12-10): real ICMP ping, not TCP. The process
 * run itself needs a device; these pure helpers — output parsing,
 * interface pick, command construction — are unit-tested on the host
 * JVM, no Robolectric.
 */
class PingTest {

    @Test
    fun parsePingOutput_extractsMs() {
        assertEquals(
            123L,
            parsePingOutput("64 bytes from 203.0.113.10: icmp_seq=1 ttl=54 time=123 ms"),
        )
        assertEquals(
            12L,
            parsePingOutput("64 bytes from 203.0.113.10: icmp_seq=1 ttl=54 time=12.4 ms"),
        )
        // Sub-millisecond still reports 1 ms, never 0.
        assertEquals(
            1L,
            parsePingOutput("64 bytes from 203.0.113.10: icmp_seq=1 ttl=54 time=0.456 ms"),
        )
    }

    @Test
    fun parsePingOutput_noTimeMeansNoPing() {
        assertNull(parsePingOutput("ping: sendmsg: Operation not permitted"))
        assertNull(parsePingOutput("1 packets transmitted, 0 received, 100% packet loss, time 0ms"))
        assertNull(parsePingOutput(""))
    }

    @Test
    fun pickUnderlyingInterface_skipsTunAndLoopback() {
        assertEquals(
            "wlan0",
            pickUnderlyingInterface(
                listOf(
                    NetIf("lo", true, true),
                    NetIf("tun0", true, false),
                    NetIf("wlan0", true, false),
                    NetIf("rmnet_data0", true, false),
                ),
            ),
        )
        assertEquals(
            "rmnet_data0",
            pickUnderlyingInterface(
                listOf(
                    NetIf("tun0", true, false),
                    NetIf("rmnet_data0", true, false),
                ),
            ),
        )
    }

    @Test
    fun pickUnderlyingInterface_noneMeansNoPing() {
        assertNull(
            pickUnderlyingInterface(
                listOf(
                    NetIf("lo", true, true),
                    NetIf("tun0", true, false),
                    NetIf("wlan0", false, false),
                ),
            ),
        )
        assertNull(pickUnderlyingInterface(emptyList()))
    }

    @Test
    fun buildPingCommand_usesArgumentArrayNoShell() {
        assertEquals(
            listOf("ping", "-c", "1", "-W", "3", "203.0.113.10"),
            buildPingCommand("203.0.113.10", null),
        )
        assertEquals(
            listOf("ping", "-c", "1", "-W", "3", "-I", "wlan0", "203.0.113.10"),
            buildPingCommand("203.0.113.10", "wlan0"),
        )
        // A hostile host stays ONE argument — never shell code.
        assertEquals(
            listOf("ping", "-c", "1", "-W", "3", "1.2.3.4; rm -rf /"),
            buildPingCommand("1.2.3.4; rm -rf /", null),
        )
    }
}
