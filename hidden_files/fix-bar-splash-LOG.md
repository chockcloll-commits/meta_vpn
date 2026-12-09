# Fix log — Bugs 1 + 2 (dark "Meta VPN" bar / plain system splash)

Branch: `fix/bar-splash` (worktree `meta-vpn-app-wt-splash`, base `8b07047`).
Scope: `styles.xml`, `MainActivity.kt`, `MetaNavHost.kt` (`SplashRoute`),
`AppViewModel.kt` (one `@VisibleForTesting` seam), new test
`SplashHoldThemeTest.kt`. No login/home/servers screens touched, no
startup ordering changed, nothing re-added that the user removed.

## Bug 1 — dark "Meta VPN" bar on top of EVERY screen

Symptom (screenshots `1000001759_1_mazf.jpg` Home,
`Screenshot_2026-12-09-22-42-00-730_com.meta.vpn_3_cc0l.jpg` Servers):
a dark bar with "Meta VPN" + redacted right side, sitting above the
Compose content on every screen. The old WebView build had no such bar.

Root cause — VERIFIED, not taken on faith:
- `androidx.core:core-splashscreen:1.0.1` AAR
  (`~/.gradle/.../transformed/core-splashscreen-1.0.1/res/values/values.xml`):
  `Theme.SplashScreen` sets
  `<item name="postSplashScreenTheme">?android:attr/theme</item>`, i.e.
  the APPLICATION theme. Its `Theme.SplashScreen.Common` parent chain
  sets `windowActionBar=false` / `windowNoTitle=true` and is NoActionBar
  all the way, so the bar cannot come from the launch theme itself.
- Decompiled `SplashScreen$Impl` (javap on the AAR classes.jar):
  `setPostSplashScreenTheme(Theme, TypedValue)` resolves
  `R.attr.postSplashScreenTheme` and calls `activity.setTheme(...)`
  during `installSplashScreen()`.
- `AndroidManifest.xml`: application theme `@style/AppTheme`,
  MainActivity theme `@style/AppTheme.NoActionBarLaunch`, no
  `postSplashScreenTheme` set anywhere in the app.
- `AppTheme` parented to `Theme.AppCompat.Light.DarkActionBar` — so the
  post-splash `setTheme()` re-themed the activity to a DarkActionBar
  theme, producing a system ActionBar titled "Meta VPN" (android:label
  on app + activity) on every screen.
- Negative checks: no `TopAppBar` / `topBar` anywhere in the Compose
  code; no `setContentView` / `R.layout` usage (the
  `activity_main.xml` WebView layout is dead); no `actionBar` usage.

Fix:
1. `AppTheme.NoActionBarLaunch`: `postSplashScreenTheme` pinned
   explicitly to `@style/AppTheme.NoActionBar` (the root-cause fix),
   plus `windowActionBar=false` + `windowNoTitle=true` in BOTH forms
   — unprefixed (AppCompat attr) AND `android:`-prefixed (framework
   attr). The framework ones are required: on API 31+ the library
   redefines `Theme.SplashScreen` (values-v31) with parent
   `Base.Theme.SplashScreen.DayNight`, so `Theme.SplashScreen.Common`
   (which sets `android:windowActionBar=false`) is NOT in the chain
   there and the chain ends at `android:Theme.DeviceDefault.DayNight`,
   which HAS an ActionBar — without the `android:` items the launch
   theme itself resolved `android:windowActionBar=true` on API 31+
   (proven by a Robolectric probe; see Verification).
2. `AppTheme` re-parented `Theme.AppCompat.Light.DarkActionBar` →
   `Theme.AppCompat.Light.NoActionBar`, plus the same two window items,
   so no fallback path can ever produce an ActionBar.
3. `MainActivity.onCreate`: `actionBar?.hide()` before `setContent`
   (belt-and-braces; null / no-op with the fixed theme chain).

## Bug 2 — launch shows the plain SYSTEM splash, not the branded one

Symptom (screenshot `1000001760_2_ugmp.jpg`): flat dark-green screen
with the big launcher M icon only — no title, subtitle, or dots.
User: «مگه نباید اسپلش خودمون ک داشتیم ب اون خفنی بیاد».

