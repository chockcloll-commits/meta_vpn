# Fix log — Bug 1: bottom nav sunk under the system navigation bar

Branch: `fix/nav-inset` (from `origin/compose/ui` @ 85c0d5d)
Date: 2026-12-10 ~03:30 Tehran
Scope: ONE bug only. No build delivered, Arshia not messaged.

## Symptom

Arshia's screenshot `Screenshot_2026-12-10-02-10-20-715_com.meta.vpn_0_pzen.jpg`
(Home, dark mode, POCO X3 NFC, 02:10 Tehran): the floating bottom-nav card
sits at the very bottom of the screen and its lower half is clipped/drawn
under the Android system navigation bar — the square/circle/triangle buttons
overlap it. His words: «این نوار پایین ناوبری چرا رفته پایین».
In the old WebView build and the design it floats ABOVE the system bar with
clear clearance.

## Root cause (verified in code, not assumed)

- `MainActivity` calls `enableEdgeToEdge()`, so the window extends behind
  the system bars.
- `MetaNavHost.kt`: Scaffold `bottomBar = { FloatingBottomNav(...) }`;
  `FloatingBottomNav` was a Box with only
  `.padding(horizontal = 20.dp).padding(bottom = 12.dp)` — NO
  navigationBars inset handling.
- Material3 Scaffold (v1.3.0, verified against the AAR in the Gradle
  cache) does not inset the bottomBar slot: the bar is laid out flush at
  the window bottom. Its `contentWindowInsets` (full `systemBars`) feeds
  only the content `innerPadding` — and only the bar's own height there
  when a bottomBar exists, so the content gains no second bottom gap.
  The 12dp margin alone therefore left the card under the nav bar on a
  real device.
- The previous visual gate missed it because Robolectric screenshots have
  no system navigation bar (zero insets by default).

## Fix

`android/app/src/main/java/com/meta/vpn/ui/MetaNavHost.kt`
(`FloatingBottomNav`, the single bottom bar shared by home/servers/settings/profile):

```kotlin
.windowInsetsPadding(
    WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
)
.padding(horizontal = 20.dp)
.padding(bottom = 12.dp)
```

The card now sits at (navigationBars inset + designed 12dp) above the
window bottom. Bottom-only: the horizontal 20dp margins are the design,
not an inset. Card look unchanged: 64dp tall, max 448dp wide, 16dp radius.

