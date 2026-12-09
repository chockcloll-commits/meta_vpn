# Meta VPN — Android app

Capacitor app for Meta VPN (RTL Persian, Vazirmatn, mint-green Material 3,
light + dark modes). The UI comes from the Stitch design export, with the
review defects fixed.

**Status: real tunnel.** The app connects through a native Android
`VpnService` running the sing-box core (`libbox`, built from source) and
reports usage to the Meta panel like Alpha does. Settings (ad-blocking,
direct Iranian-site routing, kill switch, auto-connect) are enforced by
the tunnel itself, not just saved as toggles. The app is wired to the
live Meta panel: `https://meta.socialito.shop/meta-api`.

**License: GPL-3.0-or-later** (see `LICENSE`). The app embeds sing-box /
libbox, which is GPL-3.0, so the whole app is GPL-3.0-or-later. Third-party
components are listed in `NOTICE.md`. The source of this app is public at
https://github.com/chockcloll-commits/meta_vpn — anyone may fork and
redistribute it under the GPL. The Meta panel (server) code is **not** in
this repo; this repo is the client app only.

## Project structure

```
meta-vpn-app/
├── www/                        # Web UI (Capacitor webDir)
│   ├── index.html              # Home / servers / settings / profile screens
│   ├── app.js                  # State machine, Tunnel bridge, server list,
│   │                           # settings sync, theme switching, navigation
│   ├── styles.css              # Theme tokens, screen switching, animations
│   └── fonts/                  # Vazirmatn, Plus Jakarta Sans, Material Symbols
├── android/                    # Capacitor Android project (generated, committed)
│   └── app/src/main/java/com/meta/vpn/
│       ├── MetaVpnService.java     # VpnService + libbox core + usage metering
│       ├── MetaVpnPlugin.java      # Capacitor plugin (the Tunnel bridge)
│       ├── ConfigTranslator.java   # /connect payload (AES) → sing-box config
│       └── MetaVpnBootReceiver.java# Auto-connect on boot
├── test/smoke.js               # jsdom smoke test for the web UI
├── .github/workflows/
│   └── android.yml             # GitHub Actions: builds libbox + debug APK
├── capacitor.config.json       # appId com.meta.vpn, appName "Meta VPN"
├── LICENSE                     # GNU GPL v3.0 (full text)
├── NOTICE.md                   # Third-party notices (sing-box, Capacitor, fonts…)
└── package.json                # @capacitor/* 7.x
```

## Run the web UI locally

No Android SDK needed — the UI is plain HTML/CSS/JS:

```sh
npm install
npx serve www            # or: python3 -m http.server -d www 8000
```

Then open http://localhost:3000 (serve) or http://localhost:8000.
Note: in the web preview there is no native tunnel plugin, so the app
honestly stays disconnected — the tunnel only runs in the Android build.

## Verify the web UI (smoke test)

```sh
npm install          # includes jsdom as a devDependency for the harness
node test/smoke.js   # navigation, tunnel bridge (mocked plugin), settings
                     # sync, plan display, server list, theme switching…
```

## Build the APK (GitHub Actions — the supported route)

Real APK builds run on **GitHub Actions**, not on a local machine:

1. Push to `main` (or `tunnel/native-vpn`) — the `Android APK (debug)`
   workflow builds `libbox.aar` from sing-box `v1.14.7` source, then the
   debug APK, and uploads `meta-vpn-debug-apk` containing `app-debug.apk`.
2. For a **signed release APK**, dispatch the workflow manually
   (**Actions → Android APK (debug) → Run workflow**) with
   `build_release: true`. It additionally builds the signed release APK
   (`meta-vpn-release-apk`) and verifies the signature with `apksigner`.
   Release signing needs four repository secrets (see below).

### Release signing

The release key is a dedicated keystore created for this app
(alias `meta-vpn-release`, RSA 2048, valid to 2051-12-03). The keystore
itself lives **outside this repo and is never committed**. CI signs from
these repository secrets (Settings → Secrets and variables → Actions):

| Secret | Value |
|---|---|
| `META_RELEASE_KEYSTORE_BASE64` | `base64 -w0` of the release keystore file |
| `META_RELEASE_STORE_PASSWORD` | keystore password |
| `META_RELEASE_KEY_ALIAS` | `meta-vpn-release` |
| `META_RELEASE_KEY_PASSWORD` | key password |

