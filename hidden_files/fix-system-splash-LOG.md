# Fix: system splash still shows as a separate first screen (Bug 2, round 2)

Worktree: `meta-vpn-app-wt-splash`, branch `fix/system-splash`.
Base: `origin/compose/ui @ 85c0d5d` (the four-bug fix that claimed a "seamless handoff").

## Symptom

Arshia's screenshot `~/workspace/user/files/1000001806_1_ol4e.jpg` — launch,
02:09 Tehran, POCO X3 NFC (MIUI). Opening the app still shows a plain
full-screen dark-green background with ONLY the big launcher icon (rounded
mint tile + white M), no title, no dots. His order: «این هنوز اول اپ هست
پاکش کن مستقیم اسپلش خودمون دیگه».

The previous round's "seamless handoff" claim was WRONG on a real device.
This log does not repeat it: see "Honest limit" below.

## Measured evidence (pixel-sampled from the screenshot, 921x2048 JPEG)

- Background: `#007348`, sampled at 5 points across the screen (top, middle,
  bottom, edges) — uniform. It matches NOTHING in the repo (grep for
  `007348`/`0073` across all sources: zero hits).
- Icon tile: `#2ebe8b` — exactly the theme's `#2dbe8c` (JPEG noise ±1).
  The white M inside is `#fafefd` (white).
- Tile geometry (clean column/row scans): bbox x 224–687, y 788–1255
  (~464x468 px on a 921-px-wide shot, i.e. ~50% of screen width). Row
  y=900 spans the FULL width (232–687), same as the middle row — so the
  tile is NOT a circle. Corner radius fits ~110 px (~24% of side): a
  rounded square (MIUI/adaptive-icon squircle), not AOSP's circular icon
  mask. The AOSP platform splash draws the icon background as a CIRCLE;
  the core-splashscreen pre-31 compat path masks it to an OVAL (158 dp
  visible circle). Neither matches. **This screen was rendered by MIUI,
  not by AOSP's SplashScreen.**
- Nav-bar buttons are light on the dark green, status-bar icons white:
  the phone is in dark mode (02:09 AM, plausibly scheduled).

## Root cause — what #007348 is and where it comes from

Three compounding causes; only the third is app code.

1. **MIUI/HyperOS forces the splash background dark in dark mode.**
   Xiaomi replaces the app's `windowSplashScreenBackground` with a dark
   colour it derives (Monet-style extraction) from the app's mint.
   Evidence:
   - `#007348` vs the theme's `#2DBE8C`: same hue (157°), saturation
     lifted to ~1.0, lightness roughly halved (46% -> 22.5%) — exactly a
     dark tonal / "dark vibrant" derivation of the mint, not a colour
     anyone set.
   - `zoontek/react-native-bootsplash` issue #390: "[MIUI]
     windowSplashScreenBackground doesn't seem to work on Android with
     night mode activated — the background color of the splash screen
     stays in black on Android with night mode activated." Same failure
     mode: MIUI + night mode ignores the app's splash background.
   - The LSPosed module SplashScreenAdvanced documents the behaviour as
     a Xiaomi platform feature: its feature list includes "Ignore
     Xiaomi's forced dark background", and "MIUI / HyperOS and ColorOS
     are handled by dedicated branches". Defeating it requires hooking
     System UI / the framework with Xposed — there is **no app-side API**
     that disables it.
   - Corroboration inside the screenshot: the icon tile colour WAS
     honoured exactly (`#2ebe8b` = `#2dbe8c`), so the theme is being read;
     only the screen background was replaced. MIUI reads the theme's icon
     background but overrides the screen background in dark mode.

2. **The app's icon was the whole launcher icon.** The launch theme
   pointed `windowSplashScreenAnimatedIcon` at `@mipmap/ic_launcher` —
   the adaptive icon (white background layer + white-M foreground),
   which MIUI renders as a big mint squircle tile + M. The branded
   Compose splash has NO tile: the M (`MLogo`) floats bare on the
   gradient. So even where the background matched, the icon did not.

