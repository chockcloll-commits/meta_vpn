# Meta VPN — Android app

Capacitor shell around the Meta VPN client web UI (RTL Persian, Vazirmatn,
mint-green Material 3, light + dark modes). The UI comes from the Stitch
design export, with the review defects fixed (see below).

> **Status: scaffold.** The connect flow is a clearly-marked **placeholder
> simulation** — there is no real VPN/VLESS tunnel yet. That is a later step
> (native Android `VpnService` bridge + Meta backend details).

## Project structure

```
meta-vpn-app/
├── www/                        # Web UI (Capacitor webDir)
│   ├── index.html              # 4 screens: home / servers / settings / profile
│   ├── app.js                  # State machine, connect simulation, server list,
│   │                           # theme switching, navigation
│   └── styles.css              # Theme tokens, screen switching, animations
├── android/                    # Capacitor Android project (generated, committed)
├── test/smoke.js               # jsdom smoke test for the web UI (28 checks)
├── .github/workflows/
│   └── android.yml             # GitHub Actions: builds the debug APK
├── capacitor.config.json       # appId com.meta.vpn, appName "Meta VPN"
└── package.json                # @capacitor/* 7.x
```

## Run the web UI locally

No Android SDK needed — the UI is plain HTML/CSS/JS:

```sh
npm install
npx serve www            # or: python3 -m http.server -d www 8000
```

Then open http://localhost:3000 (serve) or http://localhost:8000.

## Verify the web UI (smoke test)

```sh
npm install          # includes jsdom as a devDependency for the harness
node test/smoke.js   # 28 checks: navigation, connect simulation, server list,
                     # search, theme switching, and the 3 fixes
```

## Build the APK (GitHub Actions)

Real APK builds run on **GitHub Actions**, not on a local machine:

1. Create the repo **`meta-vpn`** on github.com (the Muse GitHub App cannot
   create repos) and grant the Muse GitHub App access to it.
2. Push this project to that repo (`main` branch).
3. The `Android APK (debug)` workflow runs on push (or manually via
   **Actions → Android APK (debug) → Run workflow**) and uploads
   `meta-vpn-debug-apk` containing `app-debug.apk`.

Local Android commands (require JDK 17 + Android SDK, not present here):

```sh
npx cap sync android
cd android && ./gradlew assembleDebug
```

## Fixes applied vs. the Stitch export

1. **Server list rebuilt** — the Stitch render had overlapping cards and
   clipped text. Rebuilt cleanly from the same content: search, region
   chips, auto-connect card, featured card, pinned servers, country
   accordions. Same data: 6 countries, 16 servers.
2. **Home header is Persian** — "Home" → «صفحه اصلی» (and "Home"/"Profile"
   subtitles in settings/profile headers → «تنظیمات» / «پروفایل»).
3. **Real Meta wordmark** — the "img" logo placeholder in the
   servers/settings/profile headers is now an inline mint shield + check
   SVG with "Meta" text. The profile avatar's external Google-hosted image
   is now a local initial circle. The fake phone status bar was dropped
   (the OS draws the real one).

## Still to do (later steps, not part of this scaffold)

- **Real tunnel:** Android `VpnService` bridge + VLESS/config delivery.
  Needs Meta backend details (server IP/domain, API, config delivery,
  login method, subscription) — not yet provided.
- **Login/signup screen:** the Stitch export has none.
- **Signed release build:** keystore + signing config in the workflow.