Root cause — VERIFIED in code: `SplashRoute` navigated the instant
`startupDone` turned true, and startup is fast (parallel calls, no
artificial floor since the 2026-12-09 perf fix), so `startupDone` was
often already true at the route's first composition and
`SplashPlaceholder` never visibly painted. Meanwhile `MainActivity`
held the system splash (`windowSplashScreenBackground #2dbe8c` +
`@mipmap/ic_launcher`) until `startupDone`, so the user only ever saw
the flat system splash. The branded splash itself is intact
(`SplashPlaceholder`: mint gradient, glowing 96dp M, two rings,
"Meta VPN" 28sp bold, subtitle, three bouncing dots).

Fix:
1. `MainActivity`: the system splash is now released on the FIRST
   Compose frame (`SideEffect { keepSplash = false }` in `setContent`),
   not on `startupDone`. The branded splash paints underneath from
   that frame; its gradient top (#2DBE8C) == the system splash
   background and the M sits centred in both, so the handoff is a
   seamless reveal. The `startupDone` / 5 s release paths stay as
   backups.
2. `SplashRoute`: holds the branded splash for a minimum visible beat
   of 1500 ms (timed from the first composition — the frame that
   paints it, so genuinely visible time) AND `startupDone`, then
   routes onward in the existing SPEC §1.3 order (maintenance →
   forced update → tour → login → home). Startup work still runs in
   parallel underneath; nothing here serialises it or floors the work.
   Total cold-start-to-interactive is max(startup, ~1.5 s), ≤ ~2.5 s
   for a normal startup.
3. Failsafe: if startup hangs, the route still navigates after 5 s
   from entry, to HOME if logged in else LOGIN (tour / maintenance /
   forced-update gates skipped there because their state is only
   populated by the hung startup; login re-enforces forced update
   after sign-in, the tour runs on the next launch). A single
   `AtomicBoolean` guard makes navigation happen exactly once.
   Note: with a non-mint accent the system splash stays mint for its
   brief (~1 frame) life while the branded gradient follows the
   accent — a short mint flash on non-mint accents, accepted (the
   system splash background is a static theme attr and cannot follow
   the stored accent).

## Verification

- New tests `SplashHoldThemeTest` (4 tests):
  - `launchTheme_postSplashScreenTheme_isNoActionBar`: resolves the
    launch theme's `postSplashScreenTheme` attr and asserts it is
    `R.style.AppTheme_NoActionBar`.
  - `noThemeInChain_canYieldActionBar`: asserts `windowActionBar=false`
    + `windowNoTitle=true` for `AppTheme`, `AppTheme.NoActionBar`,
    `AppTheme.NoActionBarLaunch`.
  - `splash_holdsBrandedSplash_withStartupDone`: NavHost on the manual
    compose clock, `startupDone` already true before first composition
    — still on SPLASH with "Meta VPN" visible at +500 ms, on LOGIN
    after the beat (via the TOUR → LOGIN redirect for logged-out users).
  - `splash_failsafe_reachesLogin_whenStartupHangs`: startup held at
    not-done via the `testHoldStartupDone` seam — still SPLASH at +4 s,
    on LOGIN after the 5 s cap.
  - HONEST LIMIT: Roborazzi/Compose screenshots cannot render a system
    ActionBar, so no screenshot test can prove the bar's absence — the
    aapt2 theme-chain check on the built APK (below) is the real proof
    for Bug 1; the unit tests guard the theme chain against regressions.
- Local test run (full suite): `./gradlew testDebugUnitTest` —
  **BUILD SUCCESSFUL, 209 tests, 0 failures, 0 errors** (incl. the 4
  new ones; AllScreensScreenshotTest 46/46, ConfigTranslatorTest 46/46,
  LoginHome 16/16, ServersFiltering 13/13, SettingsProfile 22/22,
  Messages 25/25, Tour 8/8, UpdatePolicy 11/11, MetaVpnService 13/13,
  SplitBypass 4/4). Run took 19m 03s on this VM.
  - Two test iterations failed before this and were fixed, both
    instructive: (1) `R.attr.postSplashScreenTheme` does not exist at
    compile time — the attr lives in the library's
    `androidx.core.splashscreen.R.attr` (the app defines no attrs of
    its own, so `com.meta.vpn.R` has no `$attr` class); the test now
    uses the library R class. (2) The failsafe test first assumed
    startup() hangs in Robolectric — it does NOT on this VM (the panel
    fetch fails fast), so it took the normal path to LOGIN before the
    4 s check; fixed with the `testHoldStartupDone` seam (same pattern
    as the existing `screenshotSessionLocked` seam). The
    `setTestStartupDone` KDoc was corrected the same way.
  - A probe test (created, run, deleted) showed the launch theme's
    FRAMEWORK `android:windowActionBar` resolving TRUE in Robolectric
    while the AppCompat attr resolved false — that is what led to the
    `android:`-prefixed items below. Root cause of that: on API 31+
    the library redefines `Theme.SplashScreen` (values-v31) with parent
    `Base.Theme.SplashScreen.DayNight`, so `Theme.SplashScreen.Common`
    (the style that sets `android:windowActionBar=false`) is NOT in
    the chain there; the chain ends at
    `android:Theme.DeviceDefault.DayNight`, which HAS an ActionBar.
    The coordinator's earlier "parent chain is NoActionBar all the
    way" holds only for the base values, not the v31 overlay — the
    root cause (post-splash swap to the DarkActionBar app theme)
    stands, but the launch theme needed the explicit framework items
    too. The probe also confirmed `postSplashScreenTheme` resolving
    to `AppTheme.NoActionBar` in Robolectric.
- aapt2 check on the BUILT debug APK
  (`app/build/outputs/apk/debug/app-universal-debug.apk`, built with
  `assembleDebug`, BUILD SUCCESSFUL):
  - Merged manifest (`aapt2 dump xmltree ... AndroidManifest.xml`):
    application theme `@0x7f100005`, MainActivity theme `@0x7f100007`.
  - Resources (`aapt2 dump resources`):
    `0x7f100005 = style/AppTheme` — parent
    `Theme.AppCompat.Light.NoActionBar`, `windowActionBar=false`,
    `windowNoTitle=true`;
    `0x7f100006 = style/AppTheme.NoActionBar` — parent
    `Theme.AppCompat.DayNight.NoActionBar`, `windowActionBar=false`,
    `windowNoTitle=true`;
    `0x7f100007 = style/AppTheme.NoActionBarLaunch` — parent
    `Theme.SplashScreen`,
    `postSplashScreenTheme=@style/AppTheme.NoActionBar`,
    `windowActionBar=false`, `windowNoTitle=true`,
    `android:windowActionBar (0x010102cd)=false`,
    `android:windowNoTitle (0x01010056)=true`,
    `windowSplashScreenBackground=#ff2dbe8c` (== the branded
    splash gradient top, so the handoff has no flash).
    Framework IDs cross-checked against `android.R$attr` in the
    android-35 `android.jar`.
  - This is the real proof for Bug 1: no theme in the chain can yield
    an ActionBar, and the post-splash theme is pinned to NoActionBar.
- NOT verified (needs the user's phone / a real device): that the bar
  is actually gone on his phone, and that the branded splash is
  actually visible for ~1.5 s on cold start with the seamless handoff.
  No build was delivered (per the task); the next build carries this.

## Environment notes (for the coordinator)

- `./gradlew` in this worktree currently re-downloads the Gradle
  distribution instead of using the cached one: the wrapper computes a
  different dist-dir hash (`2qik7nd48slq1ooc2496ixf4i`) than the cached
  complete `gradle-8.11.1-all` (`04e2ef...`, which IS the SHA-256 of the
  distribution URL — the correct dir), and the download fails TLS
  (`PKIX path validation failed ... signature check failed`,
  services.gradle.org via the egress proxy). Workaround used: run the
  cached binary directly
  (`~/.gradle/wrapper/dists/gradle-8.11.1-all/04e2ef.../gradle-8.11.1/bin/gradle`),
  same Gradle 8.11.1 the wrapper would have used.
- The shared `~/.gradle` cache lock is held by the sibling fix agents'
  test runs (their daemons keep the journal-1 lock for their whole
  lifetime, so two agents cannot build on the shared home at all).
  This agent waited for the first gap, then switched to a private
  home `~/.gradle-fixbar` (copied `caches/modules-2` + `caches/jars-9`
  + `caches/8.11.1/transforms`, ~1.4 GB, plus the shared
  `gradle.properties` for the proxy + JDK 21 toolchain) and ran the
  cached Gradle 8.11.1 binary directly from there. The private home
  is still on disk; delete it if the coordinator wants the space back.
  The offline `assembleDebug` additionally missed
  `listenablefuture-1.0.jar` (not in the copied cache), so the APK
  build ran online (proxy) to fetch just that.
- The worktree was missing the gitignored build inputs
  (`android/capacitor-cordova-android-plugins/`, `node_modules/`) that
  the main checkout has; they were COPIED (not symlinked, so Gradle's
  build outputs stay in this worktree) from the main checkout without
  modifying it. Both are gitignored and uncommitted.
- `android/app/libs/` is untracked in the worktree (pre-existing, not
  mine — left alone).
