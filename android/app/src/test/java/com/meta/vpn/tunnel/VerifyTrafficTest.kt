package com.meta.vpn.tunnel

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.meta.vpn.MetaVpnService
import java.util.ArrayDeque
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Two-way verification tests for [TunnelBridge.verifyTunnelTraffic]
 * (issue D, 2026-12-11).
 *
 * Arshia's report: auto-connect settled on a server with download
 * but NO upload — practically unusable. The old code accepted a
 * server when EITHER proxy counter moved, so a one-direction
 * counter move (background download traffic, or a probe request
 * that went out but never came back) counted as a "real
 * connection" — before the VPN-bound probe ever ran.
 *
 * The rule now: a server only verifies when traffic flows BOTH
 * ways. The VPN-bound probe (a 2xx through the TRANSPORT_VPN
 * network — request out, response back) is decisive; the counters
 * are only a fallback when the probe cannot run, and then BOTH
 * directions must have moved. The fragment / dialerProxy caveat
 * still holds: a downlink counter stuck at 0 must never fail a
 * working server — the probe, not the counter, decides those.
 *
 * The probe is scripted here (protected-open seam) and the status
 * reads are scripted in call order; nothing touches a real tunnel.
 * Rejection tests use a short window (100 ms) — the loop still
 * polls once on its real 500 ms cadence, so each takes ~0.5 s.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VerifyTrafficTest {

    /** Bridge with scripted status reads + scripted probe result. */
    private class VerifyBridge(ctx: Context) : TunnelBridge(ctx) {
        private val fakeStatus = MutableStateFlow(VpnStatus())
        override val status: StateFlow<VpnStatus> get() = fakeStatus

        /** Statuses getStatus() returns, in call order; the last one sticks. */
        val script = ArrayDeque<VpnStatus>()
        var sticky: VpnStatus = VpnStatus(state = MetaVpnService.STATE_CONNECTED)
        override fun getStatus(): VpnStatus {
            if (script.isNotEmpty()) sticky = script.removeFirst()
            return sticky
        }

        var probeResult = false
        var probeCalls = 0
        override fun vpnNetworkProbe(): Boolean {
            probeCalls++
            return probeResult
        }
    }

    private fun bridge(): VerifyBridge {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        return VerifyBridge(ctx)
    }

    private fun connected(up: Long, down: Long) =
        TunnelBridge.VpnStatus(
            state = MetaVpnService.STATE_CONNECTED,
            uplinkTotal = up,
            downlinkTotal = down,
        )

    private fun disconnected() =
        TunnelBridge.VpnStatus(state = MetaVpnService.STATE_DISCONNECTED)

    /** Short window: rejection tests still poll once (~0.5 s real time). */
    private fun verify(b: VerifyBridge, timeoutMs: Long = 100L): Boolean =
        runBlocking { b.verifyTunnelTraffic(timeoutMs) }

    // -- One-way servers must be rejected ------------------------------------

    @Test
    fun downloadOnlyCounterMove_isRejected() {
        val b = bridge()
        b.probeResult = false
        // Baseline (100, 100); downlink alone grows — download
        // works, upload is dead (Arshia's exact report).
        b.script.addAll(listOf(connected(100, 100), connected(100, 500)))
        b.sticky = connected(100, 500)
        assertFalse("download-only must never verify", verify(b))
        assertEquals("probe still runs before giving up", 1, b.probeCalls)
    }

    @Test
    fun uploadOnlyCounterMove_isRejected() {
        val b = bridge()
        b.probeResult = false
        // Uplink alone grows — requests go out, nothing comes back.
        b.script.addAll(listOf(connected(100, 100), connected(500, 100)))
        b.sticky = connected(500, 100)
        assertFalse("upload-only must never verify", verify(b))
        assertEquals(1, b.probeCalls)
    }

    @Test
    fun probeFailsButUplinkMoved_isRejected() {
        val b = bridge()
        b.probeResult = false
        // The probe request itself moved the uplink, but its
        // response never came back — the old post-probe re-read
        // accepted this via the OR check. Must be rejected.
        b.script.addAll(
            listOf(
                connected(100, 100), // baseline
                connected(100, 100), // first poll: nothing yet
                connected(500, 100), // post-probe re-read: uplink only
            ),
        )
        b.sticky = connected(500, 100)
        assertFalse("uplink-only after a failed probe must never verify", verify(b))
    }

    // -- Two-way servers must be accepted -------------------------------------

    @Test
    fun twoWayCounterMove_isAccepted() {
        val b = bridge()
        b.probeResult = false
        // Both directions moved — genuine two-way traffic (e.g. from
        // other apps through the tunnel). No probe needed.
        b.script.addAll(listOf(connected(100, 100), connected(500, 700)))
        b.sticky = connected(500, 700)
        assertTrue("both counters moved must verify", verify(b))
        assertEquals("counters alone decide when both moved", 0, b.probeCalls)
    }

    @Test
    fun fragmentChain_probeSucceedsWithZeroDownlinkCounter_isAccepted() {
        val b = bridge()
        b.probeResult = true
        // Fragment / dialerProxy chain: the downlink counter stays 0
        // while traffic genuinely flows. The probe — a 2xx through
        // the VPN-bound socket, request out + response back — is
        // decisive and must accept despite the stuck counter.
        b.script.addAll(listOf(connected(100, 100), connected(100, 100)))
        b.sticky = connected(100, 100)
        assertTrue("probe success must verify despite a 0 downlink counter", verify(b))
        assertEquals(1, b.probeCalls)
    }

    @Test
    fun probeSuccess_isAcceptedEvenWithNoCounterMove() {
        val b = bridge()
        b.probeResult = true
        b.script.addAll(listOf(connected(100, 100), connected(100, 100)))
        b.sticky = connected(100, 100)
        assertTrue("probe 2xx is two-way proof on its own", verify(b))
    }

    // -- Baseline / liveness guards --------------------------------------------

    @Test
    fun baselineNotConnected_isRejected() {
        val b = bridge()
        b.probeResult = true
        b.script.addAll(listOf(disconnected()))
        b.sticky = disconnected()
        assertFalse("never verify when the tunnel is not up", verify(b))
        assertEquals("no probe when the baseline is not connected", 0, b.probeCalls)
    }

    @Test
    fun tunnelDropsMidCheck_isRejected() {
        val b = bridge()
        b.probeResult = true
        b.script.addAll(listOf(connected(100, 100), disconnected()))
        b.sticky = disconnected()
        assertFalse("a tunnel that drops mid-check must not verify", verify(b))
    }

    @Test
    fun noMovementAtAll_isRejected() {
        val b = bridge()
        b.probeResult = false
        b.script.addAll(listOf(connected(100, 100), connected(100, 100)))
        b.sticky = connected(100, 100)
        assertFalse("a silent tunnel must not verify", verify(b))
    }

    // -- The pure two-way predicate ---------------------------------------------

    @Test
    fun trafficFlowsBothWays_predicate() {
        val base = connected(100, 100)
        assertTrue(trafficFlowsBothWays(base, connected(101, 101)))
        assertFalse("uplink alone is not two-way", trafficFlowsBothWays(base, connected(500, 100)))
        assertFalse("downlink alone is not two-way", trafficFlowsBothWays(base, connected(100, 500)))
        assertFalse("no movement is not two-way", trafficFlowsBothWays(base, connected(100, 100)))
    }
}
