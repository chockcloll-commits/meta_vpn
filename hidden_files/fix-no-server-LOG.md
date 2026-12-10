# Fix log — Bug 3: false "no server" empty state on Home (fresh install)

Branch: `fix/no-server-state` (worktree `~/workspace/meta-vpn-app-wt-noserver`)
Date: 2026-12-10 ~02:15–06:05 Tehran
Status: FIXED and verified locally — unit tests 6/6 green twice in a row,
screenshot tests 12/12 + 6/6 green, all 12 `noserver-*.png` visually
distinct and checked (failed = CloudOff + «تلاش دوباره», empty = true
empty text only). Awaiting CI (authoritative gate) + real-device proof.

## Symptom (Arshia's phone, build 85c0d5d)

- 02:10 screenshot: Home card already shows «سروری در دسترس نیست / هنوز سروری از سمت متا اضافه نشده است» — no spinner, no error, no retry.
- 02:11 screenshot: tapping connect toasts «سروری برای اتصال در دسترس نیست».
- His words: «سرور هم انتخاب میکنم» (he selects a server — on the Servers tab) then «اینجا میاد میگه سرور نیس» (Home still says no server).
- The panel HAS ~81 live servers (suggested leaf 599 «آلمان · laada-ipfind»); the Servers tab loads them fine.

## Root cause (verified, not a guess)

Two compounding defects, both in `HomeViewModel` / `HomeScreen`:

1. **The list was loaded exactly once, before login, and never retried.**
   `MetaNavHost` creates ONE NavHost-scoped `HomeViewModel` at app launch
   (`MainActivity.setContent` → `MetaNavHost`, unconditional), so its
   `init { … loadServers() … }` runs BEFORE login on a fresh install —
   with `apiClient.token == null`. The panel 401s a token-less
   `GET /servers` (verified live 2026-12-10 ~02:30 Tehran:
   `GET https://meta.socialito.shop/meta-api/servers` → 401
   `{"status":401,"message":"توکن ارسال نشده است","code":"auth_required"}`).
   `loadServers()` was only ever called from `init`; there was no public
   refresh/retry and nothing re-triggered on login. The AppViewModel
   startup prefetch (248a8cb) only runs for a *restored* session, and
   `onLogin()` never prefetched — so on a fresh install nothing ever
   warmed the cache either.
2. **The UI conflated failure with truly-empty.**
   On that 401, `loadServers()` set `serversLoading = false` and left
   `selectedServer == null`, so `HomeScreen` rendered the empty-state
   text. The failure toast («به سرور متصل نشد…») lived 2.2 s and was
   gone long before his 02:10 screenshot. `connectToSelected()` then
   answered every tap with the false «سروری برای اتصال در دسترس نیست»
   toast — and a Servers-row tap hit the same wall: `selectServer(id)`
   early-returns when `leaves` is empty, so even a server he had just
   picked on the Servers tab could not connect from Home.

Evidence: `HomeViewModel.kt` (init → `loadServers()` only; no
retry/refresh entry point), `MetaNavHost.kt:197` (single instance),
`MainActivity.kt:141` (NavHost composed unconditionally at launch),
live 401 above. The Servers screen was unaffected because its
ViewModel is created only when the tab opens (after login, token set).

## Fix

`android/app/src/main/java/com/meta/vpn/ui/home/HomeViewModel.kt`
- `HomeUiState` gains `serversLoadError: Boolean = false`. States are
  now distinct: loading (spinner) → loaded (selection) → **failed**
  (error state, `serversLoadError = true`) → **empty only when the
  panel truly returns zero servers** (`serversLoadError = false`,
  `selectedServer = null`).
- `ensureServersLoaded()` (public): no-op once a list (or a load)
  exists, otherwise starts a load. `retryServers()` (public): cancels
  any in-flight load and starts fresh. `loadServers()` is now a
  job-guarded launcher (`serversJob`), not a one-shot suspend fun.
- Failure with no list at all → error state, **no toast** (the card
  carries the message — same pattern as the Servers screen). Failure
  with a cache keeps the cached list + the network toast (unchanged).
- Connect taps with no list refresh first and connect when it lands:
  power tap sets `pendingPowerConnect`; a Servers-row tap sets
  `pendingConnectServerId` + callback (extracted shared path
  `connectToLeaf()`). The load's settlement drains the pending tap
  (`drainPendingConnect()`), or answers it honestly on failure
  (`failPendingConnect(MSG_NETWORK)` for a failed fetch,
  `failPendingConnect(MSG_NO_SERVER)` for a truly-empty panel).
  Taps now toast «در حال دریافت لیست سرورها…» while the refresh runs.
- Message constants: `MSG_NO_SERVER`, `MSG_NETWORK`,
  `MSG_LOADING_SERVERS` (were inline literals).
- Test seam: primary constructor takes
  `(repository, bridge, prefs, apiClient)`; the container constructor
  is secondary (factory call sites unchanged).
- `serversLoadInFlight` flag: flipped in the load job's `finally`,
  BEFORE the tail (pending-connect drain + auto-connect), so
  `ensureServersLoaded()` called during the tail starts a fresh load
  instead of skipping on a finished fetch (found by unit test 3).
- Screenshot-freeze guards in `loadServers()`: the cache-hit
  `_ui.update` and the no-cache `serversLoading = true` update were
  the only two updates NOT guarded by `screenshotFrozen` — an init
  load that started before `setScreenshotState` ran (Main.immediate
  executes inline on the Robolectric main thread) resumed after its
  DataStore read and overwrote the installed failed/empty state with
  the loading spinner. Both are now guarded; the failed/empty
  captures render their own cards (proven by distinct PNG md5s).

