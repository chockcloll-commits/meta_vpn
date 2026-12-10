# testdata — real translator-generated configs

- `real-config.json` — what the app builds on connect with adblock +
  direct-ir ON and geodata present: DNS `geosite:category-ir` + routing
  `geoip: ["ir"]` / `geosite: ["category-ir"]`. Proxy outbound: VMess
  to ipfind.laada.ir:2096 (same shape as ConfigTranslatorTest).
- `no-geodata-config.json` — same server, adblock + direct-ir OFF, no
  geodata dir: no `geoip:` / `geosite:` references anywhere.
- `adblock-only-config.json` — adblock ON, direct-ir OFF, geodata present.
- `directir-only-config.json` — adblock OFF, direct-ir ON, geodata present.
- `both-on-no-geodata-config.json` — adblock + direct-ir ON, no geodata
  dir (direct-ir falls back to the `.ir` suffix rule only).
- `empty-rule-config.json` — NEGATIVE CONTROL: the pre-fix
  `real-config.json` (2026-12-09), whose catch-all routing rule was
  `{"type": "field", "outboundTag": "proxy"}` with no effective
  fields. core.New must FAIL on it with "this rule has no effective
  fields" — the exact error the owner's phone hit. Do NOT regenerate
  or "fix" this file; it guards the fix.

Every generated config's catch-all rule carries
`"network": "tcp,udp"` — xray-core app/router rejects a rule with no
effective fields at core.New (parse passes, instance creation fails).

Regenerate with the REAL Java translator whenever ConfigTranslator's
output shape changes (GenRealConfig.java lives in /tmp on the dev VM;
it calls ConfigTranslator.toXrayConfig with a VMess payload):

  javac -encoding UTF-8 -cp <json.jar> -d /tmp/genclasses \
      android/app/src/main/java/com/meta/vpn/ConfigTranslator.java \
      /tmp/GenRealConfig.java
  java -cp /tmp/genclasses:<json.jar> GenRealConfig
  cp /tmp/real-config.json /tmp/no-geodata-config.json xray-mobile/testdata/

## matrix-*.json — the served matrix (2026-12-09, Issue 1)

Every protocol/transport/security/flow combination the live Meta panel
serves: 65 links, 13 classes, enumerated read-only from
/opt/metavpn/metavpn.sqlite via the panel's own getUnifiedCategories.
Regenerate with GenMatrixConfig.java (same compile line, with
/tmp/GenMatrixConfig.java instead); it calls toXrayConfig on synthetic
payloads with the exact shape of the served ones (dummy UUID /
TEST-NET host / synthetic Reality key / synthetic mlkem768 seed):

- URI path (panel returns the raw URI):
  `matrix-vless-xhttp-reality-uri.json` (28 served),
  `matrix-vless-httpupgrade-enc-uri.json` (6, VLESS encryption),
  `matrix-vless-tcp-reality-uri.json` (4),
  `matrix-vless-xhttp-tls-uri.json` (3),
  `matrix-vless-tcp-reality-vision-uri.json` (2),
  `matrix-vless-xhttp-tls-enc-uri.json` (1, TLS + VLESS encryption),
  `matrix-vless-ws-none-uri.json` (1, plain WS — was failing),
  `matrix-vmess-tcp-none-uri.json` (1, plain VMess).
- JSON path (panel returns a full Xray JSON; proxy taken as-is):
  `matrix-vless-ws-tls-json.json` (6),
  `matrix-vless-tcp-none-json.json` (6, plain TCP — was failing),
  `matrix-vless-ws-nosec-json.json` (3, streamSettings with NO security
  key — the exact shape of the failing server, Germany taghvim365-m1),
  `matrix-vless-tcp-tls-vision-json.json` (3),
  `matrix-vless-xhttp-reality-json.json` (1).
- JSON path, dialerProxy chain (2026-12-10, headline fix — the proxy
  dials through a freedom outbound by tag; the old translator dropped
  it, so the config loaded yet passed 0 bytes/s on the phone):
  `matrix-vless-ws-fragment-json.json` (6 served, England 5 shape:
  ws, dialerProxy "fragment"), `matrix-vless-ws-dialer-json.json`
  (7 served, England 2 shape: ws+tls, dialerProxy "dialer").
  Regenerate with GenDialerProxyConfig.java (same compile line, with
  /tmp/GenDialerProxyConfig.java instead); it calls toXrayConfig on
  synthetic payloads with the exact shape of the served ones (dummy
  UUID / TEST-NET host), mirroring /opt/metavpn/metavpn.sqlite
  upstream_servers_json ids 594 (England 5) and 597 (England 2).

The three "was failing" files failed on the owner's phone under core
v26.11.9 with "vless without TLS or other encryption is prohibited...".
They load here because the core is pinned to v26.6.27, the last release
without validateOutboundTransportSecurity (see ../go.mod). The Go test
TestNewXrayPointServedMatrix runs core.New (real instance creation,
not just parse) on all 13. Do NOT hand-edit these files.

Do NOT hand-edit these files: the Go tests assert the real config
contains `geosite:category-ir` (and the plain one contains none), so a
hand edit that drops the rule would silently un-test the bug.
