package com.meta.vpn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Split-tunneling bypass list: package names whose traffic stays
 * OUTSIDE the tunnel (VpnService.Builder.addDisallowedApplication).
 *
 * Pure Java (no Android dependency) so the sanitizing rule is
 * host-unit-testable. Rules: drop null/blank entries, drop duplicates
 * (first occurrence wins), drop the app's own package (the app always
 * bypasses itself for loop prevention), cap the list so one rogue
 * selection cannot grow the stored set without bound.
 */
public final class SplitBypass {

    /** Hard cap on stored bypass entries. */
    public static final int MAX_BYPASS_APPS = 200;

    private SplitBypass() {
    }

    public static List<String> sanitize(Collection<String> packages, String ownPackage) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (packages == null) {
            return new ArrayList<>();
        }
        for (String pkg : packages) {
            if (pkg == null) {
                continue;
            }
            String clean = pkg.trim();
            if (clean.isEmpty()) {
                continue;
            }
            if (clean.equals(ownPackage)) {
                continue;
            }
            out.add(clean);
            if (out.size() >= MAX_BYPASS_APPS) {
                break;
            }
        }
        return new ArrayList<>(out);
    }
}
