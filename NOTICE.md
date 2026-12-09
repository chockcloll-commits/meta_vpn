# Third-party notices — Meta VPN

Meta VPN itself is licensed under the ISC License (see `package.json`).
The components below are bundled with the app or used to build it, each
under its own license. Nothing here replaces the upstream license texts;
the short entries below name the component, the version the app uses,
its license, and where to get its source.

## Runtime components (shipped inside the APK)

- **Xray-core** (XTLS) — **MPL-2.0**
  The VPN core. Built from source with `gomobile bind` into `xray.aar`
  from the wrapper in `xray-mobile/` (see `README.md` — the AAR is built
  fresh in CI from the pinned module version; no prebuilt binary is
  trusted or committed).
  Version: **v26.11.9** (commit `676eaf66f8f05d4d558ee7a74b4736623d3feeb9`,
  2026-11-09) — pinned in `xray-mobile/go.mod` as the Go module
  pseudo-version `v1.260327.1-0.20261109052709-676eaf66f8f0`
  (the `v26.11.9` tag itself is not consumable as a Go module version —
  see `xray-mobile/go.mod` for why).
  Source: https://github.com/xtls/xray-core
  Upstream license: Mozilla Public License 2.0 — the full text is in
  this repo's `LICENSE`.
- **Capacitor `7.6.11`** (Ionic) — MIT
  https://github.com/ionic-team/capacitor
- **@capacitor/push-notifications `7.0.7`** (Ionic) — MIT
  https://github.com/ionic-team/capacitor (plugins/push-notifications)
- **Material Symbols** (subset: the icons the app uses, `www/fonts/`) —
  Apache License 2.0
  https://github.com/google/material-design-icons
- **Vazirmatn** (Persian font, `www/fonts/`) — SIL Open Font License 1.1
  https://github.com/rastikerdar/vazirmatn
- **Plus Jakarta Sans** (Latin font, `www/fonts/`) — SIL Open Font License 1.1
  https://github.com/tokotype/PlusJakartaSans

## Build-time only (not shipped in the APK)

- **Tailwind CSS `3.4.19`** — MIT (precompiles `www/tailwind.css`)
- **jsdom `31`** — MIT (smoke-test harness only)
- **Go toolchain + golang.org/x/mobile** — BSD 3-Clause
  (build tools for the xray AAR)
- **Android Gradle Plugin `8.7.2` / AndroidX libraries** — Apache 2.0

## What is NOT in this repo

The Meta VPN **panel (server) code, panel database, and API keys are not
in this repository** — this repo is the client app only. The app talks to
the Meta panel API at runtime; the panel is operated separately.
