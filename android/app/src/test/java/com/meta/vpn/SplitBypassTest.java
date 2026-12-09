package com.meta.vpn;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link SplitBypass}.
 *
 * <p>Runs under {@code ./gradlew testDebugUnitTest} on the host JVM.
 * Pure Java — no Android dependency, no real package names.</p>
 */
public class SplitBypassTest {

    private static final String OWN = "com.meta.vpn";

    @Test
    public void sanitizeKeepsOrderAndDedupes() {
        List<String> out = SplitBypass.sanitize(
                Arrays.asList("com.example.a", "com.example.b", "com.example.a"), OWN);
        assertEquals(Arrays.asList("com.example.a", "com.example.b"), out);
    }

    @Test
    public void sanitizeDropsBlanksNullsAndOwnPackage() {
        List<String> out = SplitBypass.sanitize(
                Arrays.asList(null, "", "   ", OWN, "com.example.bank"), OWN);
        assertEquals(Collections.singletonList("com.example.bank"), out);
    }

    @Test
    public void sanitizeReturnsEmptyForNull() {
        assertTrue(SplitBypass.sanitize(null, OWN).isEmpty());
    }

    @Test
    public void sanitizeCapsAtMax() {
        java.util.ArrayList<String> in = new java.util.ArrayList<>();
        for (int i = 0; i < SplitBypass.MAX_BYPASS_APPS + 50; i++) {
            in.add("com.example.app" + i);
        }
        List<String> out = SplitBypass.sanitize(in, OWN);
        assertEquals(SplitBypass.MAX_BYPASS_APPS, out.size());
    }
}