Test-only affordances (same pattern as the colour picker's existing testTags):
- `testTag("bottomNavCard")` on the nav Surface.
- `testTag("homeContent")` on `HomeScreen`'s root Box (lets the test measure
  the content area's bottom edge, i.e. prove no double inset).

Nothing re-added that Arshia removed (no support handle, no bank card, no
Telegram bot, no direct top-up). No API/credential touched.

## Verification

### New tests

`android/app/src/test/java/com/meta/vpn/BottomNavInsetsTest.kt` (3 tests)
— geometry assertions, because screenshots cannot see a system bar:
- `navBarInset_liftsCardAboveSystemBar`: a real 48dp navigationBars inset
  is dispatched to the decor view (`ViewCompat.dispatchApplyWindowInsets`,
  the way the platform delivers it). Asserts the card bottom is exactly
  (48dp + 12dp) above the window bottom, the card is still 64dp tall, the
  Home content ends exactly at the bar's top (bar height 64+12+48 — no
  second bottom gap from Scaffold's innerPadding), and the same card
  geometry on SERVERS, SETTINGS and PROFILE with the inset applied.
- `zeroInset_behaviourUnchanged`: zero inset → card 12dp above the window
  bottom, 64dp tall, content ending at the bar's top (pre-fix behaviour).
- `dispatchMechanism_movesInsetPaddedBox`: sanity that the dispatched inset
  really reaches the composition (a plain inset-padded box shrinks by it)
  — so the two tests above cannot pass vacuously.

`android/app/src/test/java/com/meta/vpn/BottomNavScreenshotTest.kt`
(4 tests, 16 PNGs): the real NavHost through HOME → SERVERS → SETTINGS →
PROFILE at 360px + 393px, light + dark, filenames `nav-<tab>-<width>-<theme>.png`.
Eyeballed: card look unchanged (64dp, rounded, 4 labelled tabs, active tab
in accent), 12dp clearance at the bottom in light + dark. Servers tab shows
the loading spinner (the real ViewModel's panel fetch hangs in Robolectric;
the populated-servers render is covered by the existing
servers-light/dark shots) — the shots gate the nav position, not server data.

### Harness finding (worth knowing for future inset tests)

The first run of `navBarInset_liftsCardAboveSystemBar` FAILED with
`expected ~783.0 px, was 831.0 px`: the card had stayed at root−12dp while
the root itself had shrunk by 48px. Cause: the plain Robolectric
`ComponentActivity` is NOT edge-to-edge, so the decor's content parent
(FitWindowsFrameLayout) CONSUMED the dispatched insets as padding — the
content view shrank and the Compose `WindowInsets` holder saw zeros. The
test was measuring platform padding, not the fix. The harness now puts the
test activity edge-to-edge first
(`WindowCompat.setDecorFitsSystemWindows(window, false)` — what
MainActivity's `enableEdgeToEdge()` does), after which the insets flow
through unconsumed and the assertions measure the Compose behaviour.
The tests also never call `waitForIdle`: the splash route's 5 s failsafe
delay would advance the test clock past the failsafe and auto-navigate
away; all settling is explicit frame/clock advances, total < 5 s per test.

### Local Gradle results (worktree)

Env: `JAVA_HOME=/home/hatch/jdk-17.0.16+8` (Gradle itself),
`-Porg.gradle.java.installations.paths=/home/hatch/jdk-21.0.13.1+2`
(unit-test toolchain), `ANDROID_HOME=/home/hatch/android-sdk`,
`GRADLE_USER_HOME=/home/hatch/.gradle-nav`, `--no-daemon`.

Worktree setup needed before Gradle would configure (all untracked,
gitignored build support copied from the main checkout, which the worktree
lacked — the main checkout itself was NOT modified):
- `android/capacitor-cordova-android-plugins/` (generated Capacitor dir)
- `node_modules/@capacitor/{android,push-notifications}` (referenced by
  `capacitor.settings.gradle`)
- `android/app/libs/xray.aar` + `xray-sources.jar` (25 MB tunnel binary)
- One transient failure: a Gradle daemon disappeared mid-compile
  (no OOM signature in the logs); re-ran with `--no-daemon` and it
  completed. (Also: an earlier `./gradlew --stop` stopped the daemons in
  the shared `.gradle-nav` home — they restart on next build.)

Results:
- `BottomNavInsetsTest`: 3/3 passed (BUILD SUCCESSFUL, 9m19s).
- `BottomNavScreenshotTest`: 4/4 passed (BUILD SUCCESSFUL, 2m45s).
- `AllScreensScreenshotTest` (full screenshot suite): 55/55 passed,
  0 failures, 0 errors (BUILD SUCCESSFUL, 13m20s).
- The full `testDebugUnitTest` suite (all unit tests, not just
  screenshots) was NOT run locally — CI is the authoritative gate.

### Screenshots (shared dir)

`~/workspace/goals/meta-vpn-android-app/hidden_files/compose-ui/screenshots/nav-*.png`
(16 files, 2026-12-09 23:44 UTC):
`nav-home-360-light/dark`, `nav-home-393-light/dark`,
`nav-servers-360-light/dark`, `nav-servers-393-light/dark`,
`nav-settings-360-light/dark`, `nav-settings-393-light/dark`,
`nav-profile-360-light/dark`, `nav-profile-393-light/dark`.

## Still unverified

- Real-device proof: the card floating above the system bar on Arshia's
  phone (only the next build + his check can prove this; Robolectric has
  no system bar, which is why the geometry test exists).
- CI run on this branch (authoritative gate) — not yet run.
- Full `testDebugUnitTest` suite locally — not run (targeted + screenshot
  suites only).
