# testdata — real translator-generated configs

- `real-config.json` — what the app builds on connect with adblock +
  direct-ir ON and geodata present: DNS `geosite:category-ir` + routing
  `geoip: ["ir"]` / `geosite: ["category-ir"]`. Proxy outbound: VMess
  to ipfind.laada.ir:2096 (same shape as ConfigTranslatorTest).
- `no-geodata-config.json` — same server, adblock + direct-ir OFF, no
  geodata dir: no `geoip:` / `geosite:` references anywhere.

Regenerate with the REAL Java translator whenever ConfigTranslator's
output shape changes (GenRealConfig.java lives in /tmp on the dev VM;
it calls ConfigTranslator.toXrayConfig with a VMess payload):

  javac -encoding UTF-8 -cp <json.jar> -d /tmp/genclasses \
      android/app/src/main/java/com/meta/vpn/ConfigTranslator.java \
      /tmp/GenRealConfig.java
  java -cp /tmp/genclasses:<json.jar> GenRealConfig
  cp /tmp/real-config.json /tmp/no-geodata-config.json xray-mobile/testdata/

Do NOT hand-edit these files: the Go tests assert the real config
contains `geosite:category-ir` (and the plain one contains none), so a
hand edit that drops the rule would silently un-test the bug.
