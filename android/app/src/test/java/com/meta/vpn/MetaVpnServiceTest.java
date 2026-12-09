package com.meta.vpn;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Unit tests for {@link MetaVpnService#parseRemainingGb(JSONObject)} and
 * for the restart-restore status ({@link MetaVpnService#buildStatusJson}
 * / {@link MetaVpnService#reconcileState}).
 *
 * <p>Runs under {@code ./gradlew testDebugUnitTest} on the host JVM. The
 * methods are pure org.json / pure logic, so they are testable without
 * Android. The critical distinction: unlimited plans report {@code null}
 * (the app shows نامحدود) while a metered user with 0 GB left reports
 * {@code 0.0} — a real value, never to be confused with unlimited.</p>
 *
 * <p>For the status: a fresh UI (app reopened while the VPN is on) restores
 * WHICH server is connected and the running timer from {@code serverId} +
 * {@code connectedSince}; when not connected both read empty/0, never a
 * stale session — and a static "connected" with no live core behind it is
 * reported as "disconnected", never as a live tunnel.</p>
 */
public class MetaVpnServiceTest {

    @Test
    public void unlimitedPlanReturnsNull() throws Exception {
        JSONObject authUser = new JSONObject(
                "{\"is_unlimited\":true,\"remaining_gb\":null,\"total_quota_gb\":null,\"used_gb\":3.5}");
        assertNull(MetaVpnService.parseRemainingGb(authUser));
    }

    @Test
    public void unlimitedFlagBeatsStaleRemainingValue() throws Exception {
        // A stale numeric remaining_gb must not leak through when the panel
        // says the plan is unlimited (e.g. plan changed mid-session).
        JSONObject authUser = new JSONObject(
                "{\"is_unlimited\":true,\"remaining_gb\":12.5,\"total_quota_gb\":null}");
        assertNull(MetaVpnService.parseRemainingGb(authUser));
    }

    @Test
    public void meteredPlanReturnsNumber() throws Exception {
        JSONObject authUser = new JSONObject(
                "{\"is_unlimited\":false,\"remaining_gb\":9.5,\"total_quota_gb\":10}");
        assertEquals(9.5, MetaVpnService.parseRemainingGb(authUser), 0.0);
    }

    @Test
    public void meteredExhaustedReturnsZeroNotNull() throws Exception {
        JSONObject authUser = new JSONObject(
                "{\"is_unlimited\":false,\"remaining_gb\":0,\"total_quota_gb\":10,\"used_gb\":10}");
        assertEquals(0.0, MetaVpnService.parseRemainingGb(authUser), 0.0);
    }

    @Test
    public void missingRemainingReturnsNull() throws Exception {
        JSONObject authUser = new JSONObject("{\"is_unlimited\":false,\"used_gb\":1.0}");
        assertNull(MetaVpnService.parseRemainingGb(authUser));
    }

    @Test
    public void nullAuthUserReturnsNull() {
        assertNull(MetaVpnService.parseRemainingGb(null));
    }

    // --- Restart-restore status (Issue 5) -------------------------------

    @Test
    public void connectedStatusCarriesServerIdAndConnectedSince() throws Exception {
        JSONObject o = MetaVpnService.buildStatusJson(
                MetaVpnService.STATE_CONNECTED, 1200L, 3400L, 10L, 20L,
                null, 5.0, "599", 1795000000000L);
        assertEquals("connected", o.getString("state"));
        assertEquals("599", o.getString("serverId"));
        assertEquals(1795000000000L, o.getLong("connectedSince"));
        assertEquals(1200L, o.getLong("uplinkTotal"));
        assertEquals(3400L, o.getLong("downlinkTotal"));
        assertEquals(5.0, o.getDouble("remainingGb"), 0.0);
    }

    @Test
    public void disconnectedStatusNeverLeaksStaleSession() throws Exception {
        // Even if a caller passes a stale server id / timestamp, a
        // non-connected state must report empty/0 — a fresh UI must
        // never restore a dead session.
        JSONObject o = MetaVpnService.buildStatusJson(
                MetaVpnService.STATE_DISCONNECTED, 0L, 0L, 0L, 0L,
                null, null, "599", 1795000000000L);
        assertEquals("disconnected", o.getString("state"));
        assertEquals("", o.getString("serverId"));
        assertEquals(0L, o.getLong("connectedSince"));
    }

    @Test
    public void errorStatusKeepsErrorAndNoSession() throws Exception {
        JSONObject o = MetaVpnService.buildStatusJson(
                MetaVpnService.STATE_ERROR, 0L, 0L, 0L, 0L,
                "Connection lost.", null, "599", 1795000000000L);
        assertEquals("error", o.getString("state"));
        assertEquals("Connection lost.", o.getString("error"));
        assertEquals("", o.getString("serverId"));
        assertEquals(0L, o.getLong("connectedSince"));
    }

    @Test
    public void nullServerIdBecomesEmptyString() throws Exception {
        JSONObject o = MetaVpnService.buildStatusJson(
                MetaVpnService.STATE_CONNECTED, 0L, 0L, 0L, 0L,
                null, null, null, 1795000000000L);
        assertEquals("", o.getString("serverId"));
    }

    @Test
    public void reconcileDowngradesStaleConnectedWithoutLivePoint() {
        assertEquals(MetaVpnService.STATE_DISCONNECTED,
                MetaVpnService.reconcileState(MetaVpnService.STATE_CONNECTED, false));
    }

    @Test
    public void reconcileKeepsConnectedWithLivePoint() {
        assertEquals(MetaVpnService.STATE_CONNECTED,
                MetaVpnService.reconcileState(MetaVpnService.STATE_CONNECTED, true));
    }

    @Test
    public void reconcileLeavesOtherStatesAlone() {
        assertEquals(MetaVpnService.STATE_DISCONNECTED,
                MetaVpnService.reconcileState(MetaVpnService.STATE_DISCONNECTED, false));
        assertEquals(MetaVpnService.STATE_CONNECTING,
                MetaVpnService.reconcileState(MetaVpnService.STATE_CONNECTING, false));
        assertEquals(MetaVpnService.STATE_ERROR,
                MetaVpnService.reconcileState(MetaVpnService.STATE_ERROR, false));
    }
}
