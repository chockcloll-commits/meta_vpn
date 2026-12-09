# Bug 3 — Servers screen loads extremely slowly — fix log

Branch: `fix/servers-load` (worktree `/home/hatch/workspace/meta-vpn-app-wt-servers`, base `8b07047`)
Date: 2026-12-09 (Tehran, ~22:49–~24:00). Agent: Bug-3 (servers load) fix agent.
Coordinator consolidates into REMAINING.md / bugs.md at merge — do not edit those here.

## Symptom

- On Arshia's phone (POCO X3 NFC, 4.5G) the Servers screen sits on a bare
  spinner with an empty list for a very long time («چرا اینقدر کنده و ضعیف
  یکساعت طول میکشه»). Screenshot 22:42 Tehran:
  `~/workspace/user/files/Screenshot_2026-12-09-22-42-00-730_com.meta.vpn_3_cc0l.jpg`
  (confirmed: bare red spinner, empty list, 4.5G, 86% battery).
- Home also shows «سروری در دسترس نیست / هنوز سروری از سمت متا اضافه نشده است»
  (`~/workspace/user/files/1000001759_1_mazf.jpg`) — the servers state is
  empty at startup too, so this is not just the Servers screen.

## Measurements

- From this VM (2026-12-09, 3 runs each): `GET /meta-api/servers` without
  auth → 401, TTFB 0.95–1.08 s; `/meta-health` → 200, TTFB 0.94 s;
  `/meta-api/api/v2/splash` → 200, TTFB 0.94 s. Every endpoint costs the
  same ~0.95 s — that is path latency (egress proxy + TLS + Arvan), not
  panel slowness.
- Panel-side (read-only SSH to 179.237.77.253, Meta only): the
  authenticated `/servers` handler (`worker/src/routes/mobile.ts:527`) does
  token validation (one SQLite lookup) + `getUnifiedCategories(db, seed,
  false)` (`worker/src/upstream.ts:779`). That function is pure SQLite
  reads + JSON parsing of a 60 KB blob — timed directly with bun:
  **4–14 ms per call** (3 runs, `includeAll=false`, the exact path the app
  uses). No network, no upstream sync on the request path. Localhost
  `/api/servers` without auth → 401 in 0.8 ms.
- **Panel verdict: fine. No panel perf bug. Fix is app-side only.**

## Root cause (app-side, with evidence)

No single infinite hang exists in code (OkHttp's 10 s defaults bound each
call), but the load path made a ~1 s endpoint behave like "stuck forever":

1. **No explicit timeouts** (`data/api/MetaApiClient.kt`): OkHttp defaults
   only (10 s connect/read/write), and `MetaRepository.call()` retries once
   on IOException → up to ~20 s per endpoint before failing.
2. **Strictly sequential load** (`ui/servers/ServersViewModel.kt`, old
   `load()`): `fetchSplash()` → `fetchServers()` → `fetchAds()` →
   `prefs.lastServerId.first()`, each up to ~20 s worst case → **up to
   ~60 s of bare spinner** before `isLoading=false`, on every first open
   of the Servers tab. On a marginal 4.5G path each attempt can burn its
   full timeout on TLS/DNS stalls, so the spinner reads as "forever".
3. **Fresh fetch every first open, no cache, no sharing**: `ServersViewModel`
   is created per Servers back-stack entry and fetched the whole chain
   again; `HomeViewModel` fetched independently at startup (`fetchSplash`
   then `fetchServers`, also serial). Neither kept anything: on failure
   Home showed «سروری در دسترس نیست» and Servers showed the error state
   only after the whole chain failed — until then, bare spinner.
4. **No token-refresh loop** (checked): 401 fails fast as `ApiException`
   — not a cause. `AppViewModel` startup (validate + splash + settings,
   concurrent) gates the first Home render, but that file belongs to
   another agent; see "Still open" below.

## Fix

