package com.meta.vpn;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
 * raw share URI (trojan / hysteria2 / tuic / wireguard / anything the
 * converter does not know — it returns the URI unchanged).</p>
 *
 * <p>Output: a sing-box 1.14.x JSON config string with a TUN inbound,
 * DoH DNS, direct/block/dns-out outbounds and the app's routing rules
 * (ad-block, .ir direct). WireGuard is emitted as a top-level
 * {@code endpoints} entry, never as an outbound (sing-box &gt;= 1.12).</p>
 *
 * <p>Unknown protocols / schemes throw {@link IllegalArgumentException}
 * with a clear message — the service must never start a tunnel with a
 * guessed config.</p>
 *
 * <p>Validation: {@link #validate(String)} does structural checks only.
 * The real libbox check ({@code Libbox.checkConfig}) lives in
 * {@link MetaVpnService} because the libbox AAR is not on the unit-test
 * classpath.</p>
 */
public final class ConfigTranslator {

    /** AES-128 key shared with the panel (UTF-8 bytes, 16 chars). */
    public static final String DECRYPT_KEY = "f7(s9dg4yu63/?m#";

    /** Panel usage-report endpoint (also used by MetaVpnService). */
    public static final String USAGE_URL = "https://meta.socialito.shop/meta-api/profile/set-usage";

    public static final String PROXY_TAG = "proxy";
    public static final String TUN_ADDRESS = "172.19.0.1/30";
    public static final String TUN_DNS = "172.19.0.2";
    public static final int TUN_MTU = 1500;

    /** Rule-set file names under the libbox working dir (see MetaVpnService). */
    public static final String RULESET_GEOSITE_IR = "geosite-ir.srs";
    public static final String RULESET_GEOIP_IR = "geoip-ir.srs";
    public static final String RULESET_ADS = "geosite-category-ads-all.srs";

    /**
     * Inline ad/tracker domains used when the ads rule-set file is not
     * available (or ad-block is on but the download failed). These are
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
         * Absolute directory holding cached *.srs rule-set files, or null.
         * When a needed file exists it is referenced as a {@code type: local}
         * rule set; otherwise the translator falls back to inline
         * {@code domain_suffix} rules. Pure {@link java.io.File} existence
         * checks — still unit-testable.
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
     * Translates a decrypted /connect payload into a sing-box 1.14.x
     * config JSON string.
     *
     * @throws IllegalArgumentException on unknown protocols/schemes or
     *                                  malformed payloads.
     */
    public static String toSingBoxConfig(String decryptedPayload, Options options) {
        if (decryptedPayload == null || decryptedPayload.trim().isEmpty()) {
            throw new IllegalArgumentException("Empty server config");
        }
        if (options == null) {
            options = new Options();
        }
        String payload = decryptedPayload.trim();
        ProxyResult proxy;
        if (payload.startsWith("{")) {
            proxy = translateXrayJson(payload);
        } else {
            proxy = translateUri(payload);
        }
        return buildConfig(proxy, options);
    }

    /** Holds either a sing-box outbound or a WireGuard endpoint. */
    private static class ProxyResult {
        JSONObject outbound; // null for WireGuard
        JSONObject endpoint; // non-null only for WireGuard
    }

    // ------------------------------------------------------------------
    // Xray JSON input
    // ------------------------------------------------------------------

    private static ProxyResult translateXrayJson(String json) {
        JSONObject root;
        try {
            root = new JSONObject(json);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Server config is not valid JSON: " + e.getMessage());
        }
        // WireGuard carried as JSON: {"private_key": "...", "peers": [...]}
        // (the panel has no converter branch for it, but accept it if seen).
        if (root.has("peers") && (root.has("private_key") || root.has("privateKey"))) {
            return wireGuardEndpointFromJson(root);
        }
        JSONArray outbounds = root.optJSONArray("outbounds");
        if (outbounds == null) {
            throw new IllegalArgumentException("Xray config has no outbounds array");
        }
        JSONObject proxy = null;
        for (int i = 0; i < outbounds.length(); i++) {
            JSONObject ob = outbounds.optJSONObject(i);
            if (ob != null && PROXY_TAG.equals(ob.optString("tag"))) {
                proxy = ob;
                break;
            }
        }
        if (proxy == null) {
            throw new IllegalArgumentException("Xray config has no outbound tagged \"proxy\"");
        }
        String protocol = proxy.optString("protocol", "");
        JSONObject settings = proxy.optJSONObject("settings");
        JSONObject stream = proxy.optJSONObject("streamSettings");
        if (settings == null) {
            throw new IllegalArgumentException("Xray proxy outbound has no settings");
        }
        ProxyResult result = new ProxyResult();
        switch (protocol) {
            case "vless":
                result.outbound = xrayVless(settings, stream);
                break;
            case "vmess":
                result.outbound = xrayVmess(settings, stream);
                break;
            case "shadowsocks":
                result.outbound = xrayShadowsocks(settings);
                break;
            case "trojan":
                result.outbound = xrayTrojan(settings, stream);
                break;
            default:
                throw new IllegalArgumentException(
                        "Unsupported Xray protocol: \"" + protocol + "\" "
                                + "(supported: vless, vmess, shadowsocks, trojan)");
        }
        return result;
    }

    private static JSONObject xrayVless(JSONObject settings, JSONObject stream) {
        JSONObject vnext = firstOf(settings, "vnext");
        JSONObject user = firstOf(vnext, "users");
        String address = required(vnext, "address", "vless server address");
        int port = vnext.optInt("port", 443);
        String uuid = required(user, "id", "vless uuid");
        JSONObject out = new JSONObject();
        try {
            out.put("type", "vless");
            out.put("tag", PROXY_TAG);
            out.put("server", address);
            out.put("server_port", port);
            out.put("uuid", uuid);
            String flow = user.optString("flow", "");
            if (!flow.isEmpty()) {
                out.put("flow", flow);
            }
            applyStreamSettings(out, stream);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build vless outbound: " + e.getMessage());
        }
        return out;
    }

    private static JSONObject xrayVmess(JSONObject settings, JSONObject stream) {
        JSONObject vnext = firstOf(settings, "vnext");
        JSONObject user = firstOf(vnext, "users");
        String address = required(vnext, "address", "vmess server address");
        int port = vnext.optInt("port", 443);
        String uuid = required(user, "id", "vmess uuid");
        JSONObject out = new JSONObject();
        try {
            out.put("type", "vmess");
            out.put("tag", PROXY_TAG);
            out.put("server", address);
            out.put("server_port", port);
            out.put("uuid", uuid);
            out.put("security", user.optString("security", "auto"));
            out.put("alter_id", user.optInt("alterId", 0));
            applyStreamSettings(out, stream);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build vmess outbound: " + e.getMessage());
        }
        return out;
    }

    private static JSONObject xrayShadowsocks(JSONObject settings) {
        JSONObject server = firstOf(settings, "servers");
        String address = required(server, "address", "shadowsocks server address");
        int port = server.optInt("port", 8388);
        String method = required(server, "method", "shadowsocks method");
        String password = required(server, "password", "shadowsocks password");
        JSONObject out = new JSONObject();
        try {
            out.put("type", "shadowsocks");
            out.put("tag", PROXY_TAG);
            out.put("server", address);
            out.put("server_port", port);
            out.put("method", method);
            out.put("password", password);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build shadowsocks outbound: " + e.getMessage());
        }
        return out;
    }

    private static JSONObject xrayTrojan(JSONObject settings, JSONObject stream) {
        JSONObject server = firstOf(settings, "servers");
        String address = required(server, "address", "trojan server address");
        int port = server.optInt("port", 443);
        String password = required(server, "password", "trojan password");
        JSONObject out = new JSONObject();
        try {
            out.put("type", "trojan");
            out.put("tag", PROXY_TAG);
            out.put("server", address);
            out.put("server_port", port);
            out.put("password", password);
            applyStreamSettings(out, stream);
            // Trojan is TLS-only in practice; if the stream carried no TLS
            // info, enable TLS against the server address.
            if (!out.has("tls")) {
                JSONObject tls = new JSONObject();
                tls.put("enabled", true);
                tls.put("server_name", address);
                out.put("tls", tls);
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build trojan outbound: " + e.getMessage());
        }
        return out;
    }

    /**
     * Maps Xray streamSettings (network/security + per-network settings)
     * onto sing-box {@code tls} / {@code transport}.
     */
    private static void applyStreamSettings(JSONObject out, JSONObject stream) throws JSONException {
        if (stream == null) {
            return;
        }
        String network = stream.optString("network", "tcp");
        String security = stream.optString("security", "none");

        // --- TLS ---
        if ("reality".equals(security)) {
            JSONObject reality = stream.optJSONObject("realitySettings");
            if (reality == null) {
                throw new IllegalArgumentException("REALITY security without realitySettings");
            }
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            tls.put("server_name", optString(reality, "serverName", out.optString("server", "")));
            JSONObject utls = new JSONObject();
            utls.put("enabled", true);
            utls.put("fingerprint", optString(reality, "fingerprint", "chrome"));
            tls.put("utls", utls);
            JSONObject realityObj = new JSONObject();
            realityObj.put("enabled", true);
            realityObj.put("public_key", required(reality, "publicKey", "reality public key"));
            realityObj.put("short_id", reality.optString("shortId", ""));
            tls.put("reality", realityObj);
            out.put("tls", tls);
        } else if ("tls".equals(security)) {
            JSONObject tlsSettings = stream.optJSONObject("tlsSettings");
            if (tlsSettings == null) {
                tlsSettings = new JSONObject();
            }
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            tls.put("server_name", optString(tlsSettings, "serverName", out.optString("server", "")));
            if (tlsSettings.optBoolean("allowInsecure", false)) {
                tls.put("insecure", true);
            }
            JSONArray alpn = optStringArray(tlsSettings, "alpn");
            if (alpn != null && alpn.length() > 0) {
                tls.put("alpn", alpn);
            }
            String fp = tlsSettings.optString("fingerprint", "");
            if (!fp.isEmpty()) {
                JSONObject utls = new JSONObject();
                utls.put("enabled", true);
                utls.put("fingerprint", fp);
                tls.put("utls", utls);
            }
            out.put("tls", tls);
        }

        // --- Transport ---
        if ("ws".equals(network)) {
            JSONObject ws = stream.optJSONObject("wsSettings");
            JSONObject transport = new JSONObject();
            transport.put("type", "ws");
            if (ws != null) {
                transport.put("path", ws.optString("path", "/"));
                JSONObject headers = ws.optJSONObject("headers");
                if (headers != null) {
                    String host = firstString(headers, "Host");
                    if (host != null && !host.isEmpty()) {
                        JSONObject h = new JSONObject();
                        h.put("Host", host);
                        transport.put("headers", h);
                    }
                }
            }
            out.put("transport", transport);
        } else if ("grpc".equals(network)) {
            JSONObject grpc = stream.optJSONObject("grpcSettings");
            JSONObject transport = new JSONObject();
            transport.put("type", "grpc");
            if (grpc != null) {
                transport.put("service_name", grpc.optString("serviceName", ""));
            }
            out.put("transport", transport);
        } else if ("xhttp".equals(network) || "splithttp".equals(network)) {
            // sing-box 1.14 speaks XHTTP via the "httpupgrade" transport.
            JSONObject settings = stream.optJSONObject("xhttpSettings");
            if (settings == null) {
                settings = stream.optJSONObject("splithttpSettings");
            }
            JSONObject transport = new JSONObject();
            transport.put("type", "httpupgrade");
            if (settings != null) {
                transport.put("path", settings.optString("path", "/"));
                String host = settings.optString("host", "");
                if (!host.isEmpty()) {
                    transport.put("host", host);
                }
            }
            out.put("transport", transport);
        } else if ("tcp".equals(network)) {
            JSONObject tcp = stream.optJSONObject("tcpSettings");
            JSONObject header = tcp != null ? tcp.optJSONObject("header") : null;
            if (header != null && "http".equals(header.optString("type", ""))) {
                // Xray TCP+HTTP-header masquerade; sing-box "http" is the
                // closest transport (HTTP/2-style host/path).
                JSONObject request = header.optJSONObject("request");
                JSONObject transport = new JSONObject();
                transport.put("type", "http");
                if (request != null) {
                    JSONArray path = request.optJSONArray("path");
                    if (path != null && path.length() > 0) {
                        transport.put("path", path.optString(0, "/"));
                    }
                    JSONObject headers = request.optJSONObject("headers");
                    if (headers != null) {
                        JSONArray hostArr = headers.optJSONArray("Host");
                        if (hostArr != null && hostArr.length() > 0) {
                            JSONArray host = new JSONArray();
                            host.put(hostArr.optString(0, ""));
                            transport.put("host", host);
                        }
                    }
                }
                out.put("transport", transport);
            }
            // Plain TCP: no transport object (sing-box default).
        } else if ("kcp".equals(network) || "quic".equals(network) || "httpupgrade".equals(network)) {
            // Pass the network through as a transport type of the same name;
            // sing-box accepts tcp/ws/grpc/quic/http/httpupgrade.
            JSONObject transport = new JSONObject();
            transport.put("type", network);
            out.put("transport", transport);
        }
        // Unknown networks are ignored (plain TCP) rather than failing the
        // whole config — the TLS/security part above is what matters.
    }

    // ------------------------------------------------------------------
    // Share-URI input
    // ------------------------------------------------------------------

    private static ProxyResult translateUri(String uriString) {
        String scheme = schemeOf(uriString);
        ProxyResult result = new ProxyResult();
        switch (scheme) {
            case "vless":
                result.outbound = uriVless(uriString);
                break;
            case "vmess":
                result.outbound = uriVmess(uriString);
                break;
            case "trojan":
                result.outbound = uriTrojan(uriString);
                break;
            case "ss":
                result.outbound = uriShadowsocks(uriString);
                break;
            case "hysteria2":
            case "hy2":
                result.outbound = uriHysteria2(uriString);
                break;
            case "tuic":
                result.outbound = uriTuic(uriString);
                break;
            case "wireguard":
            case "wg":
                result.endpoint = uriWireGuard(uriString);
                break;
            default:
                throw new IllegalArgumentException(
                        "Unsupported server URI scheme: \"" + scheme + "\" "
                                + "(supported: vless, vmess, trojan, ss, hysteria2, tuic, wireguard)");
        }
        return result;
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
        JSONObject out = new JSONObject();
        try {
            out.put("type", "vless");
            out.put("tag", PROXY_TAG);
            out.put("server", host);
            out.put("server_port", port);
            out.put("uuid", uuid);
            String flow = q.get("flow");
            if (flow != null && !flow.isEmpty()) {
                out.put("flow", flow);
            }
            applyUriTlsAndTransport(out, q, host);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build vless outbound: " + e.getMessage());
        }
        return out;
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
        JSONObject out = new JSONObject();
        try {
            out.put("type", "vmess");
            out.put("tag", PROXY_TAG);
            out.put("server", address);
            out.put("server_port", port);
            out.put("uuid", uuid);
            out.put("security", vmess.optString("scy", "auto"));
            int aid = 0;
            try {
                aid = Integer.parseInt(vmess.optString("aid", "0"));
            } catch (NumberFormatException ignored) {
            }
            out.put("alter_id", aid);
            if ("tls".equals(tlsMode)) {
                JSONObject tls = new JSONObject();
                tls.put("enabled", true);
                tls.put("server_name", firstNonEmpty(vmess.optString("sni", ""), address));
                String fp = vmess.optString("fp", "");
                if (!fp.isEmpty()) {
                    JSONObject utls = new JSONObject();
                    utls.put("enabled", true);
                    utls.put("fingerprint", fp);
                    tls.put("utls", utls);
                }
                out.put("tls", tls);
            }
            if ("ws".equals(net)) {
                JSONObject transport = new JSONObject();
                transport.put("type", "ws");
                transport.put("path", firstNonEmpty(vmess.optString("path", ""), "/"));
                String hostHdr = firstNonEmpty(vmess.optString("host", ""), vmess.optString("sni", ""));
                if (!hostHdr.isEmpty()) {
                    JSONObject h = new JSONObject();
                    h.put("Host", hostHdr);
                    transport.put("headers", h);
                }
                out.put("transport", transport);
            } else if ("grpc".equals(net)) {
                JSONObject transport = new JSONObject();
                transport.put("type", "grpc");
                transport.put("service_name", vmess.optString("path", ""));
                out.put("transport", transport);
            } else if ("xhttp".equals(net) || "splithttp".equals(net)) {
                JSONObject transport = new JSONObject();
                transport.put("type", "httpupgrade");
                transport.put("path", firstNonEmpty(vmess.optString("path", ""), "/"));
                String hostHdr = vmess.optString("host", "");
                if (!hostHdr.isEmpty()) {
                    transport.put("host", hostHdr);
                }
                out.put("transport", transport);
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build vmess outbound: " + e.getMessage());
        }
        return out;
    }

    private static JSONObject uriTrojan(String uriString) {
        URI uri = parseUri(uriString, "trojan");
        String password = rawUserInfoUser(uri, "trojan password");
        Map<String, String> q = parseQuery(uri.getRawQuery());
        String host = requiredHost(uri);
        int port = uri.getPort() > 0 ? uri.getPort() : 443;
        JSONObject out = new JSONObject();
        try {
            out.put("type", "trojan");
            out.put("tag", PROXY_TAG);
            out.put("server", host);
            out.put("server_port", port);
            out.put("password", password);
            // TLS is effectively mandatory for Trojan.
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            tls.put("server_name", firstNonEmpty(q.get("sni"), q.get("peer"), host));
            if ("1".equals(q.get("allowInsecure")) || "1".equals(q.get("insecure"))) {
                tls.put("insecure", true);
            }
            String alpn = q.get("alpn");
            if (alpn != null && !alpn.isEmpty()) {
                tls.put("alpn", new JSONArray(Arrays.asList(alpn.split(","))));
            }
            String fp = q.get("fp");
            if (fp != null && !fp.isEmpty()) {
                JSONObject utls = new JSONObject();
                utls.put("enabled", true);
                utls.put("fingerprint", fp);
                tls.put("utls", utls);
            }
            out.put("tls", tls);
            applyUriTransport(out, q);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build trojan outbound: " + e.getMessage());
        }
        return out;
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
        JSONObject out = new JSONObject();
        try {
            out.put("type", "shadowsocks");
            out.put("tag", PROXY_TAG);
            out.put("server", host);
            out.put("server_port", port);
            out.put("method", method);
            out.put("password", password);
            if (query != null) {
                Map<String, String> q = parseQuery(query);
                String plugin = q.get("plugin");
                if (plugin != null && !plugin.isEmpty()) {
                    // e.g. "v2ray-plugin;tls;host=example.com"
                    int semi = plugin.indexOf(';');
                    out.put("plugin", semi >= 0 ? plugin.substring(0, semi) : plugin);
                    if (semi >= 0) {
                        out.put("plugin_opts", plugin.substring(semi + 1));
                    }
                }
            }
            if (fragment != null && !fragment.isEmpty()) {
                out.put("remarks", percentDecode(fragment));
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build shadowsocks outbound: " + e.getMessage());
        }
        return out;
    }

    private static JSONObject uriHysteria2(String uriString) {
        URI uri = parseUri(uriString, "hysteria2");
        String rawInfo = uri.getRawUserInfo();
        if (rawInfo == null || rawInfo.isEmpty()) {
            throw new IllegalArgumentException("hysteria2 URI has no password");
        }
        // userpass form "user:pass" is concatenated into password per
        // sing-box docs (no separate username field).
        String password = percentDecode(rawInfo);
        Map<String, String> q = parseQuery(uri.getRawQuery());
        String host = requiredHost(uri);
        int port = uri.getPort() > 0 ? uri.getPort() : 443;
        JSONObject out = new JSONObject();
        try {
            out.put("type", "hysteria2");
            out.put("tag", PROXY_TAG);
            out.put("server", host);
            out.put("server_port", port);
            out.put("password", password);
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            tls.put("server_name", firstNonEmpty(q.get("sni"), q.get("peer"), host));
            if ("1".equals(q.get("insecure"))) {
                tls.put("insecure", true);
            }
            String alpn = q.get("alpn");
            tls.put("alpn", new JSONArray(
                    alpn != null && !alpn.isEmpty()
                            ? Arrays.asList(alpn.split(","))
                            : Arrays.asList("h3")));
            out.put("tls", tls);
            String obfs = q.get("obfs");
            if (obfs != null && !obfs.isEmpty() && !"none".equals(obfs)) {
                JSONObject obfsObj = new JSONObject();
                obfsObj.put("type", obfs);
                String obfsPass = q.get("obfs-password");
                if (obfsPass != null && !obfsPass.isEmpty()) {
                    obfsObj.put("password", obfsPass);
                }
                out.put("obfs", obfsObj);
            }
            String up = q.get("upmbps");
            String down = q.get("downmbps");
            if (up != null && !up.isEmpty()) {
                out.put("up_mbps", Integer.parseInt(up));
            }
            if (down != null && !down.isEmpty()) {
                out.put("down_mbps", Integer.parseInt(down));
            }
            out.put("network", "tcp");
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("hysteria2 URI has a bad numeric parameter: " + e.getMessage());
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build hysteria2 outbound: " + e.getMessage());
        }
        return out;
    }

    private static JSONObject uriTuic(String uriString) {
        URI uri = parseUri(uriString, "tuic");
        String rawInfo = uri.getRawUserInfo();
        if (rawInfo == null || !rawInfo.contains(":")) {
            throw new IllegalArgumentException("tuic URI must be tuic://uuid:password@host:port");
        }
        String[] up = rawInfo.split(":", 2);
        String uuid = percentDecode(up[0]);
        String password = percentDecode(up[1]);
        Map<String, String> q = parseQuery(uri.getRawQuery());
        String host = requiredHost(uri);
        int port = uri.getPort() > 0 ? uri.getPort() : 443;
        JSONObject out = new JSONObject();
        try {
            out.put("type", "tuic");
            out.put("tag", PROXY_TAG);
            out.put("server", host);
            out.put("server_port", port);
            out.put("uuid", uuid);
            out.put("password", password);
            out.put("congestion_control", firstNonEmpty(q.get("congestion_control"), "bbr"));
            out.put("udp_relay_mode", firstNonEmpty(q.get("udp_relay_mode"), "native"));
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            tls.put("server_name", firstNonEmpty(q.get("sni"), host));
            if ("1".equals(q.get("allow_insecure"))) {
                tls.put("insecure", true);
            }
            String alpn = q.get("alpn");
            tls.put("alpn", new JSONArray(
                    alpn != null && !alpn.isEmpty()
                            ? Arrays.asList(alpn.split(","))
                            : Arrays.asList("h3")));
            out.put("tls", tls);
            String heartbeat = q.get("heartbeat");
            if (heartbeat != null && !heartbeat.isEmpty()) {
                out.put("heartbeat", heartbeat.endsWith("s") ? heartbeat : heartbeat + "s");
            } else {
                out.put("heartbeat", "10s");
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build tuic outbound: " + e.getMessage());
        }
        return out;
    }

    /**
     * WireGuard share URI (no panel converter branch exists, so the
     * format is the app's own convention):
     * {@code wireguard://<peerPublicKey>@<host>:<port>?privateKey=...&address=...&allowedIps=...&presharedKey=...&mtu=...&keepalive=...}
     */
    private static JSONObject uriWireGuard(String uriString) {
        URI uri = parseUri(uriString, "wireguard");
        String peerKey = uri.getRawUserInfo();
        if (peerKey == null || peerKey.isEmpty()) {
            throw new IllegalArgumentException(
                    "wireguard URI must carry the peer public key as userinfo: "
                            + "wireguard://<peerPublicKey>@<host>:<port>?privateKey=...");
        }
        peerKey = percentDecode(peerKey);
        Map<String, String> q = parseQuery(uri.getRawQuery());
        String host = requiredHost(uri);
        int port = uri.getPort() > 0 ? uri.getPort() : 51820;
        String privateKey = q.get("privateKey");
        if (privateKey == null || privateKey.isEmpty()) {
            privateKey = q.get("private_key");
        }
        if (privateKey == null || privateKey.isEmpty()) {
            throw new IllegalArgumentException("wireguard URI has no privateKey query parameter");
        }
        JSONObject endpoint = new JSONObject();
        try {
            endpoint.put("type", "wireguard");
            endpoint.put("tag", PROXY_TAG);
            endpoint.put("system", false);
            String address = firstNonEmpty(q.get("address"), "10.0.0.2/32");
            JSONArray addresses = new JSONArray();
            for (String a : address.split(",")) {
                addresses.put(a.trim());
            }
            endpoint.put("address", addresses);
            endpoint.put("private_key", privateKey);
            JSONObject peer = new JSONObject();
            peer.put("address", host);
            peer.put("port", port);
            peer.put("public_key", peerKey);
            String allowed = firstNonEmpty(q.get("allowedIps"), q.get("allowed_ips"));
            JSONArray allowedIps = new JSONArray();
            if (allowed != null && !allowed.isEmpty()) {
                for (String a : allowed.split(",")) {
                    allowedIps.put(a.trim());
                }
            } else {
                allowedIps.put("0.0.0.0/0");
                allowedIps.put("::/0");
            }
            peer.put("allowed_ips", allowedIps);
            String psk = q.get("presharedKey");
            if (psk == null || psk.isEmpty()) {
                psk = q.get("preshared_key");
            }
            if (psk != null && !psk.isEmpty()) {
                peer.put("pre_shared_key", psk);
            }
            String keepalive = q.get("keepalive");
            if (keepalive != null && !keepalive.isEmpty()) {
                peer.put("persistent_keepalive_interval", keepalive.endsWith("s") ? keepalive : keepalive + "s");
            } else {
                peer.put("persistent_keepalive_interval", "25s");
            }
            JSONArray peers = new JSONArray();
            peers.put(peer);
            endpoint.put("peers", peers);
            String mtu = q.get("mtu");
            if (mtu != null && !mtu.isEmpty()) {
                endpoint.put("mtu", Integer.parseInt(mtu));
            } else {
                endpoint.put("mtu", 1400);
            }
            endpoint.put("detour", "direct");
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("wireguard URI has a bad numeric parameter: " + e.getMessage());
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build wireguard endpoint: " + e.getMessage());
        }
        return endpoint;
    }

    private static ProxyResult wireGuardEndpointFromJson(JSONObject root) {
        ProxyResult result = new ProxyResult();
        try {
            JSONObject endpoint = new JSONObject();
            endpoint.put("type", "wireguard");
            endpoint.put("tag", PROXY_TAG);
            endpoint.put("system", false);
            endpoint.put("address", root.optJSONArray("address") != null
                    ? root.optJSONArray("address")
                    : new JSONArray(Arrays.asList("10.0.0.2/32")));
            String privateKey = root.optString("private_key", "");
            if (privateKey.isEmpty()) {
                privateKey = root.optString("privateKey", "");
            }
            if (privateKey.isEmpty()) {
                throw new IllegalArgumentException("wireguard JSON has no private_key");
            }
            endpoint.put("private_key", privateKey);
            JSONArray peers = root.optJSONArray("peers");
            if (peers == null || peers.length() == 0) {
                throw new IllegalArgumentException("wireguard JSON has no peers");
            }
            endpoint.put("peers", peers);
            endpoint.put("mtu", root.optInt("mtu", 1400));
            endpoint.put("detour", "direct");
            result.endpoint = endpoint;
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build wireguard endpoint: " + e.getMessage());
        }
        return result;
    }

    // ------------------------------------------------------------------
    // URI helpers shared by the per-scheme parsers
    // ------------------------------------------------------------------

    /** TLS + transport from the common share-link query params (vless). */
    private static void applyUriTlsAndTransport(JSONObject out, Map<String, String> q, String host)
            throws JSONException {
        String security = firstNonEmpty(q.get("security"), "none");
        if ("reality".equals(security)) {
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            tls.put("server_name", firstNonEmpty(q.get("sni"), host));
            JSONObject utls = new JSONObject();
            utls.put("enabled", true);
            utls.put("fingerprint", firstNonEmpty(q.get("fp"), "chrome"));
            tls.put("utls", utls);
            JSONObject reality = new JSONObject();
            reality.put("enabled", true);
            reality.put("public_key", firstNonEmpty(q.get("pbk"), ""));
            reality.put("short_id", firstNonEmpty(q.get("sid"), ""));
            tls.put("reality", reality);
            out.put("tls", tls);
        } else if ("tls".equals(security)) {
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            tls.put("server_name", firstNonEmpty(q.get("sni"), host));
            if ("1".equals(q.get("allowInsecure"))) {
                tls.put("insecure", true);
            }
            String alpn = q.get("alpn");
            if (alpn != null && !alpn.isEmpty()) {
                tls.put("alpn", new JSONArray(Arrays.asList(alpn.split(","))));
            }
            String fp = q.get("fp");
            if (fp != null && !fp.isEmpty()) {
                JSONObject utls = new JSONObject();
                utls.put("enabled", true);
                utls.put("fingerprint", fp);
                tls.put("utls", utls);
            }
            out.put("tls", tls);
        }
        applyUriTransport(out, q);
    }

    /** Transport from the common share-link query params (type/path/host). */
    private static void applyUriTransport(JSONObject out, Map<String, String> q) throws JSONException {
        String type = firstNonEmpty(q.get("type"), "tcp");
        if ("ws".equals(type)) {
            JSONObject transport = new JSONObject();
            transport.put("type", "ws");
            transport.put("path", firstNonEmpty(q.get("path"), "/"));
            String hostHdr = firstNonEmpty(q.get("host"), q.get("sni"));
            if (hostHdr != null && !hostHdr.isEmpty()) {
                JSONObject h = new JSONObject();
                h.put("Host", hostHdr);
                transport.put("headers", h);
            }
            out.put("transport", transport);
        } else if ("grpc".equals(type)) {
            JSONObject transport = new JSONObject();
            transport.put("type", "grpc");
            transport.put("service_name", firstNonEmpty(q.get("serviceName"), ""));
            out.put("transport", transport);
        } else if ("xhttp".equals(type) || "splithttp".equals(type)) {
            JSONObject transport = new JSONObject();
            transport.put("type", "httpupgrade");
            transport.put("path", firstNonEmpty(q.get("path"), "/"));
            String hostHdr = firstNonEmpty(q.get("host"), q.get("sni"));
            if (hostHdr != null && !hostHdr.isEmpty()) {
                transport.put("host", hostHdr);
            }
            out.put("transport", transport);
        } else if ("httpupgrade".equals(type)) {
            JSONObject transport = new JSONObject();
            transport.put("type", "httpupgrade");
            transport.put("path", firstNonEmpty(q.get("path"), "/"));
            out.put("transport", transport);
        }
        // tcp / kcp / quic: plain TCP (no transport) unless stated above.
    }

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
    // sing-box config assembly
    // ------------------------------------------------------------------

    private static String buildConfig(ProxyResult proxy, Options options) {
        try {
            JSONObject config = new JSONObject();

            JSONObject log = new JSONObject();
            log.put("level", "warn");
            log.put("timestamp", true);
            config.put("log", log);

            // --- DNS: foreign domains via DoH through the proxy, .ir via
            // the system resolver (direct) so Iranian answers stay correct.
            JSONObject dns = new JSONObject();
            JSONArray dnsServers = new JSONArray();
            JSONObject remoteDns = new JSONObject();
            remoteDns.put("tag", "remote-dns");
            remoteDns.put("address", "https://1.1.1.1/dns-query");
            remoteDns.put("detour", PROXY_TAG);
            dnsServers.put(remoteDns);
            JSONObject localDns = new JSONObject();
            localDns.put("tag", "local-dns");
            localDns.put("address", "local");
            localDns.put("detour", "direct");
            dnsServers.put(localDns);
            dns.put("servers", dnsServers);
            JSONArray dnsRules = new JSONArray();
            if (options.directIr) {
                JSONObject irRule = new JSONObject();
                if (ruleSetAvailable(options, RULESET_GEOSITE_IR)) {
                    irRule.put("rule_set", new JSONArray(Arrays.asList("geosite-ir")));
                } else {
                    irRule.put("domain_suffix", new JSONArray(Arrays.asList(".ir")));
                }
                irRule.put("server", "local-dns");
                dnsRules.put(irRule);
            }
            if (options.adblock) {
                JSONObject adRule = new JSONObject();
                adRule.put("domain_suffix", new JSONArray(ADBLOCK_DOMAINS));
                adRule.put("server", "remote-dns");
                adRule.put("action", "reject");
                dnsRules.put(adRule);
            }
            dns.put("rules", dnsRules);
            dns.put("final", "remote-dns");
            dns.put("strategy", "ipv4_only");
            config.put("dns", dns);

            // --- TUN inbound (IPv4-only first; see singbox-research.md §4).
            JSONObject tun = new JSONObject();
            tun.put("type", "tun");
            tun.put("tag", "tun-in");
            tun.put("address", new JSONArray(Arrays.asList(TUN_ADDRESS)));
            tun.put("mtu", TUN_MTU);
            tun.put("auto_route", true);
            tun.put("strict_route", true);
            tun.put("stack", "system");
            tun.put("sniff", true);
            tun.put("sniff_override_destination", true);
            JSONArray inbounds = new JSONArray();
            inbounds.put(tun);
            config.put("inbounds", inbounds);

            // --- Outbounds (+ WireGuard endpoint, never an outbound).
            JSONArray outbounds = new JSONArray();
            if (proxy.outbound != null) {
                outbounds.put(proxy.outbound);
            }
            JSONObject direct = new JSONObject();
            direct.put("type", "direct");
            direct.put("tag", "direct");
            outbounds.put(direct);
            JSONObject block = new JSONObject();
            block.put("type", "block");
            block.put("tag", "block");
            outbounds.put(block);
            JSONObject dnsOut = new JSONObject();
            dnsOut.put("type", "dns");
            dnsOut.put("tag", "dns-out");
            outbounds.put(dnsOut);
            config.put("outbounds", outbounds);
            if (proxy.endpoint != null) {
                JSONArray endpoints = new JSONArray();
                endpoints.put(proxy.endpoint);
                config.put("endpoints", endpoints);
            }

            // --- Routing. First match wins, so order matters.
            JSONObject route = new JSONObject();
            if (options.directIr && (ruleSetAvailable(options, RULESET_GEOSITE_IR)
                    || ruleSetAvailable(options, RULESET_GEOIP_IR))) {
                JSONArray ruleSets = new JSONArray();
                if (ruleSetAvailable(options, RULESET_GEOSITE_IR)) {
                    ruleSets.put(localRuleSet("geosite-ir", options, RULESET_GEOSITE_IR));
                }
                if (ruleSetAvailable(options, RULESET_GEOIP_IR)) {
                    ruleSets.put(localRuleSet("geoip-ir", options, RULESET_GEOIP_IR));
                }
                route.put("rule_set", ruleSets);
            }
            if (options.adblock && ruleSetAvailable(options, RULESET_ADS)) {
                JSONArray ruleSets = route.optJSONArray("rule_set");
                if (ruleSets == null) {
                    ruleSets = new JSONArray();
                    route.put("rule_set", ruleSets);
                }
                ruleSets.put(localRuleSet("geosite-category-ads-all", options, RULESET_ADS));
            }
            JSONArray rules = new JSONArray();
            JSONObject hijack = new JSONObject();
            hijack.put("inbound", "tun-in");
            hijack.put("port", 53);
            hijack.put("action", "hijack-dns");
            rules.put(hijack);
            JSONObject privateRule = new JSONObject();
            privateRule.put("ip_is_private", true);
            privateRule.put("outbound", "direct");
            rules.put(privateRule);
            // Android Private DNS (DoT) bypasses the tunnel already
            // encrypted; send it direct rather than letting it fail.
            JSONObject dotRule = new JSONObject();
            dotRule.put("port", 853);
            dotRule.put("outbound", "direct");
            rules.put(dotRule);
            JSONObject dnsRule = new JSONObject();
            dnsRule.put("protocol", "dns");
            dnsRule.put("outbound", "dns-out");
            rules.put(dnsRule);
            if (options.adblock) {
                JSONObject adRule = new JSONObject();
                if (ruleSetAvailable(options, RULESET_ADS)) {
                    adRule.put("rule_set", new JSONArray(Arrays.asList("geosite-category-ads-all")));
                } else {
                    adRule.put("domain_suffix", new JSONArray(ADBLOCK_DOMAINS));
                }
                adRule.put("outbound", "block");
                rules.put(adRule);
            }
            if (options.directIr) {
                JSONObject irRule = new JSONObject();
                if (ruleSetAvailable(options, RULESET_GEOSITE_IR)
                        || ruleSetAvailable(options, RULESET_GEOIP_IR)) {
                    JSONArray tags = new JSONArray();
                    if (ruleSetAvailable(options, RULESET_GEOSITE_IR)) {
                        tags.put("geosite-ir");
                    }
                    if (ruleSetAvailable(options, RULESET_GEOIP_IR)) {
                        tags.put("geoip-ir");
                    }
                    irRule.put("rule_set", tags);
                } else {
                    irRule.put("domain_suffix", new JSONArray(Arrays.asList(".ir")));
                }
                irRule.put("outbound", "direct");
                rules.put(irRule);
            }
            route.put("rules", rules);
            route.put("final", PROXY_TAG);
            route.put("auto_detect_interface", true);
            config.put("route", route);

            return config.toString();
        } catch (JSONException e) {
            throw new IllegalArgumentException("Failed to build sing-box config: " + e.getMessage());
        }
    }

    private static JSONObject localRuleSet(String tag, Options options, String fileName) throws JSONException {
        JSONObject rs = new JSONObject();
        rs.put("tag", tag);
        rs.put("type", "local");
        rs.put("format", "binary");
        rs.put("path", new File(options.ruleSetDir, fileName).getAbsolutePath());
        return rs;
    }

    private static boolean ruleSetAvailable(Options options, String fileName) {
        if (options == null || options.ruleSetDir == null || options.ruleSetDir.isEmpty()) {
            return false;
        }
        return new File(options.ruleSetDir, fileName).isFile();
    }

    // ------------------------------------------------------------------
    // Structural validation (no libbox dependency — see class javadoc)
    // ------------------------------------------------------------------

    /**
     * Structural validation of a generated sing-box config: valid JSON,
     * tun inbound, dns, outbounds incl. direct/block/dns-out, a proxy
     * outbound or a WireGuard endpoint, and {@code route.final}.
     * The libbox {@code checkConfig} call happens in
     * {@link MetaVpnService#validateConfig(String)}.
     *
     * @throws IllegalArgumentException describing the first problem found.
     */
    public static void validate(String singBoxJson) {
        if (singBoxJson == null || singBoxJson.trim().isEmpty()) {
            throw new IllegalArgumentException("Empty sing-box config");
        }
        JSONObject root;
        try {
            root = new JSONObject(singBoxJson);
        } catch (JSONException e) {
            throw new IllegalArgumentException("sing-box config is not valid JSON: " + e.getMessage());
        }
        JSONArray inbounds = root.optJSONArray("inbounds");
        boolean hasTun = false;
        if (inbounds != null) {
            for (int i = 0; i < inbounds.length(); i++) {
                JSONObject in = inbounds.optJSONObject(i);
                if (in != null && "tun".equals(in.optString("type"))) {
                    hasTun = true;
                }
            }
        }
        if (!hasTun) {
            throw new IllegalArgumentException("sing-box config has no tun inbound");
        }
        if (!root.has("dns")) {
            throw new IllegalArgumentException("sing-box config has no dns section");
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
                    case "dns-out":
                        hasDnsOut = true;
                        break;
                    default:
                        break;
                }
            }
        }
        boolean hasWireGuardEndpoint = false;
        JSONArray endpoints = root.optJSONArray("endpoints");
        if (endpoints != null) {
            for (int i = 0; i < endpoints.length(); i++) {
                JSONObject ep = endpoints.optJSONObject(i);
                if (ep != null && "wireguard".equals(ep.optString("type"))
                        && PROXY_TAG.equals(ep.optString("tag"))) {
                    hasWireGuardEndpoint = true;
                }
            }
        }
        if (!hasProxy && !hasWireGuardEndpoint) {
            throw new IllegalArgumentException(
                    "sing-box config has no proxy outbound and no wireguard endpoint");
        }
        if (hasProxy && hasWireGuardEndpoint) {
            throw new IllegalArgumentException(
                    "sing-box config has both a proxy outbound and a wireguard endpoint");
        }
        if (!hasDirect || !hasBlock || !hasDnsOut) {
            throw new IllegalArgumentException(
                    "sing-box config is missing direct/block/dns-out outbounds");
        }
        JSONObject route = root.optJSONObject("route");
        if (route == null || !route.has("final")) {
            throw new IllegalArgumentException("sing-box config has no route.final");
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
