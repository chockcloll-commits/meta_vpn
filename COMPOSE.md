# Meta VPN — Jetpack Compose scaffold (branch `compose/ui`)

Native Jetpack Compose rebuild of the Meta VPN Android app. The old
Capacitor/WebView UI (`www/`, `MainActivity.java`) is kept in the repo
for reference only — the Compose app uses **no WebView and no
Capacitor bridge**. The tunnel (`MetaVpnService`, `ConfigTranslator`,
`xray-mobile/`) is untouched and reached through the new Kotlin
`TunnelBridge`.

> Status: **scaffold** (2026-12-09). Navigation + theme + data layer +
> tunnel bridge + FCM compile and run; every screen is a placeholder
> composable that its screen builder replaces.

## Decisions (locked in the scaffold)

- **Tunnel bridge: NEW Kotlin bridge** (`tunnel/TunnelBridge.kt`), not
  the Capacitor plugin path. It was cleanly possible without touching
  `MetaVpnService.java`: the service exposes `start / stop /
  setOptions / setSplitBypass / statusJson / currentState` publicly
  plus the `STATUS_ACTION` broadcast, and
  `ConfigTranslator.decryptInfo / proxyEndpoint` (ping) are public
  statics in the same package. `MetaVpnPlugin.java` stays in the repo
  unused — its contract is mirrored 1:1 (same timeouts, same error
  codes: `vpn_permission_denied`, `connect_timeout`,
  `connect_failed`, `ping_failed`, `ping_no_endpoint`).
- **FCM: Firebase Messaging directly** (`push/FcmManager.kt` +
  `MetaFirebaseMessagingService`). The Capacitor PushNotifications
  plugin needs a `BridgeActivity` to receive tokens; the Compose app
  has none. Its `MessagingService` is removed in the manifest
  (`tools:node="remove"`) so exactly one service handles
  `MESSAGING_EVENT`. Token registration is the same as the web UI:
  `POST /api/v2/fcm-token { token, device_info }`, one POST per token.
  Server side is still open (panel `fcm_service_account_json` was
  empty) — inbox polling remains the delivery path until configured.
- **JSON: Gson**, not kotlinx-serialization. Gson is already a
  transitive dep via Capacitor, and the panel sends loosely-typed JSON
  (numbers as strings, booleans as `1`/`0`/`"true"`); the repository
  parses those leniently via `JsonElement` instead of failing the
  whole response on one odd field.
- **Persistence: DataStore Preferences** (`data/PreferencesStore.kt`).
  Keys mirror the web UI's `localStorage` names 1:1
  (`meta-vpn-token`, `meta-vpn-accent`, `meta-vpn-custom-color`,
  `meta-vpn-adblock`, …). **No migration from the old WebView's
  localStorage** — it lives inside the WebView database and the new UI
  has no WebView. Upgrading users sign in once; the session is stored
  natively from then on.
- **Fonts: Vazirmatn variable TTF** in `res/font`
  (`vazirmatn_variable.ttf`, weights 100–900 in one file). Android
  `res/font` cannot use woff2 — the web UI's woff2 files were NOT
  copied. Variable-font weight selection needs API 26+; below that
  the default instance renders. Icons come from
  `material-icons-extended`, not the Material Symbols woff2.

## Dependency versions (pinned for AGP 8.7.2 + JDK 17 runner / JDK 21 toolchain)

| Dep | Version |
|---|---|
| Kotlin (`kotlin-gradle-plugin`, `kotlin-compose-compiler-plugin`) | 2.0.21 |
| Compose BOM | 2024.09.00 |
| Navigation Compose | 2.8.0 |
| lifecycle-viewmodel-compose / lifecycle-runtime-compose | 2.8.7 |
| DataStore Preferences | 1.1.1 |
| Retrofit / converter-gson / logging-interceptor (OkHttp) | 2.11.0 / 2.11.0 / 4.12.0 |
| Firebase BOM → firebase-messaging | 33.7.0 |
| kotlinx-coroutines-android / -play-services | 1.8.1 |
| activity-compose | 1.9.2 (existing variable) |

`compileSdk 35, targetSdk 35, minSdk 23, versionCode 1,
versionName "1.0"` — unchanged. `API_BASE`
`https://meta.socialito.shop/meta-api` — unchanged.

## Package layout (`com.meta.vpn`)

```
MetaApplication.kt            # holds AppContainer (manual DI)
MainActivity.kt               # ComponentActivity; splash, VPN + notification
                              # permission launchers, MetaTheme + MetaNavHost
di/AppContainer.kt            # prefs → apiClient → repository → fcmManager;
                              # tunnelBridge (independent)
data/PreferencesStore.kt      # DataStore; keys mirror localStorage
data/TunnelToggles.kt         # (inside PreferencesStore.kt)
data/MetaRepository.kt        # panel API, domain models (ServerCountry,
                              # ServerLeaf, ServerList), settings sync
data/api/ApiModels.kt         # Gson DTOs (lenient fields)
data/api/MetaApiService.kt    # Retrofit interface (same endpoints as app.js)
data/api/MetaApiClient.kt     # OkHttp + Bearer interceptor (skips public splash)
tunnel/TunnelBridge.kt        # connect/disconnect/getStatus/setOptions/
                              # getInstalledApps/setSplitBypass/ping
push/FcmManager.kt            # token registration + FcmEvent flow
push/MetaFirebaseMessagingService.kt
ui/BaseViewModel.kt           # UiState<T> + loadState()
ui/AppViewModel.kt            # startup/session/theme/splash policy/FCM reactions
ui/MetaNavHost.kt             # NavHost + bottom bar
ui/navigation/Routes.kt       # route names (frozen)
ui/screens/PlaceholderScreens.kt  # one placeholder per route — REPLACE these
ui/theme/Theme.kt             # MetaTheme, accents, Vazirmatn, shapes
```