- `data/api/MetaApiClient.kt`: explicit timeouts — connect/read/write
  **15 s** each (documented why).
- `data/PreferencesStore.kt`: `meta-vpn-cached-servers` (raw GET /servers
  JSON) + `meta-vpn-cached-servers-at` (epoch ms). Real panel data only,
  never fabricated.
- `data/MetaRepository.kt`:
  - `cachedServers(): Flow<ServerList?>` — last-known-good list, re-mapped
    exactly like a fresh fetch; null/corrupt → null.
  - `refreshServers()` — network refresh, **bounded by
    `withTimeout(SERVERS_FETCH_TIMEOUT_MS = 30 s)`** (15 s × one retry);
    a timeout surfaces as `ApiException("network")`. Persists the raw
    response as the new cache on success.
  - `fetchServers()` kept as an alias (ProfileViewModel still calls it).
  - `fetchSplash()` memoized in-memory, 60 s TTL (same as AppViewModel +
    web client) — startup's splash fetch warms it, so Servers/Home loads
    are cache hits instead of a second round-trip.
  - `withSuggestedServer(list, splashId)` (pure): re-points the
    suggestion at the splash id only when it names a real leaf.
  - Test seam: `MetaRepository(api, prefs, service = api.service)` — unit
    tests inject a fake `MetaApiService`; production always uses the default.
- `ui/servers/ServersViewModel.kt` — cache-first load:
  - Cached list renders **instantly** (no network, no spinner) with
    `isRefreshing=true`; only with NO cache does the full spinner show,
    bounded by the 30 s fetch cap.
  - Refresh fetches servers + splash + ads **in parallel**; the fresh list
    applies the moment the servers fetch lands; splash/ads only refine it
    afterwards (5 s bound each, best effort — the /servers flag /
    first-real fallback already picked a suggestion).
  - Failed refresh keeps the cached list + honest toast; only a failure
    with no cache shows the error state with retry. A new load cancels the
    in-flight one (`loadJob`); `CancellationException` is rethrown, never
    swallowed.
  - `ServerConnectDelegate` (fun interface) replaces the concrete
    `HomeViewModel` dependency — the ONE connect path, now unit-testable.
- `ui/home/HomeViewModel.kt` — same cache-first pattern for the
  suggested-server card (`loadServers()` shows the cache, refreshes in
  the background, never blocks the caller); `maybeAutoConnect()` now only
  consumes its once-per-launch attempt once a list actually exists, so
  the post-refresh retry still gets its chance. Implements
  `ServerConnectDelegate`.
- `ui/servers/ServersScreen.kt`: thin `LinearProgressIndicator` under the
  header while `isRefreshing` — the pull-to-refresh indicator alone only
  shows during a pull gesture, not during the automatic refresh on open.

No support handle / bank card / Telegram bot / direct top-up touched or
re-added. No APIs added to the repo. No invented credentials.

## Verification (local)

- New `app/src/test/.../ServersLoadTest.kt` (Robolectric + fake
  `MetaApiService`, 6 tests) — **6/6 pass**:
  1. cached list shown instantly while the refresh hangs (spinner off,
     refresh indicator on, 3 leaves);
  2. no cache + failing refresh → error state, retry recovers;
  3. failed refresh keeps cached data + honest network toast;
  4. hanging fetch is bounded — spinner clears at the 30 s cap
     (still loading at 29 s, error state at 31 s);
  5. refresh persists the cache; splash memoized (1 network call / 2 fetches);
  6. `withSuggestedServer` re-points the suggestion / ignores unknown ids.
- New screenshot test `servers_cached_refreshing_360` in
  `AllScreensScreenshotTest.kt` (cached list + refreshing bar, 360dp
  qualifier — see the harness note below).
