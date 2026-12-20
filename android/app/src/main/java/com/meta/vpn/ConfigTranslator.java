package com.meta.vpn;

import com.meta.vpn.data.api.ApiConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * ConfigTranslator — pure logic, no Android framework dependencies
 * (only org.json, javax.crypto and java.*). It is therefore unit-testable
 * with plain JUnit on the host JVM.
 *
 * <p>Input: the decrypted payload of the panel's /connect response
 * ({@code info} field, see {@link #decryptInfo}). The payload is either
 * an Xray JSON config (vless / vmess / shadowsocks — the only branches
 * the panel converter has, see /opt/metavpn/worker/src/xray.ts) or a
 * raw share URI (trojan / anything the converter does not know — it
 * returns the URI unchanged).</p>
 *
 * <p>Output: an Xray-core JSON config string for the Go wrapper
 * ({@code metavpn/xraymobile}, Xray-core v26.6.27 — PINNED, see below)
 * with a TUN inbound, DNS, direct/block/dns outbounds and the app's
 * routing rules (ad-block, .ir direct). The {@code proxy} outbound from
 * an Xray JSON input is taken AS-IS — it is already valid Xray; share
 * URIs are parsed into Xray-shaped outbound JSON. So is every other
 * outbound the proxy references by tag (see {@link #translateXrayJson}):
 * a proxy whose {@code streamSettings.sockopt.dialerProxy} names a
 * freedom outbound (fragmentation, "fragment"/"dialer" on the served
 * JSON configs) has that outbound carried verbatim into the built
 * config, or translation fails loudly — a dangling reference loads
 * fine and then passes 0 bytes/s, which is how the failure presents
 * on the phone.</p>
 *
 * <p><b>Core pin (2026-12-09): Xray-core v26.6.27, NOT the latest
 * v26.11.9.</b> Upstream added {@code validateOutboundTransportSecurity}
 * in v26.7.11 (verified in source: absent in v26.6.27, present in
 * v26.7.11, v26.9.30 and v26.11.9 — and present in Alpha's core too, so
 * no core-version choice explains Alpha): it rejects VLESS (and Trojan)
 * without TLS or other encryption to a public address at config-build
 * time. The panel serves plain VLESS servers (10 of 65 served links:
 * plain TCP and plain WebSocket, JSON and URI forms), and no
 * translator-side emission can satisfy that check without inventing
 * TLS/Reality/encryption the server does not have — {@code "security":
 * "none"} leaves the core's SecurityType empty, so it does not satisfy
 * it either (verified in
 * {@code infra/conf/transport_internet.go}, {@code StreamConfig.Build}
 * {@code case "", "none":} does nothing). The only real VLESS
 * encryption the core accepts is {@code mlkem768x25519plus.*}, which
 * requires the server to hold the seed — the 7 served servers that have
 * it carry it in their URI ({@code encryption=} param, passed through
 * here); the plain ones have none. So the pin to the last release
 * without the check is what makes plain VLESS load. Trade-off, stated
 * plainly: v26.6.27 predates upstream's removal of three compromised
 * root CAs (v26.10.21) and the default MPTCP disable (v26.10.31); the
 * MPTCP one does not apply to this app (no listening sockets, no
 * socks/http inbound), the roots one is a narrow TLS-trust regression.
 * Follow-up: when a fork of xray-core with only that check removed
 * exists, switch the replace to the fork at v26.11.9+ and re-pin (see
 * {@code xray-mobile/go.mod}).</p>
 *
 * <p>Two things about the generated config that differ from the previous
 * core's output:</p>
 * <ul>
 *   <li>The TUN fd is <b>not</b> in the JSON. Xray-core reads it from
 *       the process environment ({@code xray.tun.fd}, see the
 *       xray-mobile README); the {@code tunFd} parameter here exists
 *       so the call site passes the fd through the same call, and is
 *       validated (&gt; 0) but not embedded. The TUN interface address
 *       (172.19.0.1/30) is likewise assigned by Android's
 *       {@code VpnService.Builder}, not by Xray — the tun inbound has
 *       no address or stack field in Xray (its packet stack is built
 *       into the core; there is no "gvisor stack" option to select).</li>
 *   <li>Traffic counters need the <b>system</b> policy, not just the
 *       level-0 user policy: the outbound counters
 *       ({@code outbound>>>proxy>>>traffic>>>uplink/downlink}) are
 *       gated on {@code policy.system.statsOutboundUplink/Downlink}
 *       (xray-core app/proxyman/outbound/handler.go). The generated
 *       config therefore enables both the level-0 user stats and the
 *       system outbound stats.</li>
 * </ul>
 *
 * <p>Hysteria2, TUIC and WireGuard are <b>no longer supported</b> after
 * the Xray core switch — Xray-core has no such outbounds, so their
 * URIs (and JSON) now throw {@link IllegalArgumentException} instead
 * of producing a config. Unknown protocols / schemes also throw — the
 * service must never start a tunnel with a guessed config.</p>
 *
 * <p>Validation: {@link #validate(String)} does structural checks only.
 * The real config check (full parse by Xray-core) happens in
 * {@code XrayPoint} construction ({@code NewXrayPoint}), before the
 * TUN is established.</p>
 */
public final class ConfigTranslator {

    /** AES-128 key shared with the panel (UTF-8 bytes, 16 chars). */
    public static final String DECRYPT_KEY = "f7(s9dg4yu63/?m#";

    /** Panel usage-report endpoint (also used by MetaVpnService).
     *  Derived from ApiConfig.API_BASE — the single endpoint constant. */
    public static final String USAGE_URL = ApiConfig.API_BASE + "profile/set-usage";

    public static final String PROXY_TAG = "proxy";
    public static final String TUN_ADDRESS = "172.19.0.1/30";
    public static final String TUN_DNS = "172.19.0.2";
    // IPv6 ULA address for the TUN. Without a v6 address + ::/0 route,
    // Android sends IPv6 traffic around the VPN entirely (full-tunnel
    // hole found 2026-12-19: only Telegram, which falls back to IPv4,
    // worked). The address itself is never routed anywhere; it exists
    // so the interface can claim the v6 default route.
    public static final String TUN_ADDRESS_V6 = "fdfe:dcba:9876::1";
    public static final int TUN_PREFIX_V6 = 126;
    // 1280, not 1500: the TUN payload still gets proxy encapsulation on
    // top, and a 1500 MTU black-holes large packets (TLS handshakes) on
    // mobile networks while small packets (Telegram) pass — one of the
    // 2026-12-19 "only Telegram works" causes.
    public static final int TUN_MTU = 1280;
    // Inbound tag stamped on DNS-module queries to the public resolvers
    // (Xray nameserver "tag" -> session inbound tag). A routing rule
    // sends that tag to the proxy outbound, so name resolution travels
    // INSIDE the tunnel instead of direct UDP/53 from the app process,
    // which is poisoned/blocked on Iranian networks.
    public static final String DNS_PROXY_TAG = "dns-proxy";
    // Fixed tun inbound name. Xray invents a "utun<N>" name when this is
    // empty by enumerating system interfaces (net.Interfaces() -> netlink),
    // which the Android app sandbox denies (EPERM) — the exact failure
    // seen on the owner's phone (2026-12-09): "fail to get system
    // interface information: route ip+net: netlinkrib: permission
    // denied". The name is only a log label for the handler (the fd
    // comes from VpnService); Android names the VPN interface tun0, and
    // only one VPN can be active at a time.
    public static final String TUN_NAME = "tun0";

    /** Geodata file names under the working dir (see MetaVpnService). */
    public static final String GEOIP_FILE = "geoip.dat";
    public static final String GEOSITE_FILE = "geosite.dat";

    /**
     * Exact byte sizes of the bundled geodata assets
     * ({@code android/app/src/main/assets/geodata/}). The service
     * (re)copies an asset when the installed copy's size differs, so
     * these MUST be updated together with the asset files. Downloaded
     * 2026-12-09 from v2fly (geoip releases, domain-list-community
     * dlc.dat renamed to geosite.dat):
     * geoip.dat sha256 abfb82e23d03573848fd58c2504813a95ad409abec6e2b234f287a69bae54579;
     * geosite.dat sha256 8ea326363e981660d6cf90ea0d5554f1ed9f8fcfdbb3abee1085a8eaa910dc99.
     */
    public static final long GEOIP_SIZE = 23429025L;
    public static final long GEOSITE_SIZE = 2432421L;

    /**
     * Inline ad/tracker domains used when ad-block is on. These are
     * well-known advertising/analytics/tracking hosts only — never whole
     * content platforms.
     */
    public static final List<String> ADBLOCK_DOMAINS = Arrays.asList(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "google-analytics.com",
            "googletagmanager.com",
            "googletagservices.com",
            "adservice.google.com",
            "pagead2.googlesyndication.com",
            "stats.g.doubleclick.net",
            "ad.doubleclick.net",
            "securepubads.g.doubleclick.net",
            "analytics.yahoo.com",
            "ads.yahoo.com",
            "scorecardresearch.com",
            "quantserve.com",
            "hotjar.com",
            "mixpanel.com",
            "amplitude.com",
            "segment.com",
            "fullstory.com",
            "crazyegg.com",
            "mouseflow.com",
            "advertising.com",
            "adsrvr.org",
            "moatads.com",
            "criteo.com",
            "outbrain.com",
            "taboola.com",
            "amazon-adsystem.com",
            "ads-twitter.com"
    );

    /** Options for the generated config. */
    public static class Options {
        /** Block known ad/tracker domains. */
        public boolean adblock;
        /** Route Iranian domains / IPs direct (not through the proxy). */
        public boolean directIr;
        /**
         * Absolute directory holding cached geodata files
         * ({@code geoip.dat} / {@code geosite.dat}), or null. When a
         * needed file exists the translator emits {@code geoip:} /
         * {@code geosite:} routing rules; otherwise it falls back to
         * the inline {@code .ir} domain rule. Pure {@link java.io.File}
         * existence checks — still unit-testable.
         */
        public String ruleSetDir;

        public Options() {
        }

        public Options(boolean adblock, boolean directIr) {
            this.adblock = adblock;
            this.directIr = directIr;
        }

        public Options(boolean adblock, boolean directIr, String ruleSetDir) {
            this.adblock = adblock;
            this.directIr = directIr;
            this.ruleSetDir = ruleSetDir;
        }
    }

    private ConfigTranslator() {
    }

    // ------------------------------------------------------------------
    // Decryption
    // ------------------------------------------------------------------

    /**
     * Decrypts the panel /connect {@code info} value.
     * Format: {@code base64(ciphertext):base64(iv)}, AES-CBC-128 with the
     * shared key and PKCS7 (= PKCS5) padding.
     *
     * @throws IllegalArgumentException if the format is wrong or the
     *                                  payload cannot be decrypted.
     */
    public static String decryptInfo(String encrypted) {
        if (encrypted == null || encrypted.trim().isEmpty()) {
            throw new IllegalArgumentException("Empty encrypted config");
        }
        String[] parts = encrypted.trim().split(":", 2);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            throw new IllegalArgumentException(
                    "Encrypted config must be base64(ciphertext):base64(iv)");
        }
        byte[] cipherText;
        byte[] iv;
        try {
            cipherText = decodeBase64(parts[0]);
            iv = decodeBase64(parts[1]);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Encrypted config is not valid base64: " + e.getMessage());
        }
        if (iv.length != 16) {
            throw new IllegalArgumentException("Encrypted config has a bad IV length: " + iv.length);
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            SecretKeySpec key = new SecretKeySpec(DECRYPT_KEY.getBytes(StandardCharsets.UTF_8), "AES");
            cipher.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(iv));
            byte[] plain = cipher.doFinal(cipherText);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException(
                    "Could not decrypt config (wrong key or corrupt payload): " + e.getMessage(), e);
        }
    }

    /**
     * Base64 decoder (standard and URL-safe alphabets, padding optional).
     * Implemented here instead of {@code android.util.Base64} so this class
     * stays unit-testable on the host JVM (min SDK 23 has no
     * {@code java.util.Base64}).
     */
    public static byte[] decodeBase64(String input) {
        String s = input.trim().replace('-', '+').replace('_', '/');
        // Strip whitespace that sometimes creeps into share links.
        StringBuilder cleaned = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') {
                cleaned.append(c);
            }
        }
        s = cleaned.toString();
        while (s.length() % 4 != 0) {
            s += "=";
        }
        int pad = 0;
        if (s.endsWith("==")) {
            pad = 2;
        } else if (s.endsWith("=")) {
            pad = 1;
        }
        int len = s.length();
        if (len == 0 || len % 4 != 0) {
            throw new IllegalArgumentException("Invalid base64 length");
        }
        byte[] out = new byte[len * 3 / 4 - pad];
        int outPos = 0;
        for (int i = 0; i < len; i += 4) {
            int b0 = base64Value(s.charAt(i));
            int b1 = base64Value(s.charAt(i + 1));
            int b2 = s.charAt(i + 2) == '=' ? 0 : base64Value(s.charAt(i + 2));
            int b3 = s.charAt(i + 3) == '=' ? 0 : base64Value(s.charAt(i + 3));
            int triple = (b0 << 18) | (b1 << 12) | (b2 << 6) | b3;
            out[outPos++] = (byte) ((triple >> 16) & 0xFF);
            if (outPos < out.length) {
                out[outPos++] = (byte) ((triple >> 8) & 0xFF);
            }
            if (outPos < out.length) {
                out[outPos++] = (byte) (triple & 0xFF);
            }
        }
        return out;
    }

    private static int base64Value(char c) {
        if (c >= 'A' && c <= 'Z') {
            return c - 'A';
        }
        if (c >= 'a' && c <= 'z') {
            return c - 'a' + 26;
        }
        if (c >= '0' && c <= '9') {
            return c - '0' + 52;
        }
        if (c == '+') {
            return 62;
        }
        if (c == '/') {
            return 63;
        }
        throw new IllegalArgumentException("Invalid base64 character: '" + c + "'");
    }

    // ------------------------------------------------------------------
    // Translation entry point
    // ------------------------------------------------------------------

    /**
     * Translates a decrypted /connect payload into an Xray-core JSON
     * config string.
     *
     * @param decryptedPayload the decrypted /connect payload (Xray JSON
     *                         or a share URI).
     * @param options          routing options (ad-block, direct-ir,
     *                         geodata dir).
     * @param tunFd            the detached TUN fd from
     *                         {@code VpnService.Builder.establish()}.
     *                         It is validated here but NOT embedded in
     *                         the JSON — Xray-core reads it from the
     *                         process environment
     *                         ({@code xray.tun.fd}) when the wrapper
     *                         starts the instance.
     * @throws IllegalArgumentException on unknown protocols/schemes,
     *                                  malformed payloads, or a
     *                                  protocol that is no longer
     *                                  supported after the Xray core
     *                                  switch.
     */
    public static String toXrayConfig(String decryptedPayload, Options options, int tunFd) {
        if (decryptedPayload == null || decryptedPayload.trim().isEmpty()) {
            throw new IllegalArgumentException("Empty server config");
        }
        if (tunFd <= 0) {
            throw new IllegalArgumentException("Invalid TUN fd: " + tunFd);
        }
        if (options == null) {
            options = new Options();
        }
        String payload = decryptedPayload.trim();
        JSONObject proxy;
        List<JSONObject> extraOutbounds = Collections.emptyList();
        if (payload.startsWith("{")) {
            JsonTranslation translated = translateXrayJson(payload);
            proxy = translated.proxy;
            extraOutbounds = translated.referenced;
        } else {
            proxy = translateUri(payload);
        }
        // Loud guard, both paths: combinations xray-core genuinely
        // cannot build (REALITY over the wrong transport, XTLS Vision
        // without TLS/REALITY, an encryption string the core cannot
        // parse, an unknown security name) fail HERE with the combination
        // named, never on the phone as a cryptic core error. Plain VLESS
        // / plain Trojan are deliberately NOT rejected — the pinned core
        // (v26.6.27, pre-validator) loads them, and the server defines
        // whether the connection then works.
        validateProxyCombination(proxy);
        return buildXrayConfig(proxy, extraOutbounds, options);
    }

    /**
     * Extracts the proxy server's {host, port} from a decrypted
     * /connect payload (Xray JSON or share URI) — the endpoint a real
     * latency probe must dial. Reuses the same parsers as
     * {@link #toXrayConfig}, so the endpoint is always the one the
     * tunnel would actually use. Returns null when no endpoint can be
     * determined (never throws — a missing endpoint is a missing ping,
     * not a crash).
     */
    public static String[] proxyEndpoint(String decryptedPayload) {
        if (decryptedPayload == null || decryptedPayload.trim().isEmpty()) {
            return null;
        }
        try {
            String payload = decryptedPayload.trim();
            JSONObject proxy = payload.startsWith("{")
                    ? translateXrayJson(payload).proxy
                    : translateUri(payload);
            JSONObject settings = proxy.optJSONObject("settings");
            if (settings == null) {
                return null;
            }
            String protocol = proxy.optString("protocol", "");
            JSONObject first = null;
            if ("vless".equals(protocol) || "vmess".equals(protocol)) {
                JSONArray vnext = settings.optJSONArray("vnext");
                if (vnext != null && vnext.length() > 0) {
                    first = vnext.optJSONObject(0);
                }
            } else if ("trojan".equals(protocol) || "shadowsocks".equals(protocol)) {
                JSONArray servers = settings.optJSONArray("servers");
                if (servers != null && servers.length() > 0) {
                    first = servers.optJSONObject(0);
                }
            }
            if (first == null) {
                return null;
            }
            String host = first.optString("address", "");
            int port = first.optInt("port", 0);
            if (host.isEmpty() || port <= 0 || port > 65535) {
                return null;
            }
            return new String[]{host, String.valueOf(port)};
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Xray JSON input — the proxy outbound is taken AS-IS, plus every
    // outbound it references by tag (dialerProxy chain, 2026-12-10)
    // ------------------------------------------------------------------

    /**
     * Result of translating a source Xray JSON config: the {@code proxy}
     * outbound plus every other outbound it references by tag, carried
     * verbatim from the source JSON so the reference resolves in the
     * built config. Never contains the proxy itself.
     */
    static final class JsonTranslation {
        final JSONObject proxy;
        /** Referenced outbounds, verbatim, in source order. */
        final List<JSONObject> referenced;

        JsonTranslation(JSONObject proxy, List<JSONObject> referenced) {
            this.proxy = proxy;
            this.referenced = referenced;
        }
    }

    /** One tag reference found inside an outbound: the tag + where it was referenced from. */
    private static final class TagReference {
        final String tag;
        final String via;

        TagReference(String tag, String via) {
            this.tag = tag;
            this.via = via;
        }
    }

    /**
     * Translates a source Xray JSON config: the {@code proxy} outbound
     * AS-IS, plus — since 2026-12-10 — every outbound it references by
     * tag, resolved transitively and carried verbatim.
     *
     * <p>Why: the served JSON configs (13/13) have their vless proxy
     * dial through a freedom outbound by tag —
     * {@code streamSettings.sockopt.dialerProxy: "fragment"} (England 5)
     * or {@code "dialer"} (England 2) — and that outbound carries the
     * fragmentation behaviour ({@code settings.fragment}). The old code
     * took ONLY the proxy outbound and rebuilt the rest from scratch,
     * so the reference dangled: the core loaded, the UI showed
     * «متصل», the TUN came up — but the proxy outbound could never
     * dial, so the tunnel passed 0 bytes/s up and down (the exact
     * symptom on the owner's phone; ping still worked because it is a
     * direct TCP probe outside the tunnel). Alpha feeds the whole JSON
     * to Xray, so its fragment outbound stays intact — that is the
     * whole difference.</p>
     *
     * <p>Only REFERENCED outbounds are carried: a source {@code direct}
     * / {@code block} the proxy never names stays behind (the built
     * config has its own stubs for those tags). A referenced tag that
     * is missing from the source JSON fails LOUDLY here with the tag
     * and the reference named — never a built config that loads yet
     * can never dial. {@code dialerProxy} is never stripped: the
     * fragmentation is the anti-censorship behaviour these servers
     * rely on.</p>
     */
    private static JsonTranslation translateXrayJson(String json) {
        JSONObject root;
        try {
            root = new JSONObject(json);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Server config is not valid JSON: " + e.getMessage());
        }
        JSONArray outbounds = root.optJSONArray("outbounds");
        if (outbounds == null) {
            throw new IllegalArgumentException("Xray config has no outbounds array");
        }
        // Index the source outbounds by tag (first occurrence wins).
        Map<String, JSONObject> byTag = new LinkedHashMap<>();
        for (int i = 0; i < outbounds.length(); i++) {
            JSONObject ob = outbounds.optJSONObject(i);
            if (ob != null) {
                String tag = ob.optString("tag", "");
                if (!tag.isEmpty() && !byTag.containsKey(tag)) {
                    byTag.put(tag, ob);
                }
            }
        }
        JSONObject proxy = byTag.get(PROXY_TAG);
        if (proxy == null) {
            throw new IllegalArgumentException("Xray config has no outbound tagged \"proxy\"");
        }
        String protocol = proxy.optString("protocol", "");
        switch (protocol) {
            case "vless":
            case "vmess":
            case "shadowsocks":
            case "trojan":
                if (proxy.optJSONObject("settings") == null) {
                    throw new IllegalArgumentException("Xray proxy outbound has no settings");
                }
                // AS-IS: the panel's converter already produced valid
                // Xray for these protocols (streamSettings included).
                break;
            case "hysteria2":
            case "hy2":
            case "tuic":
            case "wireguard":
                throw new IllegalArgumentException(
                        "Protocol \"" + protocol + "\" is no longer supported after the Xray core switch");
            default:
                throw new IllegalArgumentException(
                        "Unsupported Xray protocol: \"" + protocol + "\" "
                                + "(supported: vless, vmess, shadowsocks, trojan)");
        }
        return new JsonTranslation(proxy, resolveReferencedOutbounds(proxy, byTag));
    }

    /**
     * Resolves every outbound the proxy references by tag, transitively
     * (a referenced outbound may itself reference another). The
     * returned list is in SOURCE order (stable), verbatim objects.
     *
     * @throws IllegalArgumentException naming the referenced tag, the
     *                                  referencing outbound and the
     *                                  reference, when the tag is
     *                                  missing from the source JSON.
     */
    private static List<JSONObject> resolveReferencedOutbounds(
            JSONObject proxy, Map<String, JSONObject> byTag) {
        Set<String> wanted = new LinkedHashSet<>();
        ArrayDeque<JSONObject> pending = new ArrayDeque<>();
        Set<JSONObject> scanned = new HashSet<>();
        pending.add(proxy);
        scanned.add(proxy);
        while (!pending.isEmpty()) {
            JSONObject ob = pending.removeFirst();
            for (TagReference ref : referencedTags(ob)) {
                if (PROXY_TAG.equals(ref.tag)) {
                    continue; // the proxy itself — already in the built config.
                }
                if (!wanted.add(ref.tag)) {
                    continue; // already queued.
                }
                JSONObject target = byTag.get(ref.tag);
                if (target == null) {
                    throw new IllegalArgumentException(
                            "Xray outbound \"" + ob.optString("tag", "?") + "\" references outbound \""
                                    + ref.tag + "\" via " + ref.via + ", but the source config has no "
                                    + "outbound with that tag — the proxy could never dial "
                                    + "(a built config would load yet pass 0 bytes/s)");
                }
                if (scanned.add(target)) {
                    pending.add(target);
                }
            }
        }
        List<JSONObject> referenced = new ArrayList<>();
        for (JSONObject ob : byTag.values()) {
            if (wanted.contains(ob.optString("tag", ""))) {
                referenced.add(ob);
            }
        }
        return referenced;
    }

    /**
     * Tag references inside one outbound object: every string value
     * under a {@code "dialerProxy"} key (sockopt, top-level or inside
     * {@code streamSettings} — found by a recursive walk, so the key's
     * nesting depth does not matter), and every {@code "tag"} value
     * inside a {@code "proxySettings"} object (outbound chaining).
     * The outbound's own {@code "tag"} is never a reference.
     */
    private static List<TagReference> referencedTags(JSONObject ob) {
        List<TagReference> refs = new ArrayList<>();
        collectReferences(ob, refs);
        return refs;
    }

    private static void collectReferences(Object node, List<TagReference> refs) {
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            // Chained dials: {"proxySettings": {"tag": "<outbound>", ...}}.
            JSONObject proxySettings = obj.optJSONObject("proxySettings");
            if (proxySettings != null) {
                String tag = proxySettings.optString("tag", "").trim();
                if (!tag.isEmpty()) {
                    refs.add(new TagReference(tag, "proxySettings.tag"));
                }
            }
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = obj.opt(key);
                if ("dialerProxy".equals(key) && value instanceof String) {
                    String tag = ((String) value).trim();
                    if (!tag.isEmpty()) {
                        refs.add(new TagReference(tag, "sockopt.dialerProxy"));
                    }
                } else {
                    collectReferences(value, refs);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                collectReferences(arr.opt(i), refs);
            }
        }
    }

    // ------------------------------------------------------------------
    // Combination guard — runs on the built proxy outbound (both paths)
    // ------------------------------------------------------------------

    /**
     * Rejects combinations xray-core genuinely cannot build, with the
     * combination named in the error. Source: xray-core
     * {@code infra/conf/transport_internet.go} ({@code StreamConfig.Build}:
     * REALITY only over tcp/splithttp/grpc, unknown security names are
     * rejected) and {@code proxy/vless/outbound/outbound.go} (XTLS Vision
     * needs a TLS/REALITY connection underneath — without one the dial
     * fails cryptically at first use, so it is rejected here instead),
     * plus {@code infra/conf/vless.go} (a VLESS {@code encryption} value
     * that is neither {@code "none"} nor {@code mlkem768x25519plus.*} is
     * rejected at build as "unsupported encryption").
     *
     * <p>Plain VLESS / plain Trojan (security {@code none}, no TLS, no
     * encryption, public address) are deliberately NOT rejected: the
     * pinned core v26.6.27 predates the transport-security validator, so
     * they load, and whether the connection then works is the server's
     * business — never an unsupported-config error.</p>
     *
     * @throws IllegalArgumentException naming the exact combination.
     */
    private static void validateProxyCombination(JSONObject proxy) {
        String protocol = proxy.optString("protocol", "");
        JSONObject stream = proxy.optJSONObject("streamSettings");
        String network = stream == null
                ? "tcp" : firstNonEmpty(stream.optString("network", ""), "tcp");
        String security = stream == null
                ? "none" : firstNonEmpty(stream.optString("security", ""), "none");
        String combo = protocol + " over " + network + " with security " + security;

        if (!"none".equals(security) && !"tls".equals(security) && !"reality".equals(security)) {
            throw new IllegalArgumentException(
                    "Unsupported stream security \"" + security + "\" for " + combo
                            + " (supported: none, tls, reality)");
        }
        if ("reality".equals(security)
                && !"tcp".equals(network) && !"xhttp".equals(network)
                && !"splithttp".equals(network) && !"grpc".equals(network)) {
            throw new IllegalArgumentException(
                    "REALITY is not supported over " + network + " for " + combo
                            + " (xray-core supports REALITY only over tcp, xhttp and grpc)");
        }
        if ("vless".equals(protocol)) {
            String flow = "";
            String encryption = "";
            try {
                JSONObject settings = proxy.optJSONObject("settings");
                if (settings != null) {
                    JSONArray vnext = settings.optJSONArray("vnext");
                    if (vnext != null && vnext.length() > 0) {
                        JSONArray users = vnext.optJSONObject(0).optJSONArray("users");
                        if (users != null && users.length() > 0) {
                            JSONObject user = users.optJSONObject(0);
                            flow = user.optString("flow", "");
                            encryption = user.optString("encryption", "");
                        }
                    }
                }
            } catch (Exception ignored) {
                // Missing user fields: the core will report it at load.
            }
            if ((flow.startsWith("xtls-rprx-vision"))
                    && !"tls".equals(security) && !"reality".equals(security)) {
                throw new IllegalArgumentException(
                        "VLESS flow \"" + flow + "\" requires TLS or REALITY, got " + combo);
            }
            if (!encryption.isEmpty() && !"none".equals(encryption)
                    && !encryption.startsWith("mlkem768x25519plus.")) {
                throw new IllegalArgumentException(
                        "Unsupported VLESS encryption \"" + truncate(encryption, 40) + "\" for "
                                + combo + " (xray-core accepts only \"none\" or "
                                + "\"mlkem768x25519plus.*\")");
            }
        }
    }

    // ------------------------------------------------------------------
    // Share-URI input — parsed into Xray-shaped outbound JSON
    // ------------------------------------------------------------------

    private static JSONObject translateUri(String uriString) {
        String scheme = schemeOf(uriString);
        switch (scheme) {
            case "vless":
                return uriVless(uriString);
            case "vmess":
                return uriVmess(uriString);
            case "trojan":
                return uriTrojan(uriString);
            case "ss":
                return uriShadowsocks(uriString);
            case "hysteria2":
            case "hy2":
            case "tuic":
            case "wireguard":
            case "wg":
                throw new IllegalArgumentException(
                        "Protocol \"" + scheme + "\" is no longer supported after the Xray core switch");
            default:
                throw new IllegalArgumentException(
                        "Unsupported server URI scheme: \"" + scheme + "\" "
                                + "(supported: vless, vmess, trojan, ss)");
        }
    }

    private static String schemeOf(String uriString) {
        int idx = uriString.indexOf("://");
        if (idx <= 0) {
            throw new IllegalArgumentException(
                    "Server config is neither JSON nor a recognised URI: " + truncate(uriString, 40));
        }
        return uriString.substring(0, idx).toLowerCase();
    }

    private static JSONObject uriVless(String uriString) {
        URI uri = parseUri(uriString, "vless");
        String uuid = rawUserInfoUser(uri, "vless uuid");
        Map<String, String> q = parseQuery(uri.getRawQuery());
        String host = requiredHost(uri);
        int port = uri.getPort() > 0 ? uri.getPort() : 443;
        try {
            JSONObject user = new JSONObject();
            user.put("id", uuid);
            // The URI's encryption param, NOT always "none": the 7
            // served servers that speak VLESS encryption carry
            // encryption=mlkem768x25519plus.* — the server holds the
            // seed, and emitting "none" here would make the client send
            // a plain handshake the server rejects (dead server that
            // looks like a translator bug). Plain servers omit the param
            // and get "none".
            user.put("encryption", firstNonEmpty(q.get("encryption"), "none"));
            String flow = q.get("flow");
            if (flow != null && !flow.isEmpty()) {
                user.put("flow", flow);
            }
            JSONObject vnext = new JSONObject();
            vnext.put("address", host);
            vnext.put("port", port);
            vnext.put("users", new JSONArray().put(user));
            JSONObject settings = new JSONObject();
            settings.put("vnext", new JSONArray().put(vnext));
            JSONObject out = new JSONObject();
            out.put("tag", PROXY_TAG);
            out.put("protocol", "vless");
            out.put("settings", settings);
            // Always emit streamSettings, even for plain TCP + security
            // none: an absent streamSettings and an explicit
            // {"network":"tcp","security":"none"} behave the same in the
            // pinned core, but the explicit form states what the server
            // actually is and keeps the proxy shape uniform for the
            // combination guard (and for core.New proof per combination).
            out.put("streamSettings", xrayStreamSettings(q, host));
            return out;
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build vless outbound: " + e.getMessage());
        }
    }

    private static JSONObject uriVmess(String uriString) {
        // vmess://<base64url(json)>
        String b64 = uriString.substring("vmess://".length());
        int hash = b64.indexOf('#');
        if (hash >= 0) {
            b64 = b64.substring(0, hash);
        }
        int query = b64.indexOf('?');
        if (query >= 0) {
            b64 = b64.substring(0, query);
        }
        JSONObject vmess;
        try {
            vmess = new JSONObject(new String(decodeBase64(b64), StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalArgumentException("vmess URI is not valid base64 JSON: " + e.getMessage());
        }
        String address = required(vmess, "add", "vmess server address");
        int port = Integer.parseInt(vmess.optString("port", "443"));
        String uuid = required(vmess, "id", "vmess uuid");
        String net = vmess.optString("net", "tcp");
        String tlsMode = vmess.optString("tls", "none");
        try {
            JSONObject user = new JSONObject();
            user.put("id", uuid);
            int aid = 0;
            try {
                aid = Integer.parseInt(vmess.optString("aid", "0"));
            } catch (NumberFormatException ignored) {
            }
            user.put("alterId", aid);
            user.put("security", vmess.optString("scy", "auto"));
            JSONObject vnext = new JSONObject();
            vnext.put("address", address);
            vnext.put("port", port);
            vnext.put("users", new JSONArray().put(user));
            JSONObject settings = new JSONObject();
            settings.put("vnext", new JSONArray().put(vnext));
            JSONObject out = new JSONObject();
            out.put("tag", PROXY_TAG);
            out.put("protocol", "vmess");
            out.put("settings", settings);
            JSONObject stream = new JSONObject();
            stream.put("network", net);
            if ("tls".equals(tlsMode)) {
                stream.put("security", "tls");
                JSONObject tlsSettings = new JSONObject();
                tlsSettings.put("serverName", firstNonEmpty(vmess.optString("sni", ""), address));
                String fp = vmess.optString("fp", "");
                if (!fp.isEmpty()) {
                    tlsSettings.put("fingerprint", fp);
                }
                stream.put("tlsSettings", tlsSettings);
            } else {
                stream.put("security", "none");
            }
            if ("ws".equals(net)) {
                JSONObject ws = new JSONObject();
                ws.put("path", firstNonEmpty(vmess.optString("path", ""), "/"));
                String hostHdr = firstNonEmpty(vmess.optString("host", ""), vmess.optString("sni", ""));
                if (!hostHdr.isEmpty()) {
                    ws.put("headers", new JSONObject().put("Host", hostHdr));
                }
                stream.put("wsSettings", ws);
            } else if ("grpc".equals(net)) {
                JSONObject grpc = new JSONObject();
                grpc.put("serviceName", vmess.optString("path", ""));
                stream.put("grpcSettings", grpc);
            } else if ("xhttp".equals(net) || "splithttp".equals(net)) {
                JSONObject xhttp = new JSONObject();
                xhttp.put("path", firstNonEmpty(vmess.optString("path", ""), "/"));
                String hostHdr = vmess.optString("host", "");
                if (!hostHdr.isEmpty()) {
                    xhttp.put("host", hostHdr);
                }
                stream.put("network", "xhttp");
                stream.put("xhttpSettings", xhttp);
            }
            out.put("streamSettings", stream);
            return out;
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build vmess outbound: " + e.getMessage());
        }
    }

    private static JSONObject uriTrojan(String uriString) {
        URI uri = parseUri(uriString, "trojan");
        String password = rawUserInfoUser(uri, "trojan password");
        Map<String, String> q = parseQuery(uri.getRawQuery());
        String host = requiredHost(uri);
        int port = uri.getPort() > 0 ? uri.getPort() : 443;
        try {
            JSONObject server = new JSONObject();
            server.put("address", host);
            server.put("port", port);
            server.put("password", password);
            JSONObject settings = new JSONObject();
            settings.put("servers", new JSONArray().put(server));
            JSONObject out = new JSONObject();
            out.put("tag", PROXY_TAG);
            out.put("protocol", "trojan");
            out.put("settings", settings);
            // Trojan is TLS-only in practice.
            JSONObject stream = new JSONObject();
            stream.put("network", firstNonEmpty(q.get("type"), "tcp"));
            stream.put("security", "tls");
            JSONObject tlsSettings = new JSONObject();
            tlsSettings.put("serverName", firstNonEmpty(q.get("sni"), q.get("peer"), host));
            String alpn = q.get("alpn");
            if (alpn != null && !alpn.isEmpty()) {
                tlsSettings.put("alpn", new JSONArray(Arrays.asList(alpn.split(","))));
            }
            String fp = q.get("fp");
            if (fp != null && !fp.isEmpty()) {
                tlsSettings.put("fingerprint", fp);
            }
            // NOTE: Xray-core >= v26.2 removed the "allowInsecure" TLS
            // option — it is deliberately not emitted here.
            stream.put("tlsSettings", tlsSettings);
            applyUriTransportXray(stream, q);
            out.put("streamSettings", stream);
            return out;
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build trojan outbound: " + e.getMessage());
        }
    }

    private static JSONObject uriShadowsocks(String uriString) {
        // Forms: ss://base64(method:password)@host:port[?plugin=...][#name]
        //        ss://base64(method:password@host:port)[#name]
        //        ss://method:password@host:port[#name]  (plain, rare)
        String rest = uriString.substring("ss://".length());
        String fragment = null;
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            fragment = rest.substring(hash + 1);
            rest = rest.substring(0, hash);
        }
        String query = null;
        int qm = rest.indexOf('?');
        if (qm >= 0) {
            query = rest.substring(qm + 1);
            rest = rest.substring(0, qm);
        }
        String method;
        String password;
        String host;
        int port = 8388;
        try {
            if (rest.contains("@")) {
                String[] halves = rest.split("@", 2);
                String auth = halves[0];
                String serverPart = halves[1];
                boolean authWasBase64 = false;
                if (!auth.contains(":")) {
                    String decoded = new String(decodeBase64(auth), StandardCharsets.UTF_8);
                    if (!decoded.contains(":")) {
                        throw new IllegalArgumentException("shadowsocks auth has no method:password");
                    }
                    auth = decoded;
                    authWasBase64 = true;
                }
                String[] mp = auth.split(":", 2);
                // Base64-decoded credentials are literal; a plain (not
                // base64) auth part is percent-decoded instead. Never
                // URLDecoder: it would turn '+' into a space.
                method = authWasBase64 ? mp[0] : percentDecode(mp[0]);
                password = authWasBase64 ? mp[1] : percentDecode(mp[1]);
                String[] hp = splitHostPort(serverPart, 8388);
                host = hp[0];
                port = Integer.parseInt(hp[1]);
            } else {
                String decoded = new String(decodeBase64(rest), StandardCharsets.UTF_8);
                int at = decoded.lastIndexOf('@');
                if (at < 0) {
                    throw new IllegalArgumentException("shadowsocks URI has no server part");
                }
                String auth = decoded.substring(0, at);
                String serverPart = decoded.substring(at + 1);
                String[] mp = auth.split(":", 2);
                if (mp.length != 2) {
                    throw new IllegalArgumentException("shadowsocks auth has no method:password");
                }
                // Whole-string base64 form: credentials are literal.
                method = mp[0];
                password = mp[1];
                String[] hp = splitHostPort(serverPart, 8388);
                host = hp[0];
                port = Integer.parseInt(hp[1]);
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not parse shadowsocks URI: " + e.getMessage());
        }
        if (host == null || host.isEmpty()) {
            throw new IllegalArgumentException("shadowsocks URI has no server address");
        }
        try {
            JSONObject server = new JSONObject();
            server.put("address", host);
            server.put("port", port);
            server.put("method", method);
            server.put("password", password);
            // NOTE: Xray's shadowsocks settings have no plugin field
            // (v2ray-plugin etc.) — a ?plugin= query is ignored rather
            // than guessed at.
            JSONObject settings = new JSONObject();
            settings.put("servers", new JSONArray().put(server));
            JSONObject out = new JSONObject();
            out.put("tag", PROXY_TAG);
            out.put("protocol", "shadowsocks");
            out.put("settings", settings);
            return out;
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build shadowsocks outbound: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Xray streamSettings builders (share-link query params -> Xray)
    // ------------------------------------------------------------------

    /**
     * Builds Xray {@code streamSettings} from the common share-link
     * query params (vless). Always returns a streamSettings object —
     * including {@code {"network":"tcp","security":"none"}} for plain
     * TCP — so the proxy shape is uniform and the combination guard
     * sees the real security (an absent streamSettings hid it).
     */
    private static JSONObject xrayStreamSettings(Map<String, String> q, String host)
            throws JSONException {
        String security = firstNonEmpty(q.get("security"), "none");
        String type = firstNonEmpty(q.get("type"), "tcp");
        JSONObject stream = new JSONObject();
        stream.put("network", type);
        stream.put("security", security);
        if ("reality".equals(security)) {
            JSONObject reality = new JSONObject();
            reality.put("serverName", firstNonEmpty(q.get("sni"), host));
            reality.put("publicKey", firstNonEmpty(q.get("pbk"), ""));
            reality.put("shortId", firstNonEmpty(q.get("sid"), ""));
            reality.put("fingerprint", firstNonEmpty(q.get("fp"), "chrome"));
            stream.put("realitySettings", reality);
        } else if ("tls".equals(security)) {
            JSONObject tlsSettings = new JSONObject();
            tlsSettings.put("serverName", firstNonEmpty(q.get("sni"), host));
            String alpn = q.get("alpn");
            if (alpn != null && !alpn.isEmpty()) {
                tlsSettings.put("alpn", new JSONArray(Arrays.asList(alpn.split(","))));
            }
            String fp = q.get("fp");
            if (fp != null && !fp.isEmpty()) {
                tlsSettings.put("fingerprint", fp);
            }
            // NOTE: Xray-core >= v26.2 removed "allowInsecure" — not emitted.
            stream.put("tlsSettings", tlsSettings);
        }
        applyUriTransportXray(stream, q);
        return stream;
    }

    /** Transport settings from the common share-link query params. */
    private static void applyUriTransportXray(JSONObject stream, Map<String, String> q)
            throws JSONException {
        String type = firstNonEmpty(q.get("type"), "tcp");
        if ("ws".equals(type)) {
            JSONObject ws = new JSONObject();
            ws.put("path", firstNonEmpty(q.get("path"), "/"));
            String hostHdr = firstNonEmpty(q.get("host"), q.get("sni"));
            if (hostHdr != null && !hostHdr.isEmpty()) {
                ws.put("headers", new JSONObject().put("Host", hostHdr));
            }
            stream.put("wsSettings", ws);
        } else if ("grpc".equals(type)) {
            JSONObject grpc = new JSONObject();
            grpc.put("serviceName", firstNonEmpty(q.get("serviceName"), ""));
            stream.put("grpcSettings", grpc);
        } else if ("xhttp".equals(type) || "splithttp".equals(type)) {
            // Xray speaks XHTTP natively (network "xhttp").
            stream.put("network", "xhttp");
            JSONObject xhttp = new JSONObject();
            xhttp.put("path", firstNonEmpty(q.get("path"), "/"));
            String hostHdr = firstNonEmpty(q.get("host"), q.get("sni"));
            if (hostHdr != null && !hostHdr.isEmpty()) {
                xhttp.put("host", hostHdr);
            }
            stream.put("xhttpSettings", xhttp);
        } else if ("httpupgrade".equals(type)) {
            JSONObject settings = new JSONObject();
            settings.put("path", firstNonEmpty(q.get("path"), "/"));
            stream.put("httpupgradeSettings", settings);
        } else if ("tcp".equals(type) && "http".equals(q.get("headerType"))) {
            JSONObject tcp = new JSONObject();
            JSONObject header = new JSONObject();
            header.put("type", "http");
            JSONObject request = new JSONObject();
            String path = firstNonEmpty(q.get("path"), "/");
            request.put("path", new JSONArray().put(path));
            String hostHdr = firstNonEmpty(q.get("host"), q.get("sni"));
            if (hostHdr != null && !hostHdr.isEmpty()) {
                request.put("headers", new JSONObject().put("Host", new JSONArray().put(hostHdr)));
            }
            header.put("request", request);
            tcp.put("header", header);
            stream.put("tcpSettings", tcp);
        }
        // Other networks (kcp, quic, ...): the "network" value above is
        // passed through and Xray validates it at load time.
    }

    // ------------------------------------------------------------------
    // URI helpers shared by the per-scheme parsers
    // ------------------------------------------------------------------

    private static URI parseUri(String uriString, String scheme) {
        try {
            return new URI(uriString);
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not parse " + scheme + " URI: " + e.getMessage());
        }
    }

    private static String rawUserInfoUser(URI uri, String what) {
        String raw = uri.getRawUserInfo();
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("URI has no userinfo (" + what + ")");
        }
        // vless/trojan put the id/password before any ':'; percent-decode
        // it (NOT URLDecoder: that turns '+' into a space and would
        // corrupt passwords/keys containing '+').
        int colon = raw.indexOf(':');
        String first = colon >= 0 ? raw.substring(0, colon) : raw;
        return percentDecode(first);
    }

    private static String requiredHost(URI uri) {
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            throw new IllegalArgumentException("URI has no server address");
        }
        return host;
    }

    /** Splits "host:port" (or "[v6]:port" / bare host) without java.net.URI. */
    private static String[] splitHostPort(String serverPart, int defaultPort) {
        String host = serverPart;
        int port = defaultPort;
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            if (close < 0) {
                throw new IllegalArgumentException("Bad IPv6 server part: " + serverPart);
            }
            String after = host.substring(close + 1);
            host = host.substring(1, close);
            if (after.startsWith(":")) {
                port = Integer.parseInt(after.substring(1));
            }
        } else {
            int colon = host.lastIndexOf(':');
            if (colon >= 0) {
                port = Integer.parseInt(host.substring(colon + 1));
                host = host.substring(0, colon);
            }
        }
        return new String[]{host, String.valueOf(port)};
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> out = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return out;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? urlDecode(pair.substring(0, eq)) : urlDecode(pair);
            String value = eq >= 0 ? urlDecode(pair.substring(eq + 1)) : "";
            if (!out.containsKey(key)) {
                out.put(key, value);
            }
        }
        return out;
    }

    private static String urlDecode(String s) {
        if (s == null) {
            return "";
        }
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s; // UTF-8 is always present; unreachable in practice.
        }
    }

    /**
     * Percent-decodes a URI component (%XX → byte, UTF-8), leaving '+'
     * untouched. Unlike {@link URLDecoder}, this is correct for userinfo,
     * passwords, keys and fragments — form-encoding's '+'-means-space
     * rule applies only to query strings (handled by {@link #urlDecode}).
     */
    private static String percentDecode(String s) {
        if (s == null) {
            return "";
        }
        byte[] bytes = new byte[s.length()];
        int len = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    bytes[len++] = (byte) ((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            bytes[len++] = (byte) c;
        }
        return new String(bytes, 0, len, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // Xray config assembly
    // ------------------------------------------------------------------

    private static String buildXrayConfig(
            JSONObject proxy, List<JSONObject> extraOutbounds, Options options) {
        try {
            JSONObject config = new JSONObject();

            JSONObject log = new JSONObject();
            log.put("loglevel", "warning");
            config.put("log", log);

            // Stats + policy. The level-0 user stats AND the system
            // outbound stats are both enabled: the per-outbound traffic
            // counters the service polls
            // (outbound>>>proxy>>>traffic>>>uplink/downlink) are gated
            // on the SYSTEM policy (xray-core
            // app/proxyman/outbound/handler.go), not on the user level.
            config.put("stats", new JSONObject());
            JSONObject policy = new JSONObject();
            JSONObject levels = new JSONObject();
            JSONObject level0 = new JSONObject();
            level0.put("statsUserUplink", true);
            level0.put("statsUserDownlink", true);
            levels.put("0", level0);
            policy.put("levels", levels);
            JSONObject system = new JSONObject();
            system.put("statsInboundUplink", true);
            system.put("statsInboundDownlink", true);
            system.put("statsOutboundUplink", true);
            system.put("statsOutboundDownlink", true);
            policy.put("system", system);
            config.put("policy", policy);

            // --- DNS: public resolvers reached THROUGH the proxy.
            // Each server carries DNS_PROXY_TAG; Xray stamps that tag as
            // the inbound tag of the DNS module's own queries, and the
            // first routing rule sends that tag to the proxy outbound.
            // Before 2026-12-19 these were bare strings, so queries left
            // the app process directly (the app is excluded from its own
            // TUN) as UDP/53 to 1.1.1.1/8.8.8.8 — poisoned/blocked on
            // Iranian networks, so apps could not resolve anything and
            // only Telegram (hardcoded DC IPs, no DNS) worked.
            // No bootstrap loop: the proxy outbound dials its server
            // with the system resolver of the excluded app process
            // (underlying network), never through this DNS module —
            // nothing here sets sockopt.domainStrategy to UseIP.
            // Iranian domains resolve via the system DNS when direct-ir
            // is on, so their answers stay correct; that server is
            // deliberately untagged (local resolver, direct).
            JSONObject dns = new JSONObject();
            JSONArray dnsServers = new JSONArray();
            if (options.directIr) {
                JSONObject localDns = new JSONObject();
                localDns.put("address", "localhost");
                JSONArray domains = new JSONArray();
                domains.put("domain:ir");
                if (geodataAvailable(options, GEOSITE_FILE)) {
                    domains.put("geosite:category-ir");
                }
                localDns.put("domains", domains);
                dnsServers.put(localDns);
            }
            for (String resolver : new String[] {"1.1.1.1", "8.8.8.8"}) {
                JSONObject server = new JSONObject();
                server.put("address", resolver);
                server.put("tag", DNS_PROXY_TAG);
                dnsServers.put(server);
            }
            dns.put("servers", dnsServers);
            dns.put("queryStrategy", "UseIPv4");
            config.put("dns", dns);

            // --- TUN inbound. No address and no stack field exist in
            // Xray's tun config: the interface address (172.19.0.1/30)
            // is assigned by Android's VpnService.Builder, the fd
            // arrives via the xray.tun.fd environment variable (see
            // xray-mobile), and the packet stack is built into the
            // core. Sniffing lets the router see http/tls hostnames.
            // The name MUST be set (see TUN_NAME): an empty name makes
            // Xray enumerate system interfaces to invent one, which the
            // Android sandbox denies and connect fails.
            JSONObject tun = new JSONObject();
            tun.put("tag", "tun-in");
            tun.put("protocol", "tun");
            JSONObject tunSettings = new JSONObject();
            tunSettings.put("name", TUN_NAME);
            tunSettings.put("mtu", TUN_MTU);
            tun.put("settings", tunSettings);
            JSONObject sniffing = new JSONObject();
            sniffing.put("enabled", true);
            // "quic" included so HTTP/3 (UDP/443) hostnames are visible
            // to domain routing (ad-block / direct-ir) too; supported by
            // the pinned core's SniffingConfig.Build.
            sniffing.put("destOverride", new JSONArray(Arrays.asList("http", "tls", "quic")));
            tun.put("sniffing", sniffing);
            JSONArray inbounds = new JSONArray();
            inbounds.put(tun);
            config.put("inbounds", inbounds);

            // --- Outbounds. "proxy" is FIRST: it is also the dispatcher's
            // default handler when no routing rule matches.
            JSONArray outbounds = new JSONArray();
            outbounds.put(proxy);
            // Outbounds the proxy references by tag, carried verbatim
            // from the source JSON (dialerProxy chain, 2026-12-10):
            // e.g. the freedom outbound tagged "fragment"/"dialer"
            // whose fragment settings the proxy's dials must pass
            // through. A referenced outbound whose tag collides with a
            // built-in (direct/block/dns) REPLACES that built-in stub
            // below — the source's definition is the one the proxy
            // expects — instead of duplicating the tag (Xray rejects
            // duplicate outbound tags at instance creation).
            Map<String, JSONObject> referencedBuiltins = new LinkedHashMap<>();
            if (extraOutbounds != null) {
                for (JSONObject extra : extraOutbounds) {
                    if (extra == null) {
                        continue;
                    }
                    String tag = extra.optString("tag", "");
                    if (tag.isEmpty() || PROXY_TAG.equals(tag)) {
                        continue;
                    }
                    if ("direct".equals(tag) || "block".equals(tag) || "dns".equals(tag)) {
                        referencedBuiltins.put(tag, extra);
                    } else {
                        outbounds.put(extra);
                    }
                }
            }
            JSONObject direct = referencedBuiltins.get("direct");
            if (direct == null) {
                direct = new JSONObject();
                direct.put("tag", "direct");
                direct.put("protocol", "freedom");
            }
            outbounds.put(direct);
            JSONObject block = referencedBuiltins.get("block");
            if (block == null) {
                block = new JSONObject();
                block.put("tag", "block");
                block.put("protocol", "blackhole");
            }
            outbounds.put(block);
            JSONObject dnsOut = referencedBuiltins.get("dns");
            if (dnsOut == null) {
                dnsOut = new JSONObject();
                dnsOut.put("tag", "dns");
                dnsOut.put("protocol", "dns");
            }
            outbounds.put(dnsOut);
            config.put("outbounds", outbounds);

            // --- Routing. First match wins, so order matters.
            JSONObject routing = new JSONObject();
            routing.put("domainStrategy", "IPIfNonMatch");
            JSONArray rules = new JSONArray();
            // The DNS module's own queries to the public resolvers go
            // through the proxy. This MUST precede the port-53 rule:
            // those queries are also port 53, and matching the dns
            // outbound first would loop them back into the DNS module.
            JSONObject dnsProxyRule = new JSONObject();
            dnsProxyRule.put("type", "field");
            dnsProxyRule.put("inboundTag", new JSONArray(Arrays.asList(DNS_PROXY_TAG)));
            dnsProxyRule.put("outboundTag", PROXY_TAG);
            rules.put(dnsProxyRule);
            // DNS requests (port 53 from the TUN) go to the dns outbound.
            JSONObject dnsRule = new JSONObject();
            dnsRule.put("type", "field");
            dnsRule.put("port", "53");
            dnsRule.put("outboundTag", "dns");
            rules.put(dnsRule);
            // Private IPs never leave the device through the proxy.
            // Literal CIDRs — NOT "geoip:private": a geoip: rule makes
            // Xray open geoip.dat while BUILDING the router, so the
            // config would fail to load on a fresh install before the
            // geodata download has ever run (proven by LoadJSONConfig).
            JSONObject privateRule = new JSONObject();
            privateRule.put("type", "field");
            privateRule.put("ip", new JSONArray(Arrays.asList(
                    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
                    "127.0.0.0/8", "::1/128", "fc00::/7", "fe80::/10")));
            privateRule.put("outboundTag", "direct");
            rules.put(privateRule);
            if (options.adblock) {
                JSONObject adRule = new JSONObject();
                adRule.put("type", "field");
                JSONArray domains = new JSONArray();
                for (String d : ADBLOCK_DOMAINS) {
                    // "domain:example.com" matches the domain and all
                    // of its subdomains (xray-core strmatcher).
                    domains.put("domain:" + d);
                }
                adRule.put("domain", domains);
                adRule.put("outboundTag", "block");
                rules.put(adRule);
            }
            if (options.directIr) {
                // Separate rules per matcher: Xray ANDs the fields of a
                // single field rule (ConditionChan.Apply), so the old
                // combined domain+geoip+geosite rule only matched traffic
                // satisfying ALL of them at once — direct-ir effectively
                // never matched when geodata was present.
                // ".ir" suffix, always: "domain:ir" matches ir and *.ir.
                JSONObject irDomainRule = new JSONObject();
                irDomainRule.put("type", "field");
                irDomainRule.put("domain", new JSONArray(Arrays.asList("domain:ir")));
                irDomainRule.put("outboundTag", "direct");
                rules.put(irDomainRule);
                // Plus geoip:ir / geosite:category-ir when the geodata
                // files are actually cached.
                // NOTE: "geoip"/"geosite" are NOT routing-rule fields in
                // xray-core — infra/conf parseFieldRule has no such keys
                // and silently drops them (the old combined rule's geo
                // matchers therefore never existed; only its domain
                // matcher worked). The real forms are ip:["geoip:ir"]
                // and domain:["geosite:category-ir"].
                if (geodataAvailable(options, GEOIP_FILE)) {
                    JSONObject irGeoipRule = new JSONObject();
                    irGeoipRule.put("type", "field");
                    irGeoipRule.put("ip", new JSONArray(Arrays.asList("geoip:ir")));
                    irGeoipRule.put("outboundTag", "direct");
                    rules.put(irGeoipRule);
                }
                if (geodataAvailable(options, GEOSITE_FILE)) {
                    JSONObject irGeositeRule = new JSONObject();
                    irGeositeRule.put("type", "field");
                    irGeositeRule.put("domain",
                            new JSONArray(Arrays.asList("geosite:category-ir")));
                    irGeositeRule.put("outboundTag", "direct");
                    rules.put(irGeositeRule);
                }
            }
            // Catch-all: anything unmatched goes through the proxy.
            // "network": "tcp,udp" is REQUIRED, not decoration: xray-core
            // app/router (BuildCondition) rejects a rule with no
            // effective fields at instance creation ("this rule has no
            // effective fields") — a bare {"type", "field", "outboundTag"}
            // parses fine (LoadJSONConfig passes) and then fails
            // core.New on the phone. tcp,udp matches all TUN traffic.
            JSONObject finalRule = new JSONObject();
            finalRule.put("type", "field");
            finalRule.put("network", "tcp,udp");
            finalRule.put("outboundTag", PROXY_TAG);
            rules.put(finalRule);
            assertRulesHaveEffectiveFields(rules);
            routing.put("rules", rules);
            config.put("routing", routing);

            return config.toString();
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build Xray config: " + e.getMessage());
        }
    }

    private static boolean geodataAvailable(Options options, String fileName) {
        if (options == null || options.ruleSetDir == null || options.ruleSetDir.isEmpty()) {
            return false;
        }
        return new File(options.ruleSetDir, fileName).isFile();
    }

    /**
     * Match fields xray-core's router counts as effective
     * (app/router BuildCondition adds one matcher per field; a rule
     * with none is rejected at core.New with "this rule has no
     * effective fields"). Every rule the translator emits must carry
     * at least one non-empty field from this set — the guard makes an
     * empty rule impossible at config-build time instead of failing
     * on the phone at instance creation.
     */
    // Exactly the keys infra/conf parseFieldRule reads. "geoip",
    // "geosite" and "localOS" are NOT among them — the parser drops
    // unknown keys silently, so counting them here once let a rule
    // with no real matcher through to core.New (2026-12-19).
    private static final java.util.Set<String> RULE_MATCH_FIELDS =
            new java.util.HashSet<>(Arrays.asList(
                    "domain", "domains", "ip", "port", "network",
                    "source", "sourceIP", "sourcePort", "user",
                    "inboundTag", "protocol", "attrs", "localIP",
                    "localPort", "process", "vlessRoute"));

    private static void assertRulesHaveEffectiveFields(JSONArray rules) {
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (rule == null) {
                throw new IllegalArgumentException("Routing rule " + i + " is not an object");
            }
            boolean effective = false;
            for (String field : RULE_MATCH_FIELDS) {
                if (rule.has(field)) {
                    Object v = rule.opt(field);
                    if (v instanceof JSONArray) {
                        if (((JSONArray) v).length() > 0) {
                            effective = true;
                            break;
                        }
                    } else if (v instanceof JSONObject) {
                        if (((JSONObject) v).length() > 0) {
                            effective = true;
                            break;
                        }
                    } else if (v instanceof String) {
                        if (!((String) v).isEmpty()) {
                            effective = true;
                            break;
                        }
                    } else if (v != null) {
                        effective = true;
                        break;
                    }
                }
            }
            if (!effective) {
                throw new IllegalArgumentException(
                        "Routing rule " + i + " has no effective fields: " + rule);
            }
        }
    }

    // ------------------------------------------------------------------
    // Structural validation (no core dependency — see class javadoc)
    // ------------------------------------------------------------------

    /**
     * Structural validation of a generated Xray config: valid JSON, tun
     * inbound, dns section, stats section, outbounds incl.
     * proxy/direct/block/dns, and routing rules. The full Xray-core
     * parse happens in {@code XrayPoint} construction.
     *
     * @throws IllegalArgumentException describing the first problem found.
     */
    public static void validate(String xrayJson) {
        if (xrayJson == null || xrayJson.trim().isEmpty()) {
            throw new IllegalArgumentException("Empty Xray config");
        }
        JSONObject root;
        try {
            root = new JSONObject(xrayJson);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Xray config is not valid JSON: " + e.getMessage());
        }
        JSONArray inbounds = root.optJSONArray("inbounds");
        boolean hasTun = false;
        if (inbounds != null) {
            for (int i = 0; i < inbounds.length(); i++) {
                JSONObject in = inbounds.optJSONObject(i);
                if (in != null && "tun".equals(in.optString("protocol"))) {
                    hasTun = true;
                }
            }
        }
        if (!hasTun) {
            throw new IllegalArgumentException("Xray config has no tun inbound");
        }
        if (!root.has("dns")) {
            throw new IllegalArgumentException("Xray config has no dns section");
        }
        if (!root.has("stats")) {
            throw new IllegalArgumentException("Xray config has no stats section");
        }
        JSONArray outbounds = root.optJSONArray("outbounds");
        boolean hasProxy = false;
        boolean hasDirect = false;
        boolean hasBlock = false;
        boolean hasDnsOut = false;
        if (outbounds != null) {
            for (int i = 0; i < outbounds.length(); i++) {
                JSONObject ob = outbounds.optJSONObject(i);
                if (ob == null) {
                    continue;
                }
                switch (ob.optString("tag")) {
                    case PROXY_TAG:
                        hasProxy = true;
                        break;
                    case "direct":
                        hasDirect = true;
                        break;
                    case "block":
                        hasBlock = true;
                        break;
                    case "dns":
                        hasDnsOut = true;
                        break;
                    default:
                        break;
                }
            }
        }
        if (!hasProxy) {
            throw new IllegalArgumentException("Xray config has no proxy outbound");
        }
        if (!hasDirect || !hasBlock || !hasDnsOut) {
            throw new IllegalArgumentException(
                    "Xray config is missing direct/block/dns outbounds");
        }
        JSONObject routing = root.optJSONObject("routing");
        if (routing == null || routing.optJSONArray("rules") == null) {
            throw new IllegalArgumentException("Xray config has no routing rules");
        }
    }

    // ------------------------------------------------------------------
    // Small JSON helpers
    // ------------------------------------------------------------------

    private static JSONObject firstOf(JSONObject parent, String arrayKey) {
        if (parent == null) {
            throw new IllegalArgumentException("Missing object for \"" + arrayKey + "\"");
        }
        JSONArray arr = parent.optJSONArray(arrayKey);
        if (arr == null || arr.length() == 0) {
            throw new IllegalArgumentException("Missing array \"" + arrayKey + "\"");
        }
        JSONObject first = arr.optJSONObject(0);
        if (first == null) {
            throw new IllegalArgumentException("Empty entry in \"" + arrayKey + "\"");
        }
        return first;
    }

    private static String required(JSONObject obj, String key, String what) {
        String value = obj.optString(key, "");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Missing " + what + " (\"" + key + "\")");
        }
        return value;
    }

    private static String optString(JSONObject obj, String key, String fallback) {
        String value = obj.optString(key, "");
        return value.isEmpty() ? fallback : value;
    }

    private static String firstString(JSONObject obj, String key) {
        Object v = obj.opt(key);
        if (v instanceof String) {
            return (String) v;
        }
        if (v instanceof JSONArray) {
            JSONArray arr = (JSONArray) v;
            return arr.length() > 0 ? arr.optString(0, "") : "";
        }
        return "";
    }

    /** Accepts either a JSON string ("h2,http/1.1") or an array. */
    private static JSONArray optStringArray(JSONObject obj, String key) {
        Object v = obj.opt(key);
        if (v instanceof JSONArray) {
            return (JSONArray) v;
        }
        if (v instanceof String) {
            String s = (String) v;
            if (s.isEmpty()) {
                return null;
            }
            return new JSONArray(Arrays.asList(s.split(",")));
        }
        return null;
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.isEmpty()) {
                return v;
            }
        }
        return "";
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