## Theme API (`ui/theme/Theme.kt`)

```kotlin
MetaTheme(themeMode: ThemeMode, accent: AccentKey, customColor: String) { ... }
metaColorScheme(accent, customHex, dark): ColorScheme
AccentKey // MINT | BLUE | VIOLET | ORANGE | ROSE | TEAL | CUSTOM (storage names mint/blue/…)
ThemeMode // SYSTEM | LIGHT | DARK
Vazirmatn // FontFamily (variable font)
```

- Light/dark mint tokens from `www/index.html`; the 5 presets from
  `www/styles.css` accent blocks; custom colors derive via a direct
  port of `deriveCustomAccent()` in `www/app.js` (vivid HSV base,
  saturation ≥ 0.85, container = the picked hex, surfaces tinted at
  the CSS percentages — full strength, no leftover mint).
- Shapes: cards 12dp, controls 10dp, chips pill. Typography:
  Vazirmatn with +12% line heights for Persian. Layout is always RTL.
- System bars follow the theme (replaces `SystemBarsPlugin`).
- Material3 1.3.0 (BOM 2024.09.0) has NO `primaryFixed` family on
  `ColorScheme` — do NOT pass fixed colors to it (verified against
  the 1.3.0 and 1.3.1 jars; they arrived in a later material3).
  `AccentTokens` still carries the derived fixed values, so a future
  material3 bump can wire them in; until then they are unused data.
- Navigation 2.8.0: `findStartDestination` is a member extension
  function on `NavGraph.Companion` — import it as
  `androidx.navigation.NavGraph.Companion.findStartDestination` and
  call it as `graph.findStartDestination()` (a function, not a
  property; the old `androidx.navigation.findStartDestination`
  import does not exist in 2.8.0).

## Nav routes (`ui/navigation/Routes.kt`)

`splash, tour, login, home, servers, settings, profile, messages,
colorPicker, splitTunnel, forcedUpdate, maintenance`. Bottom nav:
home, servers, messages, profile (badge = `AppViewModel.unreadCount`).

Splash routing after startup: maintenance → tour (first run) →
login → forced update → home. Forced update is enforced AFTER auth
(the login screen must check `AppViewModel.forceUpdateRequired`
after sign-in); maintenance is checked on launch AND after auth.

## Repository API (`data/MetaRepository.kt`)

Suspending, throws `ApiException(code, status, message)` — same
shape as `api.request()` in `app.js`, retried once on network
failure. Methods: `login(username, password, force)`,
`validateSession()` (401 clears the token), `logout()`,
`fetchServers(suggestedIdFromSplash)` → `ServerList` (countries +
flattened leaves, placeholders hidden, suggested = splash id >
`/servers` flag > first real), `fetchMessages()`,
`connect(serverId)` → encrypted `info` blob (hand straight to the
tunnel — never decrypt in Kotlin), `redeem(code)`,
`fetchSettings()` / `pushSettings(patch)` /
`pushSettingsBestEffort(patch)` (failed POST stays pending, retried
next launch before the GET — server wins), `fetchNotifications()` →
`NotificationsResult`, `markNotificationRead(id)`,
`fetchAds()`, `postFcmToken(token)`, `changePassword(current, new)`,
`fetchSplash()` → `SplashSetting`. `versionCodeOf(raw)` parses the
leading integer from `"1"` / `"1.0.0"`.

## TunnelBridge API (`tunnel/TunnelBridge.kt`)

```kotlin
val status: StateFlow<VpnStatus> // state, uplink/downlink totals+rates, error, remainingGb
suspend fun connect(params: ConnectParams) // throws TunnelException(code, message)
suspend fun disconnect()
fun getStatus(): VpnStatus
fun setOptions(adblock, directIr, killSwitch)
suspend fun getInstalledApps(): List<InstalledApp>
fun setSplitBypass(packages): SplitBypassResult(applied, reconnecting)
suspend fun ping(config: String): PingResult(ms, host, port)
```

`MainActivity` wires the VPN-permission launcher into
`bridge.permissionLauncher`; the bridge launches the system consent
UI from `connect()` when `VpnService.prepare()` returns an intent.
`ConnectParams.token` is the JWT (used by the service's usage
reporting). The bridge registers its status `BroadcastReceiver` in
`init` and lives for the process lifetime (owned by `AppContainer`).

## What screen builders must know

- Replace the placeholder in `ui/screens/PlaceholderScreens.kt`
  for your route; keep the route name and the composable name.
- Get the container in a screen via
  `(LocalContext.current.applicationContext as MetaApplication).container`
  — or better, take what you need as parameters from the NavHost.
  ViewModels: extend `BaseViewModel`, expose `StateFlow<UiState<T>>`.
- Home connects via `repository.connect(serverId)` → `info` →
  `tunnelBridge.connect(ConnectParams(config = info, …))` with the
  toggles from `PreferencesStore` and the JWT as `token`.
- The login placeholder has a scaffold-only "ادامه (نمایشی)" button
  that skips auth — **delete it with the real login screen**; it must
  never ship.
- `npx cap sync android` still runs in CI and regenerates the
  `capacitor.*` files — do not hand-edit them. The Capacitor push
  module stays in the build; only its messaging service is removed
  (manifest). Do not re-add a second `MESSAGING_EVENT` service.
- R8 minifies debug AND release; ProGuard rules for the new stack are
  at the end of `android/app/proguard-rules.pro` (Compose/OkHttp/
  Firebase ship consumer rules; the file adds the Retrofit interface
  + Gson DTO field keeps).
