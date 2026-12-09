# Third-party notices — Meta VPN

Meta VPN is licensed under the GNU General Public License v3.0 or later
(see `LICENSE`). The components below are bundled with the app or used
to build it, each under its own license. Nothing here replaces the
upstream license texts; the short entries below name the component, the
version the app uses, its license, and where to get its source.

## Runtime components (shipped inside the APK)

- **sing-box `v1.14.7`** (SagerNet) — **GPL-3.0-or-later**
  The VPN core. Built from source with `gomobile bind` into `libbox.aar`
  (see `README.md` — the AAR is built fresh in CI from the pinned tag;
  no prebuilt binary is trusted or committed).
  Source: https://github.com/SagerNet/sing-box/tree/v1.14.7
  Upstream license file: `LICENSE` in that tree (GPL-3.0-or-later header).
  This is why the whole app is GPL-3.0-or-later: the app embeds libbox,
  so it is a derivative work of sing-box. The full GPL-3.0 text is in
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
- **Go toolchain `1.26.x` + SagerNet gomobile fork `v0.1.12`** —
  BSD 3-Clause (build tools for the libbox AAR)
- **Android Gradle Plugin `8.7.2` / AndroidX libraries** — Apache 2.0

## What is NOT in this repo

The Meta VPN **panel (server) code, panel database, and API keys are not
in this repository** — this repo is the client app only. The app talks to
the Meta panel API at runtime; the panel is operated separately.