Locally, the same four values are read from environment variables
(`META_RELEASE_STORE_FILE` + the three above) or `gradle.properties`.
Without them the release build stays unsigned; debug builds are
unaffected.

## Build from a clean checkout (locally)

Prerequisites: Node 20, JDK 17.0.16 (Gradle JVM) + JDK 21 (compiler
toolchain), Android SDK (`platforms;android-35`, `build-tools;35.0.0`),
NDK `28.0.13004108`, Go 1.26.x.

```sh
# 1. Web assets
npm ci
npm run build:css

# 2. sing-box core — build libbox.aar from the pinned source tag
git clone --depth 1 --branch v1.14.7 https://github.com/SagerNet/sing-box.git
cd sing-box
GOMOBILE_VER=$(grep 'github.com/sagernet/gomobile ' go.mod | awk '{print $2}')
go install "github.com/sagernet/gomobile/cmd/gomobile@$GOMOBILE_VER"
go install "github.com/sagernet/gomobile/cmd/gobind@$GOMOBILE_VER"
export PATH="$PATH:$(go env GOPATH)/bin"
gomobile init
gomobile bind -target android -androidapi 23 \
  -javapkg io.nekohasekai -libname box \
  -tags "with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api" \
  -ldflags "-checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384" \
  -o ../meta-vpn-app/android/app/libs/libbox.aar \
  github.com/sagernet/sing-box/experimental/libbox
cd ../meta-vpn-app

# 3. Sync web assets + build
npx cap sync android
cd android && ./gradlew testDebugUnitTest assembleDebug
# Signed release (needs the four META_RELEASE_* values above):
#   ./gradlew assembleRelease
```

Notes:
- `-ldflags "-checklinkname=0"` is required: libbox linknames the
  `os.checkPidfdOnce` stdlib symbol, which only exists on 64-bit Linux,
  so the 386 link fails without it.
- `-extldflags=-Wl,-z,max-page-size=16384` is required: the NDK r28
  default page size is 16 KB on 64-bit ABIs but 4 KB on 32-bit ABIs at
  `-androidapi 23`; Android 15 (target SDK 35) requires ≥ 16 KB on
  every `LOAD` segment.
- The Gradle daemon is known to fail at startup on some minimal VMs
  ("first result from the daemon was empty"); GitHub Actions is the
  authoritative build gate in that case.

## How the tunnel works

- The panel's `/connect` returns an AES-CBC-encrypted payload (Xray JSON
  or a raw URI). The encrypted blob is passed to the native plugin
  untouched; decryption and protocol translation happen in native code
  (the key never enters the web layer).
- Supported protocols (sing-box core): VLESS, VMess, Trojan, Shadowsocks,
  Hysteria2, TUIC, WireGuard — plus anything else sing-box 1.14.x supports
  with the chosen build tags. The panel currently serves vless/vmess/ss/
  trojan links; Hysteria2/TUIC/WireGuard have no upstream feed yet.
- Usage metering: the native service counts tunnel bytes and reports
  deltas to the panel (`/profile/set-usage`) every 60 s and on
  disconnect — the same client-reports method Alpha uses. The app shows
  the panel's live remaining GB (or «نامحدود» for unlimited plans).
- Settings: ad-blocking routes a bundled ad/tracker list to the `block`
  outbound; direct Iranian-site routing sends `.ir` / `geoip:ir` to
  `direct`; kill switch keeps the TUN up in blocking mode if the core
  dies unexpectedly; auto-connect resumes the tunnel on boot and on
  app launch when it was left connected. All four are live-reloaded
  through `Tunnel.setOptions` while connected.

## Fixes applied vs. the Stitch export

1. **Server list rebuilt** — the Stitch render had overlapping cards and
   clipped text. Rebuilt cleanly from the same content: search, region
   chips, auto-connect card, featured card, pinned servers, country
   accordions.
2. **Home header is Persian** — "Home" → «صفحه اصلی».
3. **Real Meta wordmark** — the "img" logo placeholder in the
   servers/settings/profile headers is now an inline mint M mark.
   The profile avatar's external Google-hosted image is now a local
   initial circle. The fake phone status bar was dropped (the OS draws
   the real one).

## Still to do

- **Real-device tunnel test** — connect on a real phone, verify traffic
  flows, speed readout, usage landing in the panel, kill-switch behaviour
  on forced core death. Not verifiable from CI or this VM.
- **Signed release APK** — build it (CI dispatch with `build_release`)
  once the four signing secrets are set and the owner confirms.
