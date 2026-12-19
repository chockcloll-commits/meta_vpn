package com.meta.vpn;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link ConfigTranslator}.
 *
 * <p>Runs under {@code ./gradlew testDebugUnitTest} on the host JVM.
 * All fixtures use synthetic credentials only (TEST-NET addresses,
 * made-up UUIDs/passwords) — never real server data.</p>
 */
public class ConfigTranslatorTest {

    // Synthetic fixtures only.
    private static final String UUID = "11111111-2222-3333-4444-555555555555";
    private static final String HOST = "203.0.113.10";
    private static final String PBK = "H8SFDzK02c21kt-3cfrRunSXarVt_q7qBf0wpNke9DE"; // base64url-ish, synthetic
    private static final int TUN_FD = 42; // fake detached TUN fd for tests

    // ------------------------------------------------------------------
    // decryptInfo
    // ------------------------------------------------------------------

    @Test
    public void decryptRoundTrip() throws Exception {
        String payload = "{\"remarks\":\"test\",\"outbounds\":[]}";
        byte[] iv = new byte[16];
        for (int i = 0; i < 16; i++) {
            iv[i] = (byte) i;
        }
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        SecretKeySpec key = new SecretKeySpec(
                ConfigTranslator.DECRYPT_KEY.getBytes(StandardCharsets.UTF_8), "AES");
        cipher.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(iv));
        byte[] ct = cipher.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        String encrypted = Base64.getEncoder().encodeToString(ct)
                + ":" + Base64.getEncoder().encodeToString(iv);
        assertEquals(payload, ConfigTranslator.decryptInfo(encrypted));
    }

    @Test
    public void decryptRejectsMalformedInput() {
        assertDecryptFails(null);
        assertDecryptFails("");
        assertDecryptFails("no-colon-here");
        assertDecryptFails("!!!:@@@");
        assertDecryptFails("aGVsbG8=:aGk="); // valid base64, bad IV length
    }

    private static void assertDecryptFails(String input) {
        try {
            ConfigTranslator.decryptInfo(input);
            fail("decryptInfo should have thrown for: " + input);
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    // ------------------------------------------------------------------
    // Xray JSON -> Xray (proxy outbound taken AS-IS)
    // ------------------------------------------------------------------

    /** Real verified shape: VLESS over TCP + REALITY (panel converter). */
    @Test
    public void xrayVlessTcpReality() throws Exception {
        String xray = new JSONObject()
                .put("remarks", "TestServer")
                .put("log", new JSONObject().put("loglevel", "warning"))
                .put("inbounds", new JSONArray()
                        .put(new JSONObject().put("tag", "socks").put("port", 10808)
                                .put("protocol", "socks"))
                        .put(new JSONObject().put("tag", "http").put("port", 10809)
                                .put("protocol", "http")))
                .put("outbounds", new JSONArray()
                        .put(new JSONObject()
                                .put("tag", "proxy")
                                .put("protocol", "vless")
                                .put("settings", new JSONObject().put("vnext", new JSONArray()
                                        .put(new JSONObject()
                                                .put("address", HOST)
                                                .put("port", 443)
                                                .put("users", new JSONArray()
                                                        .put(new JSONObject()
                                                                .put("id", UUID)
                                                                .put("encryption", "none")
                                                                .put("flow", "xtls-rprx-vision"))))))
                                .put("streamSettings", new JSONObject()
                                        .put("network", "tcp")
                                        .put("security", "reality")
                                        .put("realitySettings", new JSONObject()
                                                .put("serverName", "www.microsoft.com")
                                                .put("publicKey", PBK)
                                                .put("shortId", "ab12")
                                                .put("fingerprint", "chrome"))))
                        .put(new JSONObject().put("tag", "dns-out").put("protocol", "dns"))
                        .put(new JSONObject().put("tag", "direct").put("protocol", "freedom"))
                        .put(new JSONObject().put("tag", "block").put("protocol", "blackhole")))
                .put("routing", new JSONObject().put("domainStrategy", "IPIfNonMatch"))
                .toString();

        String out = ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
        JSONObject cfg = new JSONObject(out);
        JSONObject proxy = findOutbound(cfg, "proxy");
        // AS-IS: the panel's proxy outbound survives untouched.
        assertEquals("vless", proxy.getString("protocol"));
        JSONObject vnext = proxy.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0);
        assertEquals(HOST, vnext.getString("address"));
        assertEquals(443, vnext.getInt("port"));
        assertEquals(UUID, vnext.getJSONArray("users").getJSONObject(0).getString("id"));
        assertEquals("xtls-rprx-vision",
                vnext.getJSONArray("users").getJSONObject(0).getString("flow"));
        JSONObject stream = proxy.getJSONObject("streamSettings");
        assertEquals("tcp", stream.getString("network"));
        assertEquals("reality", stream.getString("security"));
        JSONObject reality = stream.getJSONObject("realitySettings");
        assertEquals("www.microsoft.com", reality.getString("serverName"));
        assertEquals(PBK, reality.getString("publicKey"));
        assertEquals("ab12", reality.getString("shortId"));
        assertEquals("chrome", reality.getString("fingerprint"));
        assertCommonSkeleton(cfg);
        ConfigTranslator.validate(out);
    }

    /** Real verified shape: VLESS over XHTTP + REALITY. */
    @Test
    public void xrayVlessXhttpReality() throws Exception {
        JSONObject stream = new JSONObject()
                .put("network", "xhttp")
                .put("security", "reality")
                .put("realitySettings", new JSONObject()
                        .put("serverName", "www.microsoft.com")
                        .put("publicKey", PBK)
                        .put("shortId", "")
                        .put("fingerprint", "chrome"))
                .put("xhttpSettings", new JSONObject()
                        .put("path", "/xhttp-path")
                        .put("host", "cdn.example.test"))
                .put("splithttpSettings", new JSONObject()
                        .put("path", "/xhttp-path")
                        .put("host", "cdn.example.test"));
        String xray = xrayWithProxy("vless", vlessSettings("tcp"), stream);
        String out = ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
        JSONObject proxy = findOutbound(new JSONObject(out), "proxy");
        assertEquals("vless", proxy.getString("protocol"));
        JSONObject vnext = proxy.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0);
        assertEquals(UUID, vnext.getJSONArray("users").getJSONObject(0).getString("id"));
        // Xray speaks XHTTP natively — the panel's streamSettings pass through.
        JSONObject outStream = proxy.getJSONObject("streamSettings");
        assertEquals("xhttp", outStream.getString("network"));
        assertEquals("/xhttp-path", outStream.getJSONObject("xhttpSettings").getString("path"));
        assertEquals("cdn.example.test", outStream.getJSONObject("xhttpSettings").getString("host"));
        assertTrue(outStream.getJSONObject("realitySettings").getString("publicKey").equals(PBK));
        ConfigTranslator.validate(out);
    }

    /** VLESS over WebSocket + TLS (panel converter shape). */
    @Test
    public void xrayVlessWsTls() throws Exception {
        JSONObject stream = new JSONObject()
                .put("network", "ws")
                .put("security", "tls")
                .put("tlsSettings", new JSONObject()
                        .put("serverName", "example.test")
                        .put("allowInsecure", false)
                        .put("fingerprint", "chrome")
                        .put("alpn", new JSONArray().put("h2").put("http/1.1")))
                .put("wsSettings", new JSONObject()
                        .put("path", "/ws-path")
                        .put("headers", new JSONObject().put("Host", "example.test")));
        String xray = xrayWithProxy("vless", vlessSettings("tcp"), stream);
        JSONObject proxy = findOutbound(
                new JSONObject(ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD)), "proxy");
        JSONObject outStream = proxy.getJSONObject("streamSettings");
        assertEquals("ws", outStream.getString("network"));
        assertEquals("/ws-path", outStream.getJSONObject("wsSettings").getString("path"));
        assertEquals("example.test",
                outStream.getJSONObject("wsSettings").getJSONObject("headers").getString("Host"));
        assertEquals("example.test", outStream.getJSONObject("tlsSettings").getString("serverName"));
        assertEquals("h2", outStream.getJSONObject("tlsSettings").getJSONArray("alpn").getString(0));
        assertEquals("chrome", outStream.getJSONObject("tlsSettings").getString("fingerprint"));
    }

    @Test
    public void xrayVmessWsTls() throws Exception {
        JSONObject stream = new JSONObject()
                .put("network", "ws")
                .put("security", "tls")
                .put("tlsSettings", new JSONObject().put("serverName", "example.test"))
                .put("wsSettings", new JSONObject()
                        .put("path", "/vmess")
                        .put("headers", new JSONObject().put("Host", "example.test")));
        JSONObject settings = new JSONObject().put("vnext", new JSONArray()
                .put(new JSONObject()
                        .put("address", HOST)
                        .put("port", 8443)
                        .put("users", new JSONArray()
                                .put(new JSONObject()
                                        .put("id", UUID)
                                        .put("alterId", 0)
                                        .put("security", "auto")))));
        String xray = xrayWithProxy("vmess", settings, stream);
        String out = ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
        JSONObject proxy = findOutbound(new JSONObject(out), "proxy");
        assertEquals("vmess", proxy.getString("protocol"));
        JSONObject user = proxy.getJSONObject("settings").getJSONArray("vnext")
                .getJSONObject(0).getJSONArray("users").getJSONObject(0);
        assertEquals(UUID, user.getString("id"));
        assertEquals("auto", user.getString("security"));
        assertEquals(0, user.getInt("alterId"));
        assertEquals("ws", proxy.getJSONObject("streamSettings").getString("network"));
        assertEquals("example.test",
                proxy.getJSONObject("streamSettings").getJSONObject("tlsSettings").getString("serverName"));
        ConfigTranslator.validate(out);
    }

    @Test
    public void xrayShadowsocks() throws Exception {
        // Real verified shape from /opt/metavpn/worker/src/xray.ts (ss branch).
        JSONObject settings = new JSONObject().put("servers", new JSONArray()
                .put(new JSONObject()
                        .put("address", HOST)
                        .put("port", 8388)
                        .put("method", "2022-blake3-aes-128-gcm")
                        .put("password", "c3ludGhlc2lzLXBhc3N3b3Jk")
                        .put("level", 0)));
        String xray = xrayWithProxy("shadowsocks", settings, null);
        String out = ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
        JSONObject proxy = findOutbound(new JSONObject(out), "proxy");
        assertEquals("shadowsocks", proxy.getString("protocol"));
        JSONObject server = proxy.getJSONObject("settings").getJSONArray("servers").getJSONObject(0);
        assertEquals(HOST, server.getString("address"));
        assertEquals(8388, server.getInt("port"));
        assertEquals("2022-blake3-aes-128-gcm", server.getString("method"));
        assertEquals("c3ludGhlc2lzLXBhc3N3b3Jk", server.getString("password"));
        ConfigTranslator.validate(out);
    }

    @Test
    public void xrayTrojanAsIs() throws Exception {
        JSONObject settings = new JSONObject().put("servers", new JSONArray()
                .put(new JSONObject()
                        .put("address", HOST)
                        .put("port", 443)
                        .put("password", "synthetic-trojan-pass")));
        JSONObject stream = new JSONObject()
                .put("network", "tcp")
                .put("security", "tls")
                .put("tlsSettings", new JSONObject().put("serverName", "example.test"));
        String xray = xrayWithProxy("trojan", settings, stream);
        String out = ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
        JSONObject proxy = findOutbound(new JSONObject(out), "proxy");
        assertEquals("trojan", proxy.getString("protocol"));
        assertEquals("synthetic-trojan-pass",
                proxy.getJSONObject("settings").getJSONArray("servers").getJSONObject(0).getString("password"));
        assertEquals("tls", proxy.getJSONObject("streamSettings").getString("security"));
        ConfigTranslator.validate(out);
    }

    @Test
    public void xrayUnknownProtocolThrows() throws Exception {
        String xray = xrayWithProxy("socks", new JSONObject(), null);
        assertTranslationFails(xray, "socks");
    }

    @Test
    public void xrayWithoutProxyOutboundThrows() throws Exception {
        String xray = new JSONObject()
                .put("outbounds", new JSONArray()
                        .put(new JSONObject().put("tag", "direct").put("protocol", "freedom")))
                .toString();
        assertTranslationFails(xray, "proxy");
    }

    @Test
    public void xrayHysteria2JsonThrowsUnsupported() throws Exception {
        String xray = xrayWithProxy("hysteria2", new JSONObject(), null);
        try {
            ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
            fail("hysteria2 JSON should have thrown");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("no longer supported"));
        }
    }

    @Test
    public void toXrayConfigRejectsBadTunFd() throws Exception {
        String uri = "trojan://synthetic-pass@" + HOST + ":443?sni=example.test";
        for (int badFd : new int[]{0, -1, -7}) {
            try {
                ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), badFd);
                fail("tunFd " + badFd + " should have thrown");
            } catch (IllegalArgumentException e) {
                assertTrue(e.getMessage().contains("TUN fd"));
            }
        }
    }

    // ------------------------------------------------------------------
    // dialerProxy chain (2026-12-10, headline fix) — the proxy dials
    // through a freedom outbound by tag, and that outbound MUST be
    // carried into the built config, or the tunnel loads yet passes
    // 0 bytes/s (England 5 "fragment", England 2 "dialer": 13/13
    // served JSON configs use dialerProxy).
    //
    // Fixtures mirror the REAL served shapes (verified read-only from
    // /opt/metavpn/metavpn.sqlite, upstream_servers_json) with
    // synthetic credentials only — TEST-NET host, made-up UUID.
    // ------------------------------------------------------------------

    /**
     * England 5 shape (id 594, «انگلیس ۵ -🅾️»): vless over ws, proxy
     * streamSettings.sockopt.dialerProxy = "fragment"; source also has
     * a freedom "fragment" outbound (fragment settings), plus its own
     * direct/block that the proxy never references.
     */
    @Test
    public void xrayDialerProxyFragmentCarried() throws Exception {
        JSONObject stream = new JSONObject()
                .put("network", "ws")
                .put("sockopt", new JSONObject()
                        .put("dialerProxy", "fragment")
                        .put("tcpKeepAliveIdle", 100)
                        .put("mark", 255)
                        .put("tcpNoDelay", true))
                .put("wsSettings", new JSONObject()
                        .put("path", "/ws-path")
                        .put("headers", new JSONObject().put("Host", "example.test")));
        JSONObject fragment = new JSONObject()
                .put("tag", "fragment")
                .put("protocol", "freedom")
                .put("settings", new JSONObject()
                        .put("domainStrategy", "AsIs")
                        .put("fragment", new JSONObject()
                                .put("packets", "1-1")
                                .put("length", "5-50")
                                .put("interval", "1-3")))
                .put("streamSettings", new JSONObject()
                        .put("sockopt", new JSONObject()
                                .put("tcpNoDelay", true)
                                .put("tcpKeepAliveIdle", 100)));
        // Source direct/block the proxy never names: they must NOT be
        // carried (the built config has its own stubs for those tags).
        JSONObject sourceDirect = new JSONObject()
                .put("tag", "direct").put("protocol", "freedom")
                .put("settings", new JSONObject());
        JSONObject sourceBlock = new JSONObject()
                .put("tag", "block").put("protocol", "blackhole")
                .put("settings", new JSONObject()
                        .put("response", new JSONObject().put("type", "http")));
        String xray = xrayWithProxyAndExtras("vless", vlessSettings("tcp"), stream,
                fragment, sourceDirect, sourceBlock);
        String out = ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
        JSONObject cfg = new JSONObject(out);

        // The reference resolves: a freedom outbound tagged "fragment"
        // is in the built config, verbatim, fragmentation intact.
        JSONObject carried = findOutbound(cfg, "fragment");
        assertEquals("freedom", carried.getString("protocol"));
        JSONObject frag = carried.getJSONObject("settings").getJSONObject("fragment");
        assertEquals("1-1", frag.getString("packets"));
        assertEquals("5-50", frag.getString("length"));
        assertEquals("1-3", frag.getString("interval"));
        assertEquals("AsIs", carried.getJSONObject("settings").getString("domainStrategy"));
        assertTrue(carried.getJSONObject("streamSettings")
                .getJSONObject("sockopt").getBoolean("tcpNoDelay"));
        // dialerProxy is NOT stripped — it is the anti-censorship
        // behaviour these servers rely on.
        JSONObject proxy = findOutbound(cfg, "proxy");
        assertEquals("fragment", proxy.getJSONObject("streamSettings")
                .getJSONObject("sockopt").getString("dialerProxy"));
        // Unreferenced source outbounds stay behind: the built direct
        // is the bare stub (no settings), the built block is the bare
        // stub (no http response) — exactly one of each tag.
        assertEquals(1, countOutbounds(cfg, "direct"));
        assertEquals(1, countOutbounds(cfg, "block"));
        assertFalse("built direct must be the bare stub, not the source's",
                findOutbound(cfg, "direct").has("settings"));
        assertFalse("built block must be the bare stub, not the source's",
                findOutbound(cfg, "block").has("settings"));
        assertCommonSkeleton(cfg);
        ConfigTranslator.validate(out);
    }

    /**
     * England 2 shape (id 597, «انگلیس ۲ 🆑»): vless over ws+tls,
     * proxy streamSettings.sockopt.dialerProxy = "dialer"; source has
     * a freedom "dialer" outbound with fragment settings and nothing
     * else.
     */
    @Test
    public void xrayDialerProxyDialerCarried() throws Exception {
        JSONObject stream = new JSONObject()
                .put("network", "ws")
                .put("security", "tls")
                .put("sockopt", new JSONObject().put("dialerProxy", "dialer"))
                .put("tlsSettings", new JSONObject().put("serverName", "example.test"))
                .put("wsSettings", new JSONObject()
                        .put("path", "/ws-path")
                        .put("headers", new JSONObject().put("Host", "example.test")));
        JSONObject dialer = new JSONObject()
                .put("tag", "dialer")
                .put("protocol", "freedom")
                .put("settings", new JSONObject()
                        .put("fragment", new JSONObject()
                                .put("packets", "1-2")
                                .put("length", "2-27")
                                .put("interval", "1-3")));
        String xray = xrayWithProxyAndExtras("vless", vlessSettings("tcp"), stream, dialer);
        String out = ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
        JSONObject cfg = new JSONObject(out);

        JSONObject carried = findOutbound(cfg, "dialer");
        assertEquals("freedom", carried.getString("protocol"));
        JSONObject frag = carried.getJSONObject("settings").getJSONObject("fragment");
        assertEquals("1-2", frag.getString("packets"));
        assertEquals("2-27", frag.getString("length"));
        assertEquals("1-3", frag.getString("interval"));
        assertEquals("dialer", findOutbound(cfg, "proxy").getJSONObject("streamSettings")
                .getJSONObject("sockopt").getString("dialerProxy"));
        assertCommonSkeleton(cfg);
        ConfigTranslator.validate(out);
    }

    /** A dialerProxy reference to a tag the source JSON does not have fails LOUDLY. */
    @Test
    public void xrayDialerProxyMissingTagFailsLoudly() throws Exception {
        JSONObject stream = new JSONObject()
                .put("network", "ws")
                .put("sockopt", new JSONObject().put("dialerProxy", "fragment"))
                .put("wsSettings", new JSONObject().put("path", "/ws-path"));
        String xray = xrayWithProxy("vless", vlessSettings("tcp"), stream);
        try {
            ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
            fail("a dangling dialerProxy reference must fail at translate time");
        } catch (IllegalArgumentException e) {
            assertTrue("error must name the missing tag: " + e.getMessage(),
                    e.getMessage().contains("fragment"));
            assertTrue("error must name the reference: " + e.getMessage(),
                    e.getMessage().contains("dialerProxy"));
        }
    }

    /** References resolve transitively: a referenced outbound may itself reference another. */
    @Test
    public void xrayDialerProxyTransitive() throws Exception {
        JSONObject stream = new JSONObject()
                .put("network", "ws")
                .put("sockopt", new JSONObject().put("dialerProxy", "fragment"))
                .put("wsSettings", new JSONObject().put("path", "/ws-path"));
        JSONObject fragment = new JSONObject()
                .put("tag", "fragment")
                .put("protocol", "freedom")
                .put("settings", new JSONObject()
                        .put("fragment", new JSONObject()
                                .put("packets", "1-1")
                                .put("length", "5-50")
                                .put("interval", "1-3")))
                .put("proxySettings", new JSONObject().put("tag", "hop"));
        JSONObject hop = new JSONObject()
                .put("tag", "hop")
                .put("protocol", "freedom")
                .put("settings", new JSONObject());
        String xray = xrayWithProxyAndExtras("vless", vlessSettings("tcp"), stream,
                fragment, hop);
        String out = ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
        JSONObject cfg = new JSONObject(out);
        assertEquals("freedom", findOutbound(cfg, "fragment").getString("protocol"));
        assertEquals("freedom", findOutbound(cfg, "hop").getString("protocol"));
        assertEquals("hop", findOutbound(cfg, "fragment")
                .getJSONObject("proxySettings").getString("tag"));
        ConfigTranslator.validate(out);
    }

    /** A referenced outbound colliding with a built-in tag replaces that stub — no duplicates. */
    @Test
    public void xrayDialerProxyBuiltinCollisionReplacesStub() throws Exception {
        JSONObject stream = new JSONObject()
                .put("network", "ws")
                .put("sockopt", new JSONObject().put("dialerProxy", "direct"))
                .put("wsSettings", new JSONObject().put("path", "/ws-path"));
        // The source's "direct" carries a marker setting the proxy expects.
        JSONObject sourceDirect = new JSONObject()
                .put("tag", "direct").put("protocol", "freedom")
                .put("settings", new JSONObject()
                        .put("domainStrategy", "AsIs"));
        String xray = xrayWithProxyAndExtras("vless", vlessSettings("tcp"), stream,
                sourceDirect);
        String out = ConfigTranslator.toXrayConfig(xray, new ConfigTranslator.Options(), TUN_FD);
        JSONObject cfg = new JSONObject(out);
        assertEquals("exactly one direct outbound — no duplicate tag",
                1, countOutbounds(cfg, "direct"));
        assertEquals("the source's direct definition wins over the bare stub",
                "AsIs", findOutbound(cfg, "direct")
                        .getJSONObject("settings").getString("domainStrategy"));
        ConfigTranslator.validate(out);
    }

    /** Source JSON with a proxy plus extra outbounds (extras in source order). */
    private static String xrayWithProxyAndExtras(String protocol, JSONObject settings,
                                                 JSONObject stream, JSONObject... extras)
            throws Exception {
        JSONObject proxy = new JSONObject()
                .put("tag", "proxy")
                .put("protocol", protocol)
                .put("settings", settings);
        if (stream != null) {
            proxy.put("streamSettings", stream);
        }
        JSONArray outbounds = new JSONArray().put(proxy);
        for (JSONObject extra : extras) {
            outbounds.put(extra);
        }
        return new JSONObject()
                .put("remarks", "Test")
                .put("outbounds", outbounds)
                .toString();
    }

    private static int countOutbounds(JSONObject cfg, String tag) throws Exception {
        JSONArray outbounds = cfg.getJSONArray("outbounds");
        int count = 0;
        for (int i = 0; i < outbounds.length(); i++) {
            if (tag.equals(outbounds.getJSONObject(i).optString("tag"))) {
                count++;
            }
        }
        return count;
    }

    // ------------------------------------------------------------------
    // Raw URIs -> Xray outbounds
    // ------------------------------------------------------------------

    @Test
    public void uriVlessReality() throws Exception {
        String uri = "vless://" + UUID + "@" + HOST + ":443"
                + "?type=tcp&security=reality&sni=www.microsoft.com&fp=chrome"
                + "&pbk=" + PBK + "&sid=ab12&flow=xtls-rprx-vision#Test";
        JSONObject proxy = findOutbound(
                new JSONObject(ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD)), "proxy");
        assertEquals("vless", proxy.getString("protocol"));
        JSONObject vnext = proxy.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0);
        assertEquals(HOST, vnext.getString("address"));
        assertEquals(443, vnext.getInt("port"));
        assertEquals(UUID, vnext.getJSONArray("users").getJSONObject(0).getString("id"));
        assertEquals("xtls-rprx-vision", vnext.getJSONArray("users").getJSONObject(0).getString("flow"));
        assertEquals("none", vnext.getJSONArray("users").getJSONObject(0).getString("encryption"));
        JSONObject stream = proxy.getJSONObject("streamSettings");
        assertEquals("tcp", stream.getString("network"));
        assertEquals("reality", stream.getString("security"));
        assertEquals(PBK, stream.getJSONObject("realitySettings").getString("publicKey"));
        assertEquals("ab12", stream.getJSONObject("realitySettings").getString("shortId"));
        assertEquals("www.microsoft.com", stream.getJSONObject("realitySettings").getString("serverName"));
    }

    @Test
    public void uriVlessWsTls() throws Exception {
        String uri = "vless://" + UUID + "@" + HOST + ":443"
                + "?type=ws&security=tls&sni=example.test&path=%2Fws-path&host=example.test#Test";
        JSONObject proxy = findOutbound(
                new JSONObject(ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD)), "proxy");
        JSONObject stream = proxy.getJSONObject("streamSettings");
        assertEquals("ws", stream.getString("network"));
        assertEquals("tls", stream.getString("security"));
        assertEquals("example.test", stream.getJSONObject("tlsSettings").getString("serverName"));
        assertEquals("/ws-path", stream.getJSONObject("wsSettings").getString("path"));
        assertEquals("example.test",
                stream.getJSONObject("wsSettings").getJSONObject("headers").getString("Host"));
    }

    @Test
    public void uriVmess() throws Exception {
        JSONObject vmess = new JSONObject()
                .put("v", "2").put("ps", "Test").put("add", HOST).put("port", "443")
                .put("id", UUID).put("aid", "0").put("net", "ws").put("type", "none")
                .put("host", "example.test").put("path", "/vmess").put("tls", "tls")
                .put("sni", "example.test").put("scy", "auto");
        String uri = "vmess://" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(vmess.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject proxy = findOutbound(
                new JSONObject(ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD)), "proxy");
        assertEquals("vmess", proxy.getString("protocol"));
        JSONObject user = proxy.getJSONObject("settings").getJSONArray("vnext")
                .getJSONObject(0).getJSONArray("users").getJSONObject(0);
        assertEquals(UUID, user.getString("id"));
        assertEquals("auto", user.getString("security"));
        assertEquals(0, user.getInt("alterId"));
        JSONObject stream = proxy.getJSONObject("streamSettings");
        assertEquals("ws", stream.getString("network"));
        assertEquals("tls", stream.getString("security"));
        assertEquals("example.test", stream.getJSONObject("tlsSettings").getString("serverName"));
        assertEquals("/vmess", stream.getJSONObject("wsSettings").getString("path"));
    }

    @Test
    public void uriTrojan() throws Exception {
        String uri = "trojan://synthetic-trojan-pass@" + HOST + ":443"
                + "?sni=example.test&alpn=h2,http/1.1#Test";
        String out = ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD);
        JSONObject proxy = findOutbound(new JSONObject(out), "proxy");
        assertEquals("trojan", proxy.getString("protocol"));
        assertEquals("synthetic-trojan-pass",
                proxy.getJSONObject("settings").getJSONArray("servers").getJSONObject(0).getString("password"));
        JSONObject stream = proxy.getJSONObject("streamSettings");
        assertEquals("tls", stream.getString("security"));
        assertEquals("example.test", stream.getJSONObject("tlsSettings").getString("serverName"));
        assertEquals("h2", stream.getJSONObject("tlsSettings").getJSONArray("alpn").getString(0));
        // Xray-core >= v26.2 removed allowInsecure: never emitted.
        assertFalse("allowInsecure must never appear in generated configs",
                out.contains("allowInsecure"));
        ConfigTranslator.validate(out);
    }

    @Test
    public void uriShadowsocksBothForms() throws Exception {
        // Form 1: ss://base64(method:password)@host:port
        String auth1 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("aes-256-gcm:synthetic-ss-pass".getBytes(StandardCharsets.UTF_8));
        JSONObject p1 = findOutbound(new JSONObject(ConfigTranslator.toXrayConfig(
                "ss://" + auth1 + "@" + HOST + ":8388#Test", new ConfigTranslator.Options(), TUN_FD)), "proxy");
        assertEquals("shadowsocks", p1.getString("protocol"));
        JSONObject s1 = p1.getJSONObject("settings").getJSONArray("servers").getJSONObject(0);
        assertEquals("aes-256-gcm", s1.getString("method"));
        assertEquals("synthetic-ss-pass", s1.getString("password"));
        assertEquals(8388, s1.getInt("port"));

        // Form 2: ss://base64(method:password@host:port)
        String auth2 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("chacha20-ietf-poly1305:synthetic-ss-pass2@" + HOST + ":8389")
                        .getBytes(StandardCharsets.UTF_8));
        JSONObject p2 = findOutbound(new JSONObject(ConfigTranslator.toXrayConfig(
                "ss://" + auth2, new ConfigTranslator.Options(), TUN_FD)), "proxy");
        JSONObject s2 = p2.getJSONObject("settings").getJSONArray("servers").getJSONObject(0);
        assertEquals("chacha20-ietf-poly1305", s2.getString("method"));
        assertEquals("synthetic-ss-pass2", s2.getString("password"));
        assertEquals(8389, s2.getInt("port"));
    }

    @Test
    public void uriHysteria2Rejected() throws Exception {
        assertUnsupportedAfterSwitch(
                "hysteria2://synthetic-hy2-pass@" + HOST + ":443?sni=example.test#Test");
        assertUnsupportedAfterSwitch(
                "hy2://synthetic-hy2-pass@" + HOST + ":443?sni=example.test#Test");
    }

    @Test
    public void uriTuicRejected() throws Exception {
        assertUnsupportedAfterSwitch(
                "tuic://" + UUID + ":synthetic-tuic-pass@" + HOST + ":8443?sni=example.test#Test");
    }

    @Test
    public void uriWireGuardRejected() throws Exception {
        assertUnsupportedAfterSwitch(
                "wireguard://c2VydmVyLXB1YmxpYy1rZXk@" + HOST + ":51820"
                        + "?privateKey=Y2xpZW50LXByaXZhdGUta2V5&address=10.0.0.2/32#Test");
        // The JSON form is rejected too (no "peers" branch any more).
        JSONObject wgJson = new JSONObject()
                .put("private_key", "Y2xpZW50LXByaXZhdGUta2V5")
                .put("address", new JSONArray().put("10.0.0.2/32"))
                .put("peers", new JSONArray().put(new JSONObject()
                        .put("address", HOST).put("port", 51820)
                        .put("public_key", "c2VydmVyLXB1YmxpYy1rZXk")
                        .put("allowed_ips", new JSONArray().put("0.0.0.0/0"))));
        try {
            ConfigTranslator.toXrayConfig(wgJson.toString(), new ConfigTranslator.Options(), TUN_FD);
            fail("wireguard JSON should have thrown");
        } catch (IllegalArgumentException e) {
            assertTrue("wireguard JSON must fail, got: " + e.getMessage(),
                    e.getMessage().contains("no outbounds")
                            || e.getMessage().toLowerCase().contains("unsupported"));
        }
    }

    @Test
    public void unknownSchemeThrows() {
        assertTranslationFails("foo://user@" + HOST + ":443", "foo");
        assertTranslationFails("http://example.test/", "http");
        assertTranslationFails("not json and not a uri", "neither");
    }

    // ------------------------------------------------------------------
    // Routing options
    // ------------------------------------------------------------------

    @Test
    public void adblockRulesOnlyWhenEnabled() throws Exception {
        String plain = ConfigTranslator.toXrayConfig(
                "trojan://synthetic-pass@" + HOST + ":443?sni=example.test",
                new ConfigTranslator.Options(false, false), TUN_FD);
        assertFalse("adblock off must not mention doubleclick",
                plain.contains("doubleclick.net"));

        String blocked = ConfigTranslator.toXrayConfig(
                "trojan://synthetic-pass@" + HOST + ":443?sni=example.test",
                new ConfigTranslator.Options(true, false), TUN_FD);
        assertTrue("adblock on must include the domain list",
                blocked.contains("domain:doubleclick.net"));
        JSONObject cfg = new JSONObject(blocked);
        JSONArray rules = cfg.getJSONObject("routing").getJSONArray("rules");
        boolean foundBlock = false;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.getJSONObject(i);
            if ("block".equals(r.optString("outboundTag"))
                    && r.optJSONArray("domain") != null) {
                foundBlock = true;
            }
        }
        assertTrue("adblock on must add a block route rule", foundBlock);
    }

    @Test
    public void directIrRulesOnlyWhenEnabled() throws Exception {
        String uri = "trojan://synthetic-pass@" + HOST + ":443?sni=example.test";
        String off = ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(false, false), TUN_FD);
        assertFalse("directIr off must not route .ir direct", off.contains("domain:ir"));

        String on = ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(false, true), TUN_FD);
        assertTrue("directIr on must include a .ir rule", on.contains("domain:ir"));
        JSONObject cfg = new JSONObject(on);
        JSONArray rules = cfg.getJSONObject("routing").getJSONArray("rules");
        boolean foundDirect = false;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.getJSONObject(i);
            if ("direct".equals(r.optString("outboundTag"))
                    && r.optJSONArray("domain") != null) {
                foundDirect = true;
            }
        }
        assertTrue("directIr on must add a direct route rule", foundDirect);
    }

    // xray-core app/router rejects a routing rule with no effective
    // fields at core.New ("this rule has no effective fields") — the
    // owner's phone hit exactly that on the bare catch-all rule, which
    // parses fine. Every variant the app can emit must carry an
    // effective field on every rule, and the catch-all must match all
    // traffic via network tcp,udp.
    @Test
    public void routingRulesAlwaysHaveEffectiveFields() throws Exception {
        String uri = "trojan://synthetic-pass@" + HOST + ":443?sni=example.test";
        java.io.File dir = new java.io.File(
                System.getProperty("java.io.tmpdir"),
                "meta-vpn-geodata-rules-test-" + System.nanoTime());
        assertTrue(dir.mkdirs());
        try {
            new java.io.FileOutputStream(new java.io.File(dir, "geoip.dat")).close();
            new java.io.FileOutputStream(new java.io.File(dir, "geosite.dat")).close();
            ConfigTranslator.Options[] variants = {
                    new ConfigTranslator.Options(false, false),
                    new ConfigTranslator.Options(true, false),
                    new ConfigTranslator.Options(false, true),
                    new ConfigTranslator.Options(true, true),
                    new ConfigTranslator.Options(false, true, dir.getAbsolutePath()),
                    new ConfigTranslator.Options(true, true, dir.getAbsolutePath()),
            };
            for (ConfigTranslator.Options opts : variants) {
                String out = ConfigTranslator.toXrayConfig(uri, opts, TUN_FD);
                JSONObject cfg = new JSONObject(out);
                JSONArray rules = cfg.getJSONObject("routing").getJSONArray("rules");
                assertTrue("routing must have rules", rules.length() > 0);
                for (int i = 0; i < rules.length(); i++) {
                    assertRuleHasEffectiveField(rules.getJSONObject(i), i);
                }
                JSONObject last = rules.getJSONObject(rules.length() - 1);
                assertEquals("catch-all must go to the proxy",
                        "proxy", last.optString("outboundTag"));
                assertEquals("catch-all must match all traffic",
                        "tcp,udp", last.optString("network"));
            }
        } finally {
            new java.io.File(dir, "geoip.dat").delete();
            new java.io.File(dir, "geosite.dat").delete();
            dir.delete();
        }
    }

    private static void assertRuleHasEffectiveField(JSONObject rule, int index) {
        // Exactly infra/conf parseFieldRule's keys; geoip/geosite are
        // not routing fields and must not count as effective.
        String[] fields = {"domain", "domains", "ip", "port", "network",
                "source", "sourceIP", "sourcePort", "user", "inboundTag",
                "protocol", "attrs", "localIP", "localPort", "process",
                "vlessRoute"};
        for (String f : fields) {
            if (!rule.has(f)) {
                continue;
            }
            Object v = rule.opt(f);
            if (v instanceof JSONArray && ((JSONArray) v).length() > 0) {
                return;
            }
            if (v instanceof JSONObject && ((JSONObject) v).length() > 0) {
                return;
            }
            if (v instanceof String && !((String) v).isEmpty()) {
                return;
            }
            if (v != null && !(v instanceof JSONArray) && !(v instanceof JSONObject)
                    && !(v instanceof String)) {
                return;
            }
        }
        fail("routing rule " + index + " has no effective fields: " + rule);
    }

    @Test
    public void geodataFilesAddGeoipGeositeRules() throws Exception {
        java.io.File dir = new java.io.File(
                System.getProperty("java.io.tmpdir"),
                "meta-vpn-geodata-test-" + System.nanoTime());
        assertTrue(dir.mkdirs());
        try {
            new java.io.FileOutputStream(new java.io.File(dir, "geoip.dat")).close();
            new java.io.FileOutputStream(new java.io.File(dir, "geosite.dat")).close();
            ConfigTranslator.Options opts = new ConfigTranslator.Options(false, true, dir.getAbsolutePath());
            String out = ConfigTranslator.toXrayConfig(
                    "trojan://synthetic-pass@" + HOST + ":443?sni=example.test", opts, TUN_FD);
            JSONObject cfg = new JSONObject(out);
            JSONArray rules = cfg.getJSONObject("routing").getJSONArray("rules");
            // Separate rules per matcher: Xray ANDs fields within one
            // rule, so a combined domain+geoip+geosite rule would only
            // match traffic satisfying all three (2026-12-19 fix).
            boolean foundGeoip = false;
            boolean foundGeosite = false;
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.getJSONObject(i);
                // "geoip"/"geosite" are not routing fields in xray-core;
                // the parser drops them silently. Real forms:
                // ip:["geoip:ir"], domain:["geosite:category-ir"].
                assertFalse("geoip is not a routing field", r.has("geoip"));
                assertFalse("geosite is not a routing field", r.has("geosite"));
                if ("direct".equals(r.optString("outboundTag")) && r.has("ip")
                        && r.getJSONArray("ip").toString().contains("geoip:ir")) {
                    foundGeoip = true;
                }
                if ("direct".equals(r.optString("outboundTag")) && r.has("domain")
                        && r.getJSONArray("domain").toString()
                                .contains("geosite:category-ir")) {
                    foundGeosite = true;
                }
            }
            assertTrue("geodata present must add a geoip:ir direct rule", foundGeoip);
            assertTrue("geodata present must add a geosite:category-ir direct rule", foundGeosite);
            // The localhost DNS server for .ir domains must be present too.
            JSONObject dns = cfg.getJSONObject("dns");
            JSONObject localDns = dns.getJSONArray("servers").getJSONObject(0);
            assertEquals("localhost", localDns.getString("address"));
            assertTrue(localDns.getJSONArray("domains").toString().contains("geosite:category-ir"));
        } finally {
            for (java.io.File f : dir.listFiles()) {
                f.delete();
            }
            dir.delete();
        }
    }

    @Test
    public void directIrWithoutGeodataIsSuffixOnly() throws Exception {
        ConfigTranslator.Options opts = new ConfigTranslator.Options(false, true);
        String out = ConfigTranslator.toXrayConfig(
                "trojan://synthetic-pass@" + HOST + ":443?sni=example.test", opts, TUN_FD);
        assertTrue("suffix rule must still exist without geodata", out.contains("domain:ir"));
        assertFalse("no geoip rule without geoip.dat", out.contains("geoip:"));
        assertFalse("no geosite rule without geosite.dat", out.contains("geosite:"));
        JSONObject cfg = new JSONObject(out);
        // The localhost DNS entry still covers .ir by suffix.
        JSONObject localDns = cfg.getJSONObject("dns").getJSONArray("servers").getJSONObject(0);
        assertEquals("localhost", localDns.getString("address"));
    }

    // ------------------------------------------------------------------
    // Skeleton + validate()
    // ------------------------------------------------------------------

    @Test
    public void commonSkeletonPresent() throws Exception {
        String out = ConfigTranslator.toXrayConfig(
                "trojan://synthetic-pass@" + HOST + ":443?sni=example.test",
                new ConfigTranslator.Options(), TUN_FD);
        assertCommonSkeleton(new JSONObject(out));
        ConfigTranslator.validate(out);
    }

    @Test
    public void validateRejectsBadConfigs() throws Exception {
        assertValidateFails("");
        assertValidateFails("{not json");
        assertValidateFails(new JSONObject().put("log", new JSONObject()).toString());
        // No tun inbound.
        assertValidateFails(new JSONObject()
                .put("inbounds", new JSONArray().put(new JSONObject().put("protocol", "socks")))
                .put("dns", new JSONObject())
                .put("stats", new JSONObject())
                .put("outbounds", new JSONArray())
                .put("routing", new JSONObject().put("rules", new JSONArray()))
                .toString());
        // No proxy outbound.
        assertValidateFails(new JSONObject()
                .put("inbounds", new JSONArray().put(new JSONObject().put("protocol", "tun")))
                .put("dns", new JSONObject())
                .put("stats", new JSONObject())
                .put("outbounds", new JSONArray()
                        .put(new JSONObject().put("tag", "direct").put("protocol", "freedom")))
                .put("routing", new JSONObject().put("rules", new JSONArray()))
                .toString());
        // No stats section (counters would not work).
        String noStats = ConfigTranslator.toXrayConfig(
                "trojan://synthetic-pass@" + HOST + ":443?sni=example.test",
                new ConfigTranslator.Options(), TUN_FD);
        JSONObject stripped = new JSONObject(noStats);
        stripped.remove("stats");
        assertValidateFails(stripped.toString());
    }

    // ------------------------------------------------------------------
    // Served matrix (2026-12-09, Issue 1) — every combination the live
    // panel serves (65 links, 13 classes). Synthetic fixtures only.
    // ------------------------------------------------------------------

    // Synthetic mlkem768 seed, same shape as GenMatrixConfig's: 32 zero
    // bytes as 43-char base64url. The core parses it; the key is dummy.
    private static final String MLKEM_SEED = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String ENC_NATIVE =
            "mlkem768x25519plus.native.0rtt." + MLKEM_SEED;

    @Test
    public void matrixUriVlessXhttpReality() throws Exception {
        String uri = "vless://" + UUID + "@" + HOST + ":443"
                + "?type=xhttp&security=reality&sni=www.microsoft.com&fp=chrome"
                + "&pbk=" + PBK + "&sid=ab12&path=%2Fxhttp&host=cdn.example.test#Test";
        JSONObject proxy = findOutbound(
                new JSONObject(ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD)), "proxy");
        JSONObject stream = proxy.getJSONObject("streamSettings");
        assertEquals("xhttp", stream.getString("network"));
        assertEquals("reality", stream.getString("security"));
        assertEquals(PBK, stream.getJSONObject("realitySettings").getString("publicKey"));
        assertEquals("/xhttp", stream.getJSONObject("xhttpSettings").getString("path"));
        assertEquals("cdn.example.test", stream.getJSONObject("xhttpSettings").getString("host"));
        assertEquals("none", proxyUser(proxy).getString("encryption"));
        ConfigTranslator.validate(
                ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD));
    }

    @Test
    public void matrixUriVlessHttpupgradeEncryptionPassthrough() throws Exception {
        // The translator used to hard-code encryption "none" and drop
        // the URI's encryption param — the 7 served mlkem768 servers
        // would then handshake plain and die. The param must survive.
        String uri = "vless://" + UUID + "@" + HOST + ":443"
                + "?type=httpupgrade&security=none&encryption=" + ENC_NATIVE + "&path=%2Fup#Test";
        JSONObject proxy = findOutbound(
                new JSONObject(ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD)), "proxy");
        assertEquals(ENC_NATIVE, proxyUser(proxy).getString("encryption"));
        JSONObject stream = proxy.getJSONObject("streamSettings");
        assertEquals("httpupgrade", stream.getString("network"));
        assertEquals("none", stream.getString("security"));
        assertEquals("/up", stream.getJSONObject("httpupgradeSettings").getString("path"));
        ConfigTranslator.validate(
                ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD));
    }

    @Test
    public void matrixUriVlessTcpRealityAndVision() throws Exception {
        String base = "vless://" + UUID + "@" + HOST + ":443"
                + "?type=tcp&security=reality&sni=www.microsoft.com&fp=chrome"
                + "&pbk=" + PBK + "&sid=ab12";
        JSONObject plain = findOutbound(new JSONObject(ConfigTranslator.toXrayConfig(
                base + "#Test", new ConfigTranslator.Options(), TUN_FD)), "proxy");
        assertEquals("reality", plain.getJSONObject("streamSettings").getString("security"));
        assertEquals("none", proxyUser(plain).getString("encryption"));
        // Same, with the xtls-rprx-vision flow: allowed (REALITY is a
        // TLS-grade layer underneath Vision).
        JSONObject vision = findOutbound(new JSONObject(ConfigTranslator.toXrayConfig(
                base + "&flow=xtls-rprx-vision#Test", new ConfigTranslator.Options(), TUN_FD)), "proxy");
        assertEquals("xtls-rprx-vision", proxyUser(vision).getString("flow"));
        assertEquals("reality", vision.getJSONObject("streamSettings").getString("security"));
    }

    @Test
    public void matrixUriVlessPlainTcpAndWsEmitStreamSettings() throws Exception {
        // Plain TCP with no query params used to produce NO streamSettings
        // at all (the old null return) — the phone then failed with the
        // transport-security error. The translator now always emits it.
        JSONObject tcp = findOutbound(new JSONObject(ConfigTranslator.toXrayConfig(
                "vless://" + UUID + "@" + HOST + ":443#Test",
                new ConfigTranslator.Options(), TUN_FD)), "proxy");
        assertTrue("plain TCP must carry streamSettings", tcp.has("streamSettings"));
        assertEquals("tcp", tcp.getJSONObject("streamSettings").getString("network"));
        assertEquals("none", tcp.getJSONObject("streamSettings").getString("security"));
        assertEquals("none", proxyUser(tcp).getString("encryption"));

        JSONObject ws = findOutbound(new JSONObject(ConfigTranslator.toXrayConfig(
                "vless://" + UUID + "@" + HOST + ":443?type=ws&security=none&path=%2Fws&host=example.test#Test",
                new ConfigTranslator.Options(), TUN_FD)), "proxy");
        assertEquals("ws", ws.getJSONObject("streamSettings").getString("network"));
        assertEquals("none", ws.getJSONObject("streamSettings").getString("security"));
        assertEquals("/ws", ws.getJSONObject("streamSettings").getJSONObject("wsSettings").getString("path"));
        ConfigTranslator.validate(ConfigTranslator.toXrayConfig(
                "vless://" + UUID + "@" + HOST + ":443?type=ws&security=none&path=%2Fws&host=example.test#Test",
                new ConfigTranslator.Options(), TUN_FD));
    }

    @Test
    public void matrixUriVlessXhttpTls() throws Exception {
        String uri = "vless://" + UUID + "@" + HOST + ":443"
                + "?type=xhttp&security=tls&sni=example.test&fp=chrome&path=%2Fxhttp&host=example.test#Test";
        JSONObject proxy = findOutbound(
                new JSONObject(ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD)), "proxy");
        JSONObject stream = proxy.getJSONObject("streamSettings");
        assertEquals("xhttp", stream.getString("network"));
        assertEquals("tls", stream.getString("security"));
        assertEquals("example.test", stream.getJSONObject("tlsSettings").getString("serverName"));
        assertEquals("/xhttp", stream.getJSONObject("xhttpSettings").getString("path"));
    }

    @Test
    public void matrixUriVmessTcpNone() throws Exception {
        JSONObject vmess = new JSONObject()
                .put("v", "2").put("ps", "Test").put("add", HOST).put("port", "443")
                .put("id", UUID).put("aid", "0").put("net", "tcp").put("type", "none")
                .put("host", "").put("path", "").put("tls", "none").put("scy", "auto");
        String uri = "vmess://" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(vmess.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject proxy = findOutbound(
                new JSONObject(ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD)), "proxy");
        assertEquals("vmess", proxy.getString("protocol"));
        JSONObject stream = proxy.getJSONObject("streamSettings");
        assertEquals("tcp", stream.getString("network"));
        assertEquals("none", stream.getString("security"));
        ConfigTranslator.validate(ConfigTranslator.toXrayConfig(uri, new ConfigTranslator.Options(), TUN_FD));
    }

    @Test
    public void matrixJsonVlessPlainTcpAndWsNoSecurity() throws Exception {
        // JSON path, plain TCP + security none (6 served) — was failing
        // on the phone under core v26.11.9.
        JSONObject tcpStream = new JSONObject().put("network", "tcp").put("security", "none");
        String tcpOut = ConfigTranslator.toXrayConfig(
                xrayWithProxy("vless", vlessSettings("tcp"), tcpStream),
                new ConfigTranslator.Options(), TUN_FD);
        JSONObject tcpProxy = findOutbound(new JSONObject(tcpOut), "proxy");
        assertEquals("none", tcpProxy.getJSONObject("streamSettings").getString("security"));
        ConfigTranslator.validate(tcpOut);

        // JSON path, WS with NO security key at all (3 served) — the
        // exact shape of the failing server (Germany, taghvim365-m1).
        JSONObject wsStream = new JSONObject()
                .put("network", "ws")
                .put("wsSettings", new JSONObject()
                        .put("path", "/ws-path")
                        .put("headers", new JSONObject().put("Host", "example.test")));
        String wsOut = ConfigTranslator.toXrayConfig(
                xrayWithProxy("vless", vlessSettings("tcp"), wsStream),
                new ConfigTranslator.Options(), TUN_FD);
        JSONObject wsProxy = findOutbound(new JSONObject(wsOut), "proxy");
        assertEquals("ws", wsProxy.getJSONObject("streamSettings").getString("network"));
        assertFalse("365-m1 shape has no security key",
                wsProxy.getJSONObject("streamSettings").has("security"));
        ConfigTranslator.validate(wsOut);
    }

    @Test
    public void matrixJsonVlessWsTlsAndTcpTlsVision() throws Exception {
        JSONObject wsStream = new JSONObject()
                .put("network", "ws").put("security", "tls")
                .put("tlsSettings", new JSONObject().put("serverName", "example.test"))
                .put("wsSettings", new JSONObject()
                        .put("path", "/ws-path")
                        .put("headers", new JSONObject().put("Host", "example.test")));
        String wsOut = ConfigTranslator.toXrayConfig(
                xrayWithProxy("vless", vlessSettings("tcp"), wsStream),
                new ConfigTranslator.Options(), TUN_FD);
        assertEquals("tls", findOutbound(new JSONObject(wsOut), "proxy")
                .getJSONObject("streamSettings").getString("security"));

        // TCP + TLS + xtls-rprx-vision flow (3 served).
        JSONObject visionSettings = new JSONObject().put("vnext", new JSONArray()
                .put(new JSONObject().put("address", HOST).put("port", 443)
                        .put("users", new JSONArray().put(new JSONObject()
                                .put("id", UUID).put("encryption", "none")
                                .put("flow", "xtls-rprx-vision")))));
        JSONObject tlsStream = new JSONObject()
                .put("network", "tcp").put("security", "tls")
                .put("tlsSettings", new JSONObject().put("serverName", "example.test"));
        String visionOut = ConfigTranslator.toXrayConfig(
                xrayWithProxy("vless", visionSettings, tlsStream),
                new ConfigTranslator.Options(), TUN_FD);
        JSONObject visionProxy = findOutbound(new JSONObject(visionOut), "proxy");
        assertEquals("xtls-rprx-vision", proxyUser(visionProxy).getString("flow"));
        assertEquals("tls", visionProxy.getJSONObject("streamSettings").getString("security"));
        ConfigTranslator.validate(visionOut);
    }

    // ------------------------------------------------------------------
    // Combination guard — genuinely unbuildable combinations fail loudly
    // in Java with the combination named, never on the phone.
    // ------------------------------------------------------------------

    @Test
    public void guardRealityOverWsThrows() throws Exception {
        JSONObject stream = new JSONObject()
                .put("network", "ws").put("security", "reality")
                .put("realitySettings", new JSONObject()
                        .put("serverName", "www.microsoft.com").put("publicKey", PBK)
                        .put("shortId", "").put("fingerprint", "chrome"))
                .put("wsSettings", new JSONObject().put("path", "/ws"));
        assertGuardFails(xrayWithProxy("vless", vlessSettings("tcp"), stream),
                "REALITY", "ws");
    }

    @Test
    public void guardRealityOverHttpupgradeThrows() throws Exception {
        JSONObject stream = new JSONObject()
                .put("network", "httpupgrade").put("security", "reality")
                .put("realitySettings", new JSONObject()
                        .put("serverName", "www.microsoft.com").put("publicKey", PBK)
                        .put("shortId", "").put("fingerprint", "chrome"))
                .put("httpupgradeSettings", new JSONObject().put("path", "/up"));
        assertGuardFails(xrayWithProxy("vless", vlessSettings("tcp"), stream),
                "REALITY", "httpupgrade");
    }

    @Test
    public void guardVisionWithoutTlsOrRealityThrows() {
        // Vision over plain TCP: the core accepts the config but the
        // dial fails cryptically at first use — reject it here instead.
        assertGuardFails("vless://" + UUID + "@" + HOST + ":443"
                        + "?type=tcp&security=none&flow=xtls-rprx-vision#Test",
                "xtls-rprx-vision", "TLS");
        // Same over XHTTP with no security.
        assertGuardFails("vless://" + UUID + "@" + HOST + ":443"
                        + "?type=xhttp&security=none&flow=xtls-rprx-vision#Test",
                "xtls-rprx-vision", "TLS");
    }

    @Test
    public void guardBadVlessEncryptionThrows() {
        assertGuardFails("vless://" + UUID + "@" + HOST + ":443"
                        + "?type=tcp&security=none&encryption=not-a-real-encryption#Test",
                "encryption", "not-a-real-encryption");
    }

    @Test
    public void guardUnknownSecurityThrows() {
        assertGuardFails("vless://" + UUID + "@" + HOST + ":443"
                        + "?type=tcp&security=bogus#Test",
                "security", "bogus");
    }

    private static void assertGuardFails(String payload, String... needles) {
        try {
            ConfigTranslator.toXrayConfig(payload, new ConfigTranslator.Options(), TUN_FD);
            fail("guard should have thrown for: " + payload);
        } catch (IllegalArgumentException e) {
            for (String needle : needles) {
                assertTrue("guard error must name \"" + needle + "\": " + e.getMessage(),
                        e.getMessage().contains(needle));
            }
        }
    }

    private static JSONObject proxyUser(JSONObject proxy) throws Exception {
        return proxy.getJSONObject("settings").getJSONArray("vnext")
                .getJSONObject(0).getJSONArray("users").getJSONObject(0);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static JSONObject findOutbound(JSONObject cfg, String tag) throws Exception {
        JSONArray outbounds = cfg.getJSONArray("outbounds");
        for (int i = 0; i < outbounds.length(); i++) {
            JSONObject ob = outbounds.getJSONObject(i);
            if (tag.equals(ob.optString("tag"))) {
                return ob;
            }
        }
        fail("no outbound tagged \"" + tag + "\" in " + cfg);
        return null; // unreachable
    }

    private static void assertCommonSkeleton(JSONObject cfg) throws Exception {
        JSONObject tun = cfg.getJSONArray("inbounds").getJSONObject(0);
        assertEquals("tun", tun.getString("protocol"));
        assertEquals("tun-in", tun.getString("tag"));
        // 1280: 1500 black-holed large packets under proxy encapsulation
        // (2026-12-19 "only Telegram works").
        assertEquals(1280, tun.getJSONObject("settings").getInt("mtu"));
        // Regression: an empty tun name makes Xray enumerate system
        // interfaces (net.Interfaces -> netlink), which the Android app
        // sandbox denies — connect failed on the owner's phone with
        // "fail to get system interface information: route ip+net:
        // netlinkrib: permission denied" (2026-12-09).
        assertEquals("tun0", tun.getJSONObject("settings").getString("name"));
        assertTrue("sniffing must be enabled", tun.getJSONObject("sniffing").getBoolean("enabled"));
        JSONArray destOverride = tun.getJSONObject("sniffing").getJSONArray("destOverride");
        assertEquals("http", destOverride.getString(0));
        assertEquals("tls", destOverride.getString(1));
        assertEquals("quic", destOverride.getString(2));
        // The TUN fd is NOT in the JSON (it travels via the environment).
        assertFalse("tun inbound must not carry an fd", tun.toString().contains("\"fd\""));

        JSONObject dns = cfg.getJSONObject("dns");
        // Public resolvers are tagged so routing sends the DNS module's
        // queries through the proxy (2026-12-19: direct UDP/53 from the
        // app process is poisoned/blocked; only Telegram worked).
        JSONObject resolver0 = dns.getJSONArray("servers").getJSONObject(0);
        assertEquals("1.1.1.1", resolver0.getString("address"));
        assertEquals(ConfigTranslator.DNS_PROXY_TAG, resolver0.getString("tag"));
        JSONObject resolver1 = dns.getJSONArray("servers").getJSONObject(1);
        assertEquals("8.8.8.8", resolver1.getString("address"));
        assertEquals(ConfigTranslator.DNS_PROXY_TAG, resolver1.getString("tag"));
        assertEquals("UseIPv4", dns.getString("queryStrategy"));

        // Stats + policy: level-0 user stats AND system outbound stats.
        assertTrue(cfg.has("stats"));
        JSONObject policy = cfg.getJSONObject("policy");
        assertTrue(policy.getJSONObject("levels").getJSONObject("0").getBoolean("statsUserUplink"));
        assertTrue(policy.getJSONObject("levels").getJSONObject("0").getBoolean("statsUserDownlink"));
        assertTrue(policy.getJSONObject("system").getBoolean("statsOutboundUplink"));
        assertTrue(policy.getJSONObject("system").getBoolean("statsOutboundDownlink"));

        // Proxy FIRST (also the dispatcher's default), then direct/block/dns.
        JSONArray outbounds = cfg.getJSONArray("outbounds");
        assertEquals("proxy", outbounds.getJSONObject(0).getString("tag"));
        findOutbound(cfg, "direct");
        findOutbound(cfg, "block");
        findOutbound(cfg, "dns");
        assertEquals("freedom", findOutbound(cfg, "direct").getString("protocol"));
        assertEquals("blackhole", findOutbound(cfg, "block").getString("protocol"));
        assertEquals("dns", findOutbound(cfg, "dns").getString("protocol"));

        // Routing: DNS-module queries -> proxy FIRST (before port-53,
        // or they would loop into the dns outbound), then port-53 ->
        // dns, catch-all -> proxy last.
        JSONArray rules = cfg.getJSONObject("routing").getJSONArray("rules");
        assertEquals("IPIfNonMatch", cfg.getJSONObject("routing").getString("domainStrategy"));
        JSONObject first = rules.getJSONObject(0);
        assertEquals(ConfigTranslator.DNS_PROXY_TAG,
                first.getJSONArray("inboundTag").getString(0));
        assertEquals("proxy", first.getString("outboundTag"));
        JSONObject second = rules.getJSONObject(1);
        assertEquals("53", second.getString("port"));
        assertEquals("dns", second.getString("outboundTag"));
        JSONObject last = rules.getJSONObject(rules.length() - 1);
        assertEquals("proxy", last.getString("outboundTag"));
        // No geoip:/geosite: references without geodata files: a geoip
        // rule makes Xray open geoip.dat at load time, which would fail
        // on a fresh install before the first download.
        assertFalse("default config must not reference geoip:", cfg.toString().contains("geoip:"));
    }

    private static JSONObject vlessSettings(String ignored) throws Exception {
        return new JSONObject().put("vnext", new JSONArray()
                .put(new JSONObject()
                        .put("address", HOST)
                        .put("port", 443)
                        .put("users", new JSONArray()
                                .put(new JSONObject()
                                        .put("id", UUID)
                                        .put("encryption", "none")
                                        .put("flow", "")))));
    }

    private static String xrayWithProxy(String protocol, JSONObject settings, JSONObject stream)
            throws Exception {
        JSONObject proxy = new JSONObject()
                .put("tag", "proxy")
                .put("protocol", protocol)
                .put("settings", settings);
        if (stream != null) {
            proxy.put("streamSettings", stream);
        }
        return new JSONObject()
                .put("remarks", "Test")
                .put("outbounds", new JSONArray()
                        .put(proxy)
                        .put(new JSONObject().put("tag", "direct").put("protocol", "freedom"))
                        .put(new JSONObject().put("tag", "block").put("protocol", "blackhole")))
                .toString();
    }

    private static void assertTranslationFails(String payload, String needle) {
        try {
            ConfigTranslator.toXrayConfig(payload, new ConfigTranslator.Options(), TUN_FD);
            fail("translation should have thrown for: " + payload);
        } catch (IllegalArgumentException e) {
            assertTrue("error should mention the problem (" + needle + "): " + e.getMessage(),
                    e.getMessage().contains(needle)
                            || e.getMessage().toLowerCase().contains("unsupported")
                            || e.getMessage().toLowerCase().contains("proxy")
                            || e.getMessage().toLowerCase().contains("neither"));
        }
    }

    private static void assertUnsupportedAfterSwitch(String payload) {
        try {
            ConfigTranslator.toXrayConfig(payload, new ConfigTranslator.Options(), TUN_FD);
            fail("translation should have thrown for: " + payload);
        } catch (IllegalArgumentException e) {
            assertTrue("error must say the protocol is no longer supported: " + e.getMessage(),
                    e.getMessage().contains("no longer supported"));
        }
    }

    // ------------------------------------------------------------------
    // proxyEndpoint — the host:port a real latency probe must dial
    // ------------------------------------------------------------------

    @Test
    public void proxyEndpointFromVlessUri() {
        String[] ep = ConfigTranslator.proxyEndpoint(
                "vless://" + UUID + "@" + HOST + ":443?security=tls&sni=example.com#test");
        assertNotNull(ep);
        assertEquals(HOST, ep[0]);
        assertEquals("443", ep[1]);
    }

    @Test
    public void proxyEndpointFromTrojanUri() {
        String[] ep = ConfigTranslator.proxyEndpoint(
                "trojan://password@" + HOST + ":8443?sni=example.com#test");
        assertNotNull(ep);
        assertEquals(HOST, ep[0]);
        assertEquals("8443", ep[1]);
    }

    @Test
    public void proxyEndpointFromShadowsocksUri() {
        String ss = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("aes-256-gcm:secret@" + HOST + ":8388").getBytes(StandardCharsets.UTF_8));
        String[] ep = ConfigTranslator.proxyEndpoint("ss://" + ss + "#test");
        assertNotNull(ep);
        assertEquals(HOST, ep[0]);
        assertEquals("8388", ep[1]);
    }

    @Test
    public void proxyEndpointFromXrayJson() throws Exception {
        String xray = new JSONObject()
                .put("outbounds", new JSONArray()
                        .put(new JSONObject()
                                .put("tag", "proxy")
                                .put("protocol", "vmess")
                                .put("settings", new JSONObject().put("vnext", new JSONArray()
                                        .put(new JSONObject()
                                                .put("address", HOST)
                                                .put("port", 2096)
                                                .put("users", new JSONArray()
                                                        .put(new JSONObject().put("id", UUID))))))))
                .toString();
        String[] ep = ConfigTranslator.proxyEndpoint(xray);
        assertNotNull(ep);
        assertEquals(HOST, ep[0]);
        assertEquals("2096", ep[1]);
    }

    @Test
    public void proxyEndpointReturnsNullForGarbage() {
        assertNull(ConfigTranslator.proxyEndpoint(null));
        assertNull(ConfigTranslator.proxyEndpoint(""));
        assertNull(ConfigTranslator.proxyEndpoint("not a uri at all"));
        assertNull(ConfigTranslator.proxyEndpoint("wireguard://unsupported"));
    }

    private static void assertValidateFails(String config) {
        try {
            ConfigTranslator.validate(config);
            fail("validate should have thrown for: " + config);
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