3. **The theme only set the library attrs, with no night twin.**
   `AppTheme.NoActionBarLaunch` set only the unprefixed
   `windowSplashScreenBackground` / `windowSplashScreenAnimatedIcon` /
   `windowSplashScreenIconBackgroundColor`. The `android:`-prefixed
   platform attrs were never set (the file's own comment discussed the
   `android:` prefix for `windowActionBar` but never applied it to the
   splash items). core-splashscreen 1.0.1's `values-v31` does bridge
   library -> platform attrs for AOSP, but any renderer that reads the
   `android:` attrs straight from the theme (MIUI does) never saw our
   values. There was also no `values-night` variant at all, so a
   night-mode lookup had no night-qualified values to find (bootsplash
   #390's night result was plain black — the no-night-values fallback).

Note what was ruled out, from the core-splashscreen 1.0.1 AAR
(`~/.gradle/caches/.../core-splashscreen-1.0.1.aar`):
- The library default `windowSplashScreenBackground` is
  `?android:colorBackground`; the app overrides it, so the library
  default is not the source of `#007348`.
- The `values-v31` bridge (`android:windowSplashScreenBackground` =
  `?windowSplashScreenBackground`) exists, so on AOSP the unprefixed
  value does reach the platform. The failure is MIUI-side, not AOSP.
- The compat pre-31 drawables paint the background from
  `?attr/windowSplashScreenBackground` (= `#2dbe8c`) and mask the icon
  to an oval — neither the colour nor the shape matches the screenshot.

## Fix

Goal: the perceived first screen IS the branded splash's first frame
(mint gradient top + bare white M). Everything the app controls is now
aligned to it; what the OS overrides is documented, not wished away.

- `res/values/colors.xml` (new): `@color/splash_background = #2DBE8C` —
  one shared colour resource for the launch theme.
- `ui/theme/Theme.kt`: new `BrandMint` constant (`"#2DBE8C".toMetaColor()`);
  both mint schemes' `primaryContainer` now read it (they are the
  branded splash gradient's top stop, in light AND dark). The two
  remaining `"#2DBE8C"` literals in the file are the custom-accent
  fallback pick, not splash sources — left alone.
- `res/drawable/splash_icon.xml` (new): the M mark ALONE as a vector —
  the exact `MLogo` geometry (48-box polyline
  `M11 39V13L24 27L37 13V39`, stroke 6.5, dot at (24, 28.5) r=2.6),
  centred in a 144 viewport (offset +48). The system scales the icon
  to a 288 dp box (240 dp with an icon background), so the M renders
  52 dp wide with a 13 dp stroke — exactly the branded M's size
  (96 dp `MLogo` box). Solid white: the branded M's white->55% gradient
  fade is a subtlety a flat icon cannot carry, and solid survives every
  renderer's vector support.
- `res/values/styles.xml` (`AppTheme.NoActionBarLaunch`): background,
  animated icon and icon background now set in BOTH forms (library attr
  + `android:`-prefixed platform attr), all reading
  `@color/splash_background` / `@drawable/splash_icon`; `windowBackground`
  and status/nav-bar colours read the same resource. The launcher icon
  is no longer referenced by any splash theme item.
- `res/values-night/styles.xml` (new): night twin of the launch theme
  with IDENTICAL splash values (a style is not merged across
  qualifiers — the night file carries the full item list), so a
  night-mode lookup can never fall back to a default/dark colour.
- `MainActivity.kt`: mechanism UNCHANGED (release on first Compose
  frame + branded 1.5 s hold + `startupDone` + 5 s failsafe; no
  4–6 s cold start reintroduced). Only the comments changed: the false
  "seamless handoff" claim is replaced with the honest version.
- `windowSplashScreenIconBackgroundColor` is deliberately KEPT at mint
  (both forms). On AOSP it is a mint circle on a mint background, i.e.
  invisible. On MIUI it keeps the icon tile mint — and the tile's mint
  is what MIUI's forced-dark background is derived from. Dropping it
  risks MIUI falling back to a black background (bootsplash #390: no
  icon background -> black in night mode). If the phone test shows the
  tile itself is the problem, this is the one value to revisit.

## Verification

- New tests in `SplashHoldThemeTest` (Bug 2 round 2):
  `launchSplash_matchesBrandedFirstFrame` — asserts, with no hardcoded
  duplicate hex, that `@color/splash_background` == `BrandMint`, that
  the mint scheme's `primaryContainer` (light AND dark) == `BrandMint`,
  and that the launch theme resolves background/icon/icon-background to
  `@color/splash_background` / `@drawable/splash_icon` /
  `@color/splash_background` in BOTH attr forms (library + `android:`).
  `launchSplash_night_matchesDay` — same resolutions under a `night`
  qualifier (values-night twin pinned to the day values).
- New screenshot tests in `AllScreensScreenshotTest`: `splash2-light-360`,
  `splash2-dark-360`, `splash2-light-393`, `splash2-dark-393` — the
  branded splash (the first frame the OS splash must match) at both
  widths, both themes. PNGs:
  `~/workspace/goals/meta-vpn-android-app/hidden_files/compose-ui/screenshots/splash2-{light,dark}-{360,393}.png`
- Local Gradle (this VM; CI is the authoritative gate):
  - `SplashHoldThemeTest`: BUILD SUCCESSFUL in 24m 3s, 6 tests, 0 failures
    (4 pre-existing + `launchSplash_matchesBrandedFirstFrame` +
    `launchSplash_night_matchesDay`).
  - `splash2_*` screenshot tests: BUILD SUCCESSFUL in 5m 11s, 4 tests,
    0 failures; PNGs written (see paths above). Pixel check on
    `splash2-light-360.png`: top-left `#2cbd8b` (~`#2DBE8C`, 1-unit
    render rounding), centre `#379574` (mid-gradient) — the diagonal
    gradient starts at the branded mint as designed. Light and dark
    PNGs are identical (the splash is mint in both themes). Visual
    check of the 360 light PNG: mint gradient, glowing M + ring,
    "Meta VPN" title, Persian subtitle, three dots — all correct.
  - Local-run hurdles (worktree was missing gitignored/generated
    inputs; none of these are code issues): (1) first run failed at
    configuration — `capacitor-cordova-android-plugins/cordova.variables.gradle`
    absent (generated dir, restored by copying the three files from the
    main checkout, read-only); (2) `SDK location not found` — set
    `ANDROID_HOME=/home/hatch/android-sdk`; (3) `:capacitor-android` /
    `:capacitor-push-notifications` "No variants exist" — worktree had
    no `node_modules` (temporarily symlinked to the main checkout's,
    removed afterwards); (4) Java 21 toolchain not found — pass
    `-Porg.gradle.java.installations.paths=/home/hatch/jdk-21.0.13.1+2`;
    (5) `android/app/libs/xray.aar` absent (gitignored build artifact,
    copied from the main checkout); (6) one full combined run died with
    "Gradle build daemon disappeared unexpectedly" — the VM was at load
    19–32 with two sibling agents' Gradle builds running; re-ran with
    `--no-daemon --max-workers=1` and it passed. Future local runs
    should use `--no-daemon --max-workers=1` + the env above.
  - NOT verified locally (needs a real device): the actual OS splash on
    Arshia's MIUI phone — Robolectric cannot render it. CI green is
    the remaining gate; the phone test is the final proof.

## Honest limit (what this fix does NOT do)

On MIUI/HyperOS **in dark mode** the OS splash background will still
render as MIUI's dark derivation of the mint (currently `#007348`),
because Xiaomi forces it and no app-side API can stop it. What this fix
removes on that phone is every OTHER difference: no more launcher-icon
tile, the M is the same bare mark at the same size, and every theme
value the OS reads is the branded mint. The OS splash is visible only
until the first Compose frame, after which the branded splash takes
over. In light mode (and on AOSP) the OS splash should now be mint +
bare white M — visually the branded first frame.
Phone check for Arshia: launch in light mode (should be mint) vs dark
mode (will still be dark green + bare M, no tile). If the dark-mode
background CHANGES colour after this build (e.g. goes black), that
means MIUI's derivation tracks the icon, not the theme background —
report the exact colour; the icon-background value is then the lever.
