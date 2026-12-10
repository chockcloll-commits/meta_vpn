package com.meta.vpn

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.meta.vpn.tunnel.TunnelBridge
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Bridge + service regression tests for the manual-disconnect bug
 * (2026-12-10): a manual disconnect must STICK — nothing may
 * reconnect until the user taps connect again.
 *
 * 1. `TunnelBridge.disconnect()` always sends the stop. The old
 *    code returned early when `MetaVpnService.currentState()` read
 *    DISCONNECTED — but that static is only flipped when
 *    `handleStart` runs on the service executor, so a start already
 *    sent but not yet processed still read DISCONNECTED and the stop
 *    was silently dropped: the tunnel came up after the user's tap.
 * 2. `MetaVpnService.handleStop(false)` (unexpected tunnel death)
 *    must NOT set `userRequestedStop` — only a manual stop may.
 *    The old code set it unconditionally, so after any unexpected
 *    death the intended network-back auto-reconnect could never
 *    fire again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManualDisconnectServiceTest {

    /** Typed as Application so `Shadows.shadowOf` resolves (no overload takes a bare Context). */
    private fun ctx(): Application = ApplicationProvider.getApplicationContext()

    // -- 1. The stop intent is always sent ----------------------------------

    @Test
    fun disconnect_alwaysSendsStopEvenWhenAlreadyDisconnected() = runBlocking {
        val app = ctx()
        // Precondition: the service is idle (nothing ever started it
        // in this JVM) — the exact state where the old early return
        // dropped the stop.
        assertEquals(MetaVpnService.STATE_DISCONNECTED, MetaVpnService.currentState())
        Shadows.shadowOf(app).clearStartedServices()
        val bridge = TunnelBridge(app)
        try {
            bridge.disconnect()
        } finally {
            bridge.close()
        }
        val sent = Shadows.shadowOf(app).nextStartedService
        assertNotNull("disconnect() must send the stop even when already disconnected", sent)
        assertEquals(MetaVpnService.ACTION_STOP, sent?.action)
        assertEquals(
            "the stop must target the VPN service",
            MetaVpnService::class.java.name, sent?.component?.className,
        )
    }

    // -- 2. The flag means "the user asked to stop", nothing else ----------

    /** Calls the private `handleStop(boolean)` via reflection. */
    private fun invokeHandleStop(service: MetaVpnService, userInitiated: Boolean) {
        val m = MetaVpnService::class.java.getDeclaredMethod("handleStop", Boolean::class.java)
        m.isAccessible = true
        m.invoke(service, userInitiated)
    }

    @Test
    fun handleStop_onlyManualStopSetsUserRequestedStop() {
        val controller = Robolectric.buildService(MetaVpnService::class.java).create()
        val service = controller.get()
        try {
            assertEquals(false, MetaVpnService.isUserRequestedStopForTest())
            // An unexpected tunnel death: the flag must stay clear, or
            // the network-back auto-reconnect could never fire again.
            invokeHandleStop(service, false)
            assertEquals(
                "an unexpected death must not set the manual-stop flag",
                false, MetaVpnService.isUserRequestedStopForTest(),
            )
            // A manual stop: the flag must set — no reconnect may
            // follow until the user taps connect again.
            invokeHandleStop(service, true)
            assertEquals(
                "a manual stop must set the flag",
                true, MetaVpnService.isUserRequestedStopForTest(),
            )
            // And the manual stop must clear the stored resume: the
            // boot / START_STICKY paths read it and must find nothing.
            assertEquals(
                "a manual stop must leave no stored params to resume from",
                null, MetaVpnService.readStoredParams(ctx()),
            )
        } finally {
            controller.destroy()
        }
    }
}