- Full `./gradlew testDebugUnitTest` (final code): **BUILD SUCCESSFUL,
  212 test cases, 0 failures/errors** (final run 2026-12-09 ~20:52 UTC,
  `GRADLE_USER_HOME=/home/hatch/.gradle-servers-load`, `--offline
  --no-daemon --max-workers=1`). The `cacheShownInstantlyWhileRefreshHangs`
  test was de-flaked during verification (its 100 ms virtual-time
  assertion raced real DataStore IO under load; now polls in small
  virtual steps with real sleeps, still bounded to 4 s virtual time —
  far inside the 120 s hanging refresh).
- Note for the merge: the worktree needed two generated files copied in
  from the main checkout to build (`android/capacitor-cordova-android-plugins/`,
  `node_modules/@capacitor/{android,push-notifications}` — read-only copies,
  main checkout untouched). CI does not run on `fix/*` branches.

## Test-environment notes (for the coordinator, not the user)

- The `gradlew` wrapper cannot download its distribution here (TLS through
  the egress proxy fails cert validation); use the local install
  `/home/hatch/gradle-8.11.1/bin/gradle` with
  `ANDROID_HOME=/home/hatch/android-sdk`, `JAVA_HOME=/home/hatch/jdk-17.0.16+8`.
- Three sibling fix agents share `/home/hatch/.gradle` and hold its
  journal/artifact locks during their builds — this agent ran with a
  private home `GRADLE_USER_HOME=/home/hatch/.gradle-servers-load`
  (copied `caches/modules-2`, 460 MB) + `--no-daemon --max-workers=1`
  and lowered heaps (`-Xmx1024m`, Kotlin daemon `-Xmx768m`) after an
  OOM kill of the single-use daemon under concurrent load.
- Test lesson (kept in the tests' comments): `advanceUntilIdle()` does
  NOT wait for real DataStore IO — tests warm the DataStore reads inside
  the runTest scope and use a `waitUntil` helper (advance + real 50 ms
  sleeps); event collection uses a test-body `launch` + explicit cancel,
  not `backgroundScope` (its coroutines were not driven before the toast
  fired, and a SharedFlow without replay drops the event).

## Still open / needs a decision

- **Real-device proof pending**: cached-first render + bounded refresh
  must be confirmed on Arshia's phone on 4.5G (one build, with the other
  fixes). The first-ever launch (empty cache) still shows a spinner
  bounded at ~30 s worst case — acceptable, but only a real slow-network
  run proves the feel.
- **Startup prefetch (for the coordinator merge, AppViewModel owner)**:
  the servers fetch still starts only after `AppViewModel` startup
  completes (validate + splash + settings). A repository-level prefetch
  was NOT added because the trigger lives in AppViewModel (another
  agent's file). With the cache, second and later launches are instant
  anyway; a startup prefetch would only help the very first launch.
- The `servers-cached-refreshing-360.png` lands in the goal
  screenshots dir when the suite runs; the coordinator's visual gate
  should eyeball it (bar visible over the populated list, no spinner).
- **Screenshot-harness quirk (not a product bug, verified)**: in the
  Robolectric capture, the Servers screen's list area renders blank
  whenever `isRefreshing=true` (the green progress bar DOES render
  under the header — visible in `servers-cached-refreshing-360.png`).
  Tried: 360dp qualifier, `waitIdle=false`, 3 s settle, default
  capture — all blank (380 distinct colors, background only). The
  pre-existing `servers-light.png` / `servers-dark.png` (populated
  state, NOT refreshing) are blank in the same way, while
  `servers-360.png` (same state, 360dp qualifier) renders the full
  list — so the harness already had this quirk for this screen.
  `PullToRefreshBox` (M3 1.3.0) always composes its content; the
  blank capture is the infinite progress animations starving the
  Robolectric frame draw, not hidden content. The populated list is
  proven by `servers-360.png` and by the unit tests asserting leaves
  + `isRefreshing=true` together. On a real device the standard M3
  pull-to-refresh shows the list during refresh — the coordinator's
  device gate should confirm it visually.
