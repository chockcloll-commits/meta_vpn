package com.meta.vpn;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Unit tests for {@link MetaVpnService#parseRemainingGb(JSONObject)}.
 *
 * <p>Runs under {@code ./gradlew testDebugUnitTest} on the host JVM. The
 * method is pure org.json, so it is testable without Android. The critical
 * distinction: unlimited plans report {@code null} (the app shows نامحدود)
 * while a metered user with 0 GB left reports {@code 0.0} — a real value,
 * never to be confused with unlimited.</p>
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
}