`android/app/src/main/java/com/meta/vpn/ui/home/HomeScreen.kt`
- `LaunchedEffect(viewModel) { viewModel.ensureServersLoaded() }` —
  every entry to Home re-ensures a list is loaded. This is the
  post-login fix: the first Home composition after login retries the
  pre-login 401 with the token set.
- `SelectedServerSection` gains `serversLoadError` + `onRetryServers`:
  failed fetch renders an error card (CloudOff icon, «به سرور متصل
  نشد؛ اینترنت را بررسی کنید», «تلاش دوباره» button → `retryServers()`).
  The empty text now renders only in the truly-empty state.

Tests
- `android/app/src/test/java/com/meta/vpn/HomeNoServerTest.kt`
  (6 unit tests, fake panel service, real DataStore under Robolectric):
  pre-login 401 → error state (not empty) + retry recovers;
  loading → loaded; failed → `ensureServersLoaded()` recovers;
  loaded-empty → the ONLY empty state; power tap with no list →
  refresh → connect attempt when it lands (proved by
  `connectCalls >= 2`: ping probe + real connect from the drain;
  the bridge outcome under Robolectric is deliberately NOT asserted)
  with no false «no server» toast; Servers-row tap with no list →
  same, via the deferred callback.
  - Test-harness fixes (the class itself was flaky — see
    Verification): DataStore setup runs on `Dispatchers.IO`
    (`setupCache`), never `runBlocking` on the test thread; every VM
    created is cancelled (`viewModelScope.cancel()` + `bridge.close()`)
    in `runLoadTest`'s finally, before `resetMain()` — uncleared VMs
    left infinite `collectBridgeStatus` jobs on the test Main
    dispatcher, which made `resetMain()` throw «Dispatchers.Main is
    used concurrently with setting it» and wedged test 3 for the full
    60 s runTest timeout.
- `android/app/src/test/java/com/meta/vpn/HomeNoServerScreenshotTest.kt`
  (12 captures): loading / failed / empty × light / dark × 360dp /
  393dp, `noserver-*.png`, via `setScreenshotState`.
- `LoginHomeScreenshotTest`: the `home_*_disconnected` shots now
  capture the honest error state (panel unreachable in Robolectric);
  comments updated to say so.

## Verification (final, local — 2026-12-10 ~05:20–06:05 Tehran)

- Live panel (read-only): unauthenticated `GET /servers` → 401
  `auth_required` in ~2.6 s (route alive, auth required) — confirms
  the pre-login fetch could never have succeeded. No credentials used,
  no login attempted, Alpha untouched, no destructive commands.
- Main source compiles: `:app:compileDebugKotlin` BUILD SUCCESSFUL
  (first compile 9m 45s; only pre-existing deprecation warnings).
- `HomeNoServerTest`: **6/6 pass, twice in a row** (runs 12, 13:
  BUILD SUCCESSFUL in 1m 29s / 49s; test 3 in 0.228 s). History: test 3
  was flaky — 60 s `UncompletedCoroutinesError` in 3 of 5 runs, passed
  alone in 1m 5s, then `resetMain()` threw «Dispatchers.Main is used
  concurrently with setting it» once the order changed. Root cause was
  the test harness, not the fix: ViewModels were never cleared, so
  their infinite `collectBridgeStatus` jobs kept the test Main
  dispatcher busy. Fixed by cancelling each VM's scope + closing its
  bridge in `runLoadTest`'s finally; an earlier `runBlocking`-based
  setup restructure was reverted (it hung the worker instead).
- Screenshot tests: `HomeNoServerScreenshotTest` **12/12**,
  `LoginHomeScreenshotTest` **6/6** (BUILD SUCCESSFUL in 2m 58s).
  All 12 `noserver-*.png` have distinct md5s (loading / failed /
  empty × light / dark × 360 / 393). Visually checked light-360:
  failed = CloudOff icon + «به سرور متصل نشد؛ اینترنت را بررسی
  کنید» + green «تلاش دوباره» button; empty = «سروری در دسترس
  نیست / هنوز سروری از سمت متا اضافه نشده است» only; loading =
  spinner. First screenshot run caught a real bug: all three states
  rendered identically (the unguarded load-job updates above) — fixed
  and re-verified. PNGs:
  `~/workspace/goals/meta-vpn-android-app/hidden_files/compose-ui/screenshots/noserver-{loading,failed,empty}-{light,dark}-{360,393}.png`.
- Local Gradle env (for future runs in this worktree): the worktree
  was missing git-ignored dirs — restored by copying from the main
  checkout: `android/capacitor-cordova-android-plugins/`,
  `node_modules/@capacitor/`, `android/app/libs/xray.aar` +
  `xray-sources.jar` (do NOT commit `android/app/libs/` — it is
  untracked, not ignored). Env:
  `JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true -Duser.home=/home/hatch"`,
  `GRADLE_USER_HOME=/home/hatch/.gradle-noserver`,
  `JAVA_HOME=/home/hatch/jdk-17.0.16+8`,
  `ANDROID_HOME=/home/hatch/android-sdk`,
  `-Porg.gradle.java.installations.paths=/home/hatch/jdk-21.0.13.1+2`
  (JDK 21 toolchain; `/home/hatch/jdk21` is an empty dir). Use
  `--no-daemon --max-workers=1`, online (NOT `--offline` — the fresh
  Gradle home has an empty cache), detached with output to a log file.
- CI is the authoritative gate; this log records local results only.

## Still unverified

- CI run on this branch (authoritative gate).
- Real-device proof: on Arshia's phone the card must show the list
  after login and connect must work on first tap. The drain covers
  the race, but only a device run proves the end-to-end path.
- The `home-light` / `home-dark` screenshots in
  `LoginHomeScreenshotTest` now show the error card — intended, but
  the coordinator's visual gate should confirm they look right.
