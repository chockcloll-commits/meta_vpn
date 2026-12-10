# Fix: Servers screenshot guard — `ServersViewModel.load()` clobbered frozen test state

Branch: `fix/servers-screenshot-guard` (worktree `meta-vpn-app-wt-srvguard`, base merged head 621c10b)
Date: 2026-12-10 ~04:10 Tehran

## Defect (found by gate agent B, verified against the code)

All 6 servers screenshot tests rendered blank (header only + a ~5×4px
spinner speck; `servers-light`, `servers-empty-light`,
`servers-error-light` byte-identical, md5 `43f54aea…`, ~7 KB each).

Root cause: in `ServersViewModel.load()` the entry guard
`if (screenshotFrozen) return@launch` did NOT cover the
suspend-resume window. The init load starts in `init`, suspends on
`repository.cachedServers().first()`, and resumes during the test
capture's `waitForIdle` AFTER the test installed its frozen state via
`setScreenshotState`. The cache-miss branch
`_state.update { it.copy(isLoading = true, loadError = false) }`
(the `else if (initial)` branch, plus the `else` branch setting
`isRefreshing = true`) then ran UNGUARDED and clobbered the test
state with a bare spinner. The later updates in the same function
already checked `screenshotFrozen`.

Same bug class commit 06a2849 fixed in `HomeViewModel`
(`screenshotFrozen` guards at `loadServers`, ~lines 526–577) — the
equivalent guard was never added to `ServersViewModel`.
Pre-existing at base 85c0d5d, not a round-36 regression.
TEST-HARNESS defect only: production behavior is unaffected (the guard
only changes what happens when the test seam `screenshotFrozen` is set).

## Fix

`android/app/src/main/java/com/meta/vpn/ui/servers/ServersViewModel.kt`,
`load()` — the three post-suspend state updates are now guarded with
`if (!screenshotFrozen)`, same pattern as `HomeViewModel.loadServers()`:

- cached branch: `applyList(cached)` + `isLoading=false,
  isRefreshing=true` + `measurePing` — skipped when frozen (Home
  guards only the copy; here the whole branch is guarded so the
  cached list can't overwrite the installed state either).
- cache-miss `initial` branch: `isLoading = true` — skipped when frozen.
- cache-miss non-initial branch: `isRefreshing = true` — skipped when frozen.

No new states, no UI changes, no API changes, no production-behavior change.

## Second gap (gate B): `servers-cached-refreshing-light.png` had no producing test

Added — trivial, same pattern: new test
`servers_cached_refreshing_light` in `AllScreensScreenshotTest`
(default w411dp qualifiers, `populatedServers().copy(isRefreshing =
true)`, captures `servers-cached-refreshing-light`). The old comment
on `servers_cached_refreshing_360` claiming "the default w411dp
capture renders this screen's LazyColumn blank — pre-existing harness
quirk" was the guard bug, not a separate quirk: w411dp populated
captures render fine after the fix, so the comment was corrected.

## Verification (local, this worktree)

Env: `JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true
-Duser.home=/home/hatch"`, `GRADLE_USER_HOME=/home/hatch/.gradle-srvguard`,
`JAVA_HOME=/home/hatch/jdk-17.0.16+8`, `ANDROID_HOME=/home/hatch/android-sdk`,
`--no-daemon --max-workers=1`, plus
`-Porg.gradle.java.installations.paths=/home/hatch/jdk-21.0.13.1+2`
(unit-test compile needs a Java 21 toolchain; JDK 21 on this machine).

Build-support restored read-only from the main checkout (gitignored,
never committed): `android/app/libs/` (xray.aar, xray-sources.jar),
`android/capacitor-cordova-android-plugins/`,
`node_modules/@capacitor/{android,push-notifications}` (needed by
`capacitor.settings.gradle` — "No variants exist" without it).
Note: `ANDROID_HOME` was NOT in the task's env list; the first run
failed with "SDK location not found" until it was set to
`/home/hatch/android-sdk`.

Results:

- 6 servers screenshot tests — BUILD SUCCESSFUL (7m 13s).
- Full `AllScreensScreenshotTest` (60 tests, incl. the new
  `servers_cached_refreshing_light`) + `HomeNoServerScreenshotTest`
  (12 tests) — BUILD SUCCESSFUL (10m 54s), 0 failures / 0 errors
  (test-result XMLs under
  `android/app/build/test-results/testDebugUnitTest/`).

PNGs eyeballed (shared dir
`~/workspace/goals/meta-vpn-android-app/hidden_files/compose-ui/screenshots/`):

- `servers-light.png` (411×891, 60 KB) — populated list: search,
  region chips, auto-connect card, suggested laada-ipfind + اتصال,
  pinned servers with pings (42ms/87ms), Germany expanded (3 nodes),
  Netherlands collapsed. Correct.
- `servers-dark.png` (411×891, 59 KB) — same list, dark theme. Correct.
- `servers-360.png` (360×780, 55 KB) — populated list at 360dp. Correct.
- `servers-empty-light.png` (411×891, 51 KB) — honest empty state
  («هنوز سروری اضافه نشده است» card + icon), not a spinner. Correct.
- `servers-error-light.png` (411×891, 15 KB) — error card
  («به سرور متصل نشد؛ اینترنت را بررسی کنید» + «تلاش دوباره»). Correct.
- `servers-cached-refreshing-360.png` (360×780, 56 KB) — populated
  list + thin mint progress bar under the header. Correct.
- `servers-cached-refreshing-light.png` (411×891, 61 KB, fresh Dec 10
  04:01, md5 `f9a9b738…` — replaces the stale Dec 9 copy) — populated
  list + thin progress bar under the header. Correct.

All 7 PNGs are distinct files; the three previously byte-identical
blanks are gone.

## Still unverified

- Nothing outstanding for this defect: the guard fix is verified by
  the re-rendered PNGs above. No device/APK check was in scope (no
  build delivered, per the task).
