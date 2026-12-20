'use strict';
/* ============================================================================
   Meta VPN — scaffold app logic
   ----------------------------------------------------------------------------
   LIVE DATA — wired to the Meta panel API (https://meta-api.zaramoklo.workers.dev/meta-api)
   on 2026-12-09: real username+password login (JWT), real server list,
   real «پیام‌های روز» inbox, real invite-code redeem. The server list is
   EMPTY until Meta gets its own upstream accounts — the UI says so honestly
   and never invents servers.
   REAL TUNNEL (2026-12-09): /connect returns the (encrypted) config and the
   native Android VpnService + Xray-core bridge starts it for real
   (the Tunnel object below; native code in
   android/app/src/main/java/com/meta/vpn/). The bridge exists only inside
   the Android app — in the web preview there is no native plugin, so the
   app NEVER shows a fake "connected" state: with a config it says so and
   stays disconnected.
   ========================================================================== */

/* ---------- Meta panel API (live) ---------- */
const API_BASE = 'https://meta-api.zaramoklo.workers.dev/meta-api';

/* Minimal API client. request() throws { code, status, message } on HTTP
   errors ('network' when the server cannot be reached at all — retried
   once, in case the panel backend is briefly restarting). */
const api = {
  token: null,
  deviceId: null,
  getDeviceId() {
    if (this.deviceId) return this.deviceId;
    try {
      let id = localStorage.getItem('meta-vpn-device-id');
      if (!id) {
        id = (window.crypto && window.crypto.randomUUID)
          ? window.crypto.randomUUID()
          : `dev-${Date.now().toString(36)}-${Math.floor(Math.random() * 1e9).toString(36)}`;
        localStorage.setItem('meta-vpn-device-id', id);
      }
      this.deviceId = id;
    } catch (e) {
      this.deviceId = `dev-${Date.now().toString(36)}`;
    }
    return this.deviceId;
  },
  saveToken(token) {
    this.token = token || null;
    try {
      if (token) localStorage.setItem('meta-vpn-token', token);
      else localStorage.removeItem('meta-vpn-token');
    } catch (e) { /* storage unavailable */ }
  },
  async request(path, opts = {}) {
    const method = opts.method || 'GET';
    const headers = {};
    if (opts.form) headers['Content-Type'] = 'application/x-www-form-urlencoded';
    else if (opts.body !== undefined) headers['Content-Type'] = 'application/json';
    if (opts.auth !== false && this.token) headers.Authorization = `Bearer ${this.token}`;
    const init = { method, headers };
    if (opts.body !== undefined) {
      init.body = opts.form ? new URLSearchParams(opts.body).toString() : JSON.stringify(opts.body);
    }
    let lastErr = null;
    for (let attempt = 0; attempt < 2; attempt += 1) {
      try {
        const res = await fetch(API_BASE + path, init);
        let data = {};
        try { data = await res.json(); } catch (e) { data = {}; }
        if (!res.ok) {
          throw { code: data.code || 'http_error', status: res.status, message: data.message || `خطای سرور (${res.status})` };
        }
        return data;
      } catch (e) {
        if (e && (e.code === 'http_error' || e.status)) throw e;
        lastErr = { code: 'network', status: 0, message: 'به سرور متصل نشد' };
        await new Promise((r) => setTimeout(r, 400));
      }
    }
    throw lastErr;
  },
};

/* ---------- native tunnel bridge (MetaVpn Capacitor plugin) ----------
   Contract (native: android/app/src/main/java/com/meta/vpn/MetaVpnPlugin.java
   + MetaVpnService.java, Xray-core):
   - connect({config, serverName, serverId, token, adblock, directIr,
     killSwitch, autoConnect}) → resolves {state:'connected'} once the core
     reports traffic; rejects {code, message} on failure. The encrypted
     `config` blob is passed through untouched — decryption + protocol
     translation (VLESS/VMess/Trojan/Shadowsocks)
     happen in native code so the AES key never enters the web layer.
   - disconnect() → resolves when the tunnel is down.
   - getStatus() → {state, uplinkTotal, downlinkTotal, uplinkRate,
     downlinkRate, error, remainingGb}.
   - setOptions({adblock, directIr, killSwitch}) → live routing reload.
   - event 'vpnStatus' with the getStatus shape, pushed on state change
     and every 1 s tick while connected.
   Absent plugin (web preview / tests) → Tunnel.available is false and the
   UI stays honestly disconnected; usage metering then cannot run, because
   there is no tunnel to meter. */
const Tunnel = {
  _plugin() {
    try {
      const C = window.Capacitor;
      if (!C || !C.isNativePlatform || !C.isNativePlatform()) return null;
      const p = C.Plugins && C.Plugins.MetaVpn;
      return (p && typeof p.connect === 'function') ? p : null;
    } catch (e) { return null; }
  },
  get available() { return !!this._plugin(); },
  settings() {
    let adblock = false, directIr = false, killSwitch = false, autoConnect = true;
    try {
      adblock = localStorage.getItem('meta-vpn-adblock') === '1';
      directIr = localStorage.getItem('meta-vpn-direct-ir') === '1';
      killSwitch = localStorage.getItem('meta-vpn-killswitch') === '1';
      autoConnect = localStorage.getItem('meta-vpn-autoconnect') !== '0';
    } catch (e) { /* storage unavailable */ }
    return { adblock, directIr, killSwitch, autoConnect };
  },
  connect(opts) {
    const p = this._plugin();
    if (!p) return Promise.reject({ code: 'no_native', message: 'تونل واقعی فقط در اپ اندروید کار می‌کند' });
    return p.connect(opts);
  },
  disconnect() {
    const p = this._plugin();
    if (!p) return Promise.resolve({ state: 'disconnected' });
    return p.disconnect();
  },
  getStatus() {
    const p = this._plugin();
    if (!p) {
      return Promise.resolve({
        state: 'disconnected', uplinkTotal: 0, downlinkTotal: 0,
        uplinkRate: 0, downlinkRate: 0, error: null, remainingGb: null,
      });
    }
    return p.getStatus();
  },
  setOptions(opts) {
    const p = this._plugin();
    if (!p) return Promise.resolve();
    return p.setOptions(opts);
  },
  getInstalledApps() {
    const p = this._plugin();
    if (!p) return Promise.reject({ code: 'no_native' });
    return p.getInstalledApps();
  },
  setSplitBypass(packages) {
    const p = this._plugin();
    if (!p) return Promise.reject({ code: 'no_native' });
    return p.setSplitBypass({ packages });
  },
  /* Real latency probe: the encrypted /connect blob goes to native,
     which decrypts it, dials the proxy host:port on the underlying
     network and returns {ms}. Rejects on failure — a failed probe is
     reported as no ping, never a made-up number. */
  pingConfig(config) {
    const p = this._plugin();
    if (!p) return Promise.reject({ code: 'no_native' });
    return p.ping({ config });
  },
  onStatus(cb) {
    try {
      const p = this._plugin();
      if (p && typeof p.addListener === 'function') return p.addListener('vpnStatus', cb);
    } catch (e) { /* no listener support */ }
    return null;
  },
};

/* Bytes/s → Persian-friendly rate (used for the live speed readout). */
function formatSpeed(bytesPerSec) {
  const b = Math.max(0, Number(bytesPerSec) || 0);
  if (b < 1024) return `${toFa(Math.round(b))} بایت/ثانیه`;
  if (b < 1024 * 1024) return `${toFa((b / 1024).toFixed(1))} کیلوبایت/ثانیه`;
  return `${toFa((b / (1024 * 1024)).toFixed(1))} مگابایت/ثانیه`;
}

/* Auth + data calls (mobile API — see meta-panel-plan.md §3.2). */
async function apiLogin(username, password, force) {
  const data = await api.request('/auth/login', {
    method: 'POST',
    auth: false,
    body: {
      username, password,
      unique_id: api.getDeviceId(),
      device_info: 'Meta VPN Android 1.1',
      force: !!force,
    },
  });
  api.saveToken(data.token);
  return data.auth_user || null;
}
async function apiValidateSession() {
  if (!api.token) return null;
  try {
    const data = await api.request('/auth/user', { method: 'GET' });
    return data.auth_user || null;
  } catch (e) {
    if (e.status === 401) api.saveToken(null);
    return null;
  }
}
async function apiLogout() {
  try { await api.request('/auth/logout', { method: 'POST' }); } catch (e) { /* best effort */ }
  api.saveToken(null);
}
async function apiFetchServers() {
  const data = await api.request('/servers', { method: 'GET' });
  return Array.isArray(data.categories) ? data.categories : [];
}
async function apiFetchMessages() {
  const data = await api.request('/messages', { method: 'GET' });
  const list = Array.isArray(data.messages) ? data.messages : [];
  if (list.length === 0 && typeof data.current === 'string' && data.current.trim()) {
    return [{ id: 'current', body: data.current, date: '', time: '' }];
  }
  return list;
}
async function apiConnect(serverId) {
  return api.request('/connect', { method: 'POST', body: { server_id: serverId || '' } });
}
/* off-code-check reads form data (parseBody), not JSON — and one call both
   validates AND applies the gift (adds GB/days, returns the updated user). */
async function apiRedeem(code) {
  return api.request('/off-code-check', { method: 'POST', form: true, body: { code } });
}

/* ---------- settings sync / notifications / splash (2026-12-09) ----------
   Live shapes: see goals/meta-vpn-android-app/hidden_files/
   notifications-sync-2026-12-09-API-CONTRACT.md. Base is /api/v2.
   Errors are { success:false, message }; created_at is "YYYY-MM-DD HH:MM:SS". */
async function apiFetchSettings() {
  const data = await api.request('/api/v2/settings', { method: 'GET' });
  return (data && data.settings) || {};
}
async function apiPushSettings(patch) {
  const data = await api.request('/api/v2/settings', { method: 'POST', body: patch });
  return (data && data.settings) || {};
}
async function apiFetchNotifications() {
  const data = await api.request('/api/v2/notifications', { method: 'GET' });
  return {
    notifications: Array.isArray(data.notifications) ? data.notifications : [],
    unreadCount: typeof data.unread_count === 'number' ? data.unread_count : null,
  };
}
async function apiMarkNotificationRead(id) {
  return api.request(`/api/v2/notifications/${encodeURIComponent(id)}/read`, { method: 'POST' });
}
/* House ad slots — GET /api/v2/ads → { slots: { home: {...}|null,
   servers: {...}|null } }. A slot is { enabled, title, text, image,
   link } or null (disabled/empty → hidden, never an empty box). */
async function apiFetchAds() {
  const data = await api.request('/api/v2/ads', { method: 'GET' });
  return (data && data.slots) || {};
}
async function apiPostFcmToken(token) {
  return api.request('/api/v2/fcm-token', {
    method: 'POST',
    body: { token, device_info: 'Meta VPN Android 1.1' },
  });
}
/* Change password — POST /profile/change-password reads form data
   (parseBody), fields current_password + password (new). 422 auth_failed
   = wrong current password; 422 validation_error = new password too
   short (< 4). The session is NOT invalidated: the user stays logged in. */
async function apiChangePassword(currentPassword, newPassword) {
  return api.request('/profile/change-password', {
    method: 'POST', form: true,
    body: { current_password: currentPassword, password: newPassword },
  });
}
async function apiFetchSplash() {
  // Public endpoint (no auth needed): the panel's update policy + alert.
  const data = await api.request('/api/v2/splash', { method: 'GET', auth: false });
  return (data && data.setting) || {};
}

/* ---------- settings sync (server ↔ app, 2026-12-09) ----------
   The panel is the source of truth: on login and on a restored session
   GET /api/v2/settings wins over localStorage (toggles + Tunnel options
   are re-applied from it). A toggle change saves locally AND POSTs
   immediately (best-effort); a failed POST is kept as a pending patch in
   localStorage and retried on the next launch, before the GET. Server
   defaults when no row exists: adblock/direct_ir/kill_switch off,
   auto_connect on. */
const SETTING_DEFS = [
  { key: 'adblock', storage: 'meta-vpn-adblock', el: 'setting-adblock', def: false },
  { key: 'direct_ir', storage: 'meta-vpn-direct-ir', el: 'setting-direct-ir', def: false },
  { key: 'kill_switch', storage: 'meta-vpn-killswitch', el: 'setting-killswitch', def: false },
  { key: 'auto_connect', storage: 'meta-vpn-autoconnect', el: 'setting-auto-connect', def: true },
];
const SETTINGS_DEFAULTS = { adblock: false, direct_ir: false, kill_switch: false, auto_connect: true };
function settingsFromLocal() {
  const out = {};
  SETTING_DEFS.forEach((d) => {
    let raw = null;
    try { raw = localStorage.getItem(d.storage); } catch (e) { /* storage unavailable */ }
    out[d.key] = raw === null ? d.def : raw === '1';
  });
  return out;
}
function readPendingSettings() {
  try {
    const raw = localStorage.getItem('meta-vpn-settings-pending');
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' ? parsed : null;
  } catch (e) { return null; }
}
function storePendingSettings(patch) {
  try {
    const merged = { ...(readPendingSettings() || {}), ...patch };
    localStorage.setItem('meta-vpn-settings-pending', JSON.stringify(merged));
  } catch (e) { /* storage unavailable */ }
}
function clearPendingSettings() {
  try { localStorage.removeItem('meta-vpn-settings-pending'); } catch (e) { /* ignore */ }
}
/* Apply a settings object to localStorage + the Settings toggles + the
   native tunnel (live routing reload while connected). */
function applySettingsToUI(settings) {
  SETTING_DEFS.forEach((d) => {
    const value = settings && settings[d.key] !== undefined ? !!settings[d.key] : d.def;
    try { localStorage.setItem(d.storage, value ? '1' : '0'); } catch (e) { /* ignore */ }
    const el = document.getElementById(d.el);
    if (el) el.checked = value;
  });
  Tunnel.setOptions(Tunnel.settings()).catch(() => { /* no tunnel */ });
}
/* Server wins: push any pending patch first, then GET and apply. */
async function syncSettingsFromServer() {
  if (!state.loggedIn || !api.token) return false;
  try {
    const pending = readPendingSettings();
    if (pending) {
      try { await apiPushSettings(pending); clearPendingSettings(); } catch (e) { /* keep pending; GET still applies server truth */ }
    }
    const server = await apiFetchSettings();
    applySettingsToUI({ ...SETTINGS_DEFAULTS, ...server });
    return true;
  } catch (e) {
    return false;
  }
}
/* Best-effort push after a toggle change; on failure the patch stays
   pending and is retried on the next launch (local value is kept).
   Resolves true only when the panel confirmed the write — the toggle
   handler toasts honestly on that (no fake "updated" when the server
   never got it). */
function pushSettingsPatch(patch) {
  if (!state.loggedIn || !api.token) { storePendingSettings(patch); return Promise.resolve(false); }
  return apiPushSettings(patch)
    .then(() => true)
    .catch(() => { storePendingSettings(patch); return false; });
}

/* ---------- FCM push (Capacitor PushNotifications, 2026-12-09) ----------
   CLIENT IS LIVE (2026-12-09 ~04:10 Tehran): the owner provided the real
   google-services.json (Firebase project meta-9387a, package com.meta.vpn)
   at android/app/google-services.json, @capacitor/push-notifications
   7.0.7 is installed + cap-synced (native plugin registered), and the
   Google Services Gradle plugin (4.4.2, already on the root classpath)
   applies in android/app/build.gradle whenever the file is present. On
   a real device the flow below requests permission, registers with FCM
   and POSTs the token to the panel — no Firebase project setup left on
   the client. What is STILL missing is the SERVER side: the panel's
   fcm_service_account_json is empty, so attemptFcmPush returns
   fcm_not_configured and nothing can be sent until the owner provides
   the FCM service-account key (Firebase console → Service accounts →
   Generate new private key). Until then the inbox polling below is the
   delivery path. In the web preview there is no native plugin at all:
   every call below is a silent no-op and the app behaves exactly as
   before. */
const FcmPush = {
  _plugin() {
    try {
      const C = window.Capacitor;
      if (!C || !C.isNativePlatform || !C.isNativePlatform()) return null;
      const p = C.Plugins && C.Plugins.PushNotifications;
      return (p && typeof p.requestPermissions === 'function' && typeof p.register === 'function') ? p : null;
    } catch (e) { return null; }
  },
  get available() { return !!this._plugin(); },
  _registered: false,
  // Honest push state for the inbox note: 'unknown' (never tried),
  // 'ok' (token posted), 'denied' (permission refused by the user),
  // 'failed' (registration or the token POST errored). The web preview
  // has no plugin at all, so `available` stays false there and the note
  // never appears — the inbox itself is the delivery path on web.
  status: 'unknown',
  async register() {
    if (this._registered) return false;
    const p = this._plugin();
    if (!p || !state.loggedIn) return false;
    try {
      const perm = await p.requestPermissions();
      if (perm && perm.receive === 'denied') { this.status = 'denied'; return false; }
      // The token arrives on the 'registration' event; errors on
      // 'registrationError'. A received push refreshes the inbox —
      // polling is the delivery path until FCM is configured server-side.
      // A tapped push re-checks /splash (fresh): if the panel now
      // requires a newer version, the update dialog opens — tapping a
      // forced-update notification lands the user on the dialog.
      if (typeof p.addListener === 'function') {
        p.addListener('registration', (tok) => { if (tok && tok.value) this._sendToken(tok.value); });
        p.addListener('registrationError', () => { this.status = 'failed'; });
        p.addListener('pushNotificationReceived', () => {
          // A received push refreshes the inbox — and refreshNotifications
          // now also shows a pending dialog / home banner, so a pushed
          // dialog or banner appears without reopening the app.
          refreshNotifications().catch(() => { /* inbox stays as-is */ });
          checkForcedUpdate(true).catch(() => { /* no update pending */ });
        });
        p.addListener('pushNotificationActionPerformed', () => {
          // Tapping a push: refresh the inbox (which shows any pending
          // dialog / banner) and re-check /splash (forced update).
          refreshNotifications().catch(() => { /* inbox stays as-is */ });
          checkForcedUpdate(true).catch(() => { /* no update pending */ });
        });
      }
      await p.register();
      this._registered = true;
      return true;
    } catch (e) { this.status = 'failed'; return false; }
  },
  async _sendToken(token) {
    try {
      // One POST per token: re-registering the same token is a no-op.
      if (localStorage.getItem('meta-vpn-fcm-token') === token) { this.status = 'ok'; return; }
      await apiPostFcmToken(token);
      this.status = 'ok';
      try { localStorage.setItem('meta-vpn-fcm-token', token); } catch (e) { /* ignore */ }
    } catch (e) { this.status = 'failed'; /* best effort — inbox polling still delivers */ }
  },
  reset() {
    this._registered = false;
    this.status = 'unknown';
    try { localStorage.removeItem('meta-vpn-fcm-token'); } catch (e) { /* ignore */ }
  },
};

/* ---------- forced update + maintenance mode (2026-12-09) ----------
   Both read the SAME /api/v2/splash setting (one fetch, cached 60 s):
   - min_version_code (fallback: force_update_version_code) above this
     build's APP_VERSION_CODE blocks the app on a full-screen,
     non-bypassable update screen; a newer last_version_code only shows a
     dismissible prompt. Checked AFTER auth (login / restored session),
     before the main UI — never before login.
   - maintenance_mode (bool) + maintenance_message (string): when true
     the panel is under maintenance and the app shows a blocking
     maintenance screen (no bypass) with the panel's message. Checked on
     launch AND after auth. Version codes arrive as strings ("1",
     "1.0.0"); only the leading integer is a version code. */
let _splashCache = null; // { setting, at } — one splash fetch per minute
async function fetchSplashSetting(force) {
  const now = Date.now();
  if (!force && _splashCache && now - _splashCache.at < 60000) return _splashCache.setting;
  const setting = await apiFetchSplash();
  _splashCache = { setting, at: now };
  return setting;
}
function truthyFlag(v) {
  return v === true || v === 1 || v === '1' || v === 'true';
}
async function checkMaintenanceMode(force) {
  try {
    const setting = await fetchSplashSetting(force);
    if (truthyFlag(setting.maintenance_mode)) {
      showMaintenanceScreen(typeof setting.maintenance_message === 'string' ? setting.maintenance_message : '');
      return true;
    }
    hideMaintenanceScreen();
    return false;
  } catch (e) {
    return false;
  }
}
function showMaintenanceScreen(message) {
  const screen = document.getElementById('maintenance-screen');
  if (!screen) return;
  const text = document.getElementById('maintenance-message');
  if (text) {
    text.textContent = (message || '').trim()
      || 'سرور متا موقتاً در دست تعمیر است؛ لطفاً کمی بعد دوباره تلاش کنید.';
  }
  screen.classList.remove('hidden');
  screen.classList.add('flex');
}
function hideMaintenanceScreen() {
  const screen = document.getElementById('maintenance-screen');
  if (!screen) return;
  screen.classList.add('hidden');
  screen.classList.remove('flex');
}
function parseVersionCode(v) {
  if (v == null) return null;
  const n = parseInt(String(v).trim().split('.')[0], 10);
  return Number.isFinite(n) ? n : null;
}
async function checkForcedUpdate() {
  try {
    const setting = await fetchSplashSetting();
    const min = parseVersionCode(setting.min_version_code);
    const forcedMin = min != null ? min : parseVersionCode(setting.force_update_version_code);
    const last = parseVersionCode(setting.last_version_code);
    if (forcedMin != null && forcedMin > APP_VERSION_CODE) {
      showUpdateScreen(true, setting);
      return 'forced';
    }
    if (last != null && last > APP_VERSION_CODE) {
      showUpdateScreen(false, setting);
      return 'optional';
    }
    return 'ok';
  } catch (e) {
    return 'error';
  }
}
function showUpdateScreen(forced, setting) {
  const screen = document.getElementById('update-screen');
  if (!screen) return;
  const title = document.getElementById('update-title');
  const text = document.getElementById('update-text');
  const version = document.getElementById('update-version');
  const link = document.getElementById('update-link');
  const dismiss = document.getElementById('update-dismiss-btn');
  if (title) title.textContent = forced ? 'به‌روزرسانی اجباری' : 'نسخهٔ جدید در دسترس است';
  if (text) {
    text.textContent = forced
      ? 'این نسخه دیگر پشتیبانی نمی‌شود. برای ادامهٔ استفاده از Meta VPN، برنامه را به‌روز کنید.'
      : 'نسخهٔ جدیدی از Meta VPN منتشر شده است؛ برای بهترین تجربه، برنامه را به‌روز کنید.';
  }
  if (version) {
    const min = parseVersionCode(setting.min_version_code) ?? parseVersionCode(setting.force_update_version_code);
    version.textContent = forced
      ? `نسخهٔ فعلی: ${APP_VERSION} • حداقل نسخهٔ لازم: ${faNum(min != null ? min : '?')}`
      : `نسخهٔ فعلی: ${APP_VERSION}`;
  }
  const resellerNote = document.getElementById('update-reseller-note');
  if (link) {
    const url = typeof setting.link_update_app === 'string' ? setting.link_update_app.trim() : '';
    if (url) {
      link.href = url;
      link.classList.remove('hidden');
      link.classList.add('flex');
      if (resellerNote) resellerNote.classList.add('hidden');
    } else {
      // No link on the panel: hide the (dead) button and tell the user
      // to get the new version from their reseller instead.
      link.classList.add('hidden');
      link.classList.remove('flex');
      if (resellerNote) resellerNote.classList.remove('hidden');
    }
  } else if (resellerNote) {
    resellerNote.classList.remove('hidden');
  }
  // Forced: no dismiss, no way around the screen (it sits above the
  // splash, tour, palette and toast at z-[110]). Optional: «بعداً».
  if (dismiss) dismiss.classList.toggle('hidden', !!forced);
  screen.classList.remove('hidden');
  screen.classList.add('flex');
}
function hideUpdateScreen() {
  const screen = document.getElementById('update-screen');
  if (!screen) return;
  screen.classList.add('hidden');
  screen.classList.remove('flex');
}

/* ---------- helpers (restored from the pre-wiring file — they were in the
   replaced header block) ---------- */
const FA_DIGITS = '۰۱۲۳۴۵۶۷۸۹';
const toFa = (s) => String(s).replace(/\d/g, (d) => FA_DIGITS[Number(d)]);
const faNum = (n) => toFa(n);
const formatTimer = (totalSeconds) => {
  const h = String(Math.floor(totalSeconds / 3600)).padStart(2, '0');
  const m = String(Math.floor((totalSeconds % 3600) / 60)).padStart(2, '0');
  const s = String(totalSeconds % 60).padStart(2, '0');
  return toFa(`${h}:${m}:${s}`);
};

/* ---------- live server data (from GET /servers) ---------- */
/* Categories from the panel: [{ id, name, servers: [{ id, name, image,
   link, children: [{ id, name, link }] }] }]. Parents with children are
   country folders; children are the nodes. Ping/load are not reported by
   the panel — they render as '—' until measured. */
let COUNTRIES = [];
let SERVERS = [];
const COUNTRY_FLAGS = {
  'آلمان': '🇩🇪', Germany: '🇩🇪', 'هلند': '🇳🇱', Netherlands: '🇳🇱',
  'فنلاند': '🇫🇮', Finland: '🇫🇮', 'فرانسه': '🇫🇷', France: '🇫🇷',
  'انگلستان': '🇬🇧', 'بریتانیا': '🇬🇧', 'انگلیس': '🇬🇧', 'United Kingdom': '🇬🇧',
  'ترکیه': '🇹🇷', 'Türkiye': '🇹🇷', Turkey: '🇹🇷',
  'آمریکا': '🇺🇸', 'United States': '🇺🇸', 'کانادا': '🇨🇦', Canada: '🇨🇦',
  'سوئیس': '🇨🇭', Switzerland: '🇨🇭', 'سوئد': '🇸🇪', Sweden: '🇸🇪',
  'نروژ': '🇳🇴', Norway: '🇳🇴', 'لهستان': '🇵🇱', Poland: '🇵🇱',
  'ایتالیا': '🇮🇹', Italy: '🇮🇹', 'اسپانیا': '🇪🇸', Spain: '🇪🇸',
  'امارات': '🇦🇪', 'قطر': '🇶🇦', 'ژاپن': '🇯🇵', Japan: '🇯🇵',
  'کره': '🇰🇷', Korea: '🇰🇷', 'سنگاپور': '🇸🇬', Singapore: '🇸🇬',
  'هند': '🇮🇳', India: '🇮🇳', 'روسیه': '🇷🇺', Russia: '🇷🇺',
};
const COUNTRY_REGIONS = {
  'آلمان': 'europe', Germany: 'europe', 'هلند': 'europe', Netherlands: 'europe',
  'فنلاند': 'europe', Finland: 'europe', 'فرانسه': 'europe', France: 'europe',
  'انگلستان': 'europe', 'بریتانیا': 'europe', 'United Kingdom': 'europe',
  'ترکیه': 'asia', 'Türkiye': 'asia', Turkey: 'asia',
  'آمریکا': 'america', 'United States': 'america', 'کانادا': 'america', Canada: 'america',
  'سوئیس': 'europe', Switzerland: 'europe', 'سوئد': 'europe', Sweden: 'europe',
  'نروژ': 'europe', Norway: 'europe', 'لهستان': 'europe', Poland: 'europe',
  'ایتالیا': 'europe', Italy: 'europe', 'اسپانیا': 'europe', Spain: 'europe',
  'امارات': 'asia', 'قطر': 'asia', 'ژاپن': 'asia', Japan: 'asia',
  'کره': 'asia', Korea: 'asia', 'سنگاپور': 'asia', Singapore: 'asia',
  'هند': 'asia', India: 'asia', 'روسیه': 'europe', Russia: 'europe',
};
function flagForCountry(name, image) {
  // The panel may send a flag emoji in `image`; a URL there is not a flag.
  if (typeof image === 'string' && image && !image.startsWith('http') && image.length <= 8) return image;
  return COUNTRY_FLAGS[name] || '🌐';
}
/* Suggested server (2026-12-09): the panel names one server as the
   suggestion — either the /servers `suggested` flag on a folder or a
   child node, or /splash `suggested_server_id`. Precedence: the splash
   id (explicit admin choice, when it matches a real server) > the flag
   > the first server. The suggested server is pinned AND selected by
   default, so the featured card, the home card and instant-connect all
   use it instead of a hardcoded SERVERS[0]. */
function isSuggestedFlag(v) {
  return v === true || v === 1 || v === '1' || v === 'true';
}
function getSuggestedServer() {
  if (state.suggestedServerId) {
    const found = SERVERS.find((s) => s.id === state.suggestedServerId);
    if (found) return found;
  }
  return SERVERS.length > 0 ? SERVERS[0] : null;
}
function applyServerData(categories, suggestedIdFromSplash) {
  const countries = [];
  const servers = [];
  let flaggedId = '';
  (categories || []).forEach((cat) => {
    (cat.servers || []).forEach((folder) => {
      const kids = Array.isArray(folder.children) ? folder.children : [];
      const countryId = String(folder.id);
      const country = {
        id: countryId,
        name: folder.name || '',
        nameEn: '',
        flag: flagForCountry(folder.name, folder.image),
        region: COUNTRY_REGIONS[folder.name] || '',
        note: '',
        servers: kids.length,
      };
      const addNode = (node, pinned) => {
        // Meta display names (2026-12-09): the API sends «Country · Label»
        // (e.g. «آلمان · laada-ipfind»); the row shows the label as the
        // title and the country as the subtitle, so split on « · » and keep
        // the last part. Names without « · » (standalone nodes) keep
        // their full name.
        const displayName = node.name || '';
        const city = displayName.includes(' · ') ? displayName.split(' · ').pop() : displayName;
        servers.push({
          id: String(node.id), country: countryId,
          city, label: '', load: null,
          pinned: !!pinned, starred: false,
          placeholder: !!node.is_placeholder,
          badge: node.badge || '',
          description: node.description || '',
        });
        if (!flaggedId && isSuggestedFlag(node.suggested)) flaggedId = String(node.id);
      };
      if (isSuggestedFlag(folder.suggested) && kids.length === 0 && folder.link) {
        // A suggested standalone node is itself the suggestion.
        if (!flaggedId) flaggedId = String(folder.id);
      }
      // Placeholder leaves («سرور ۱/۲» — no config, cannot connect) are
      // hidden entirely: they are not real servers, and listing them
      // greyed-out was a fake entry in the list. A country whose only
      // children are placeholders disappears with them.
      const realKids = kids.filter((k) => !k.is_placeholder);
      if (realKids.length > 0) {
        country.servers = realKids.length;
        countries.push(country);
        realKids.forEach((k) => addNode(k, false));
      } else if (folder.link && !folder.is_placeholder) {
        // Standalone node (no children, has a link): its own one-node group.
        countries.push(country);
        addNode(folder, false);
      }
    });
  });
  COUNTRIES = countries;
  SERVERS = servers;
  // Suggested wins; otherwise the first server (the old behaviour).
  // Placeholders («سرور ۱/۲», no config yet) are never the suggestion —
  // they cannot connect, so skip them in every fallback.
  const firstReal = SERVERS.find((s) => !s.placeholder) || null;
  const splashId = suggestedIdFromSplash != null ? String(suggestedIdFromSplash) : '';
  const suggested = (splashId && SERVERS.find((s) => s.id === splashId && !s.placeholder))
    || (flaggedId && SERVERS.find((s) => s.id === flaggedId && !s.placeholder))
    || firstReal;
  state.suggestedServerId = suggested ? suggested.id : '';
  // The suggested server is pinned by default (it is also the tour's
  // step-2 target); the user can star/unstar the rest.
  if (suggested) suggested.pinned = true;
  state.expanded = {};
  if (COUNTRIES.length > 0) state.expanded[COUNTRIES[0].id] = true;
  state.selectedServerId = suggested ? suggested.id : '';
}
async function refreshServers() {
  const categories = await apiFetchServers();
  // The splash setting carries suggested_server_id (cached 60 s — the
  // same fetch the maintenance/update checks already made).
  let suggestedId = '';
  try { suggestedId = (await fetchSplashSetting()).suggested_server_id || ''; } catch (e) { /* flag/first fallback */ }
  applyServerData(categories, suggestedId);
  renderHome();
  renderServers();
}

const countryOf = (server) => COUNTRIES.find((c) => c.id === server.country);

/* ---------- app version (single source; shown in Settings/Profile/Login) ---------- */
const APP_VERSION = '۱.۱'; // package.json 1.1.0 / versionCode 2 / versionName "1.1"
const APP_VERSION_CODE = 2; // versionCode — compared against the panel's min_version_code (forced update)

/* ---------- app state ---------- */
const state = {
  screen: 'home',
  homeState: 'disconnected', // disconnected | connecting | connected
  theme: 'system',           // system | light | dark
  accent: 'mint',            // mint | blue | violet | orange | rose | teal | custom
  customColor: '#2dbe8c',    // user-picked accent (WISH 20 — "مداد رنگی")
  loggedIn: false,
  identity: '',              // username signed in with (real panel account)
  profile: null,             // auth_user from the panel (/auth/login, /auth/user)
  selectedServerId: '',
  suggestedServerId: '',     // panel's suggested server (flag or splash id)
  notifications: [],        // real notifications from GET /api/v2/notifications
  unreadCount: 0,           // server-side unread count (badge source)
  ads: { home: null, servers: null }, // house ad slots from GET /api/v2/ads
  bannerOverrideId: null,   // banner id pinned by an inbox tap (shown even if read)
  homeBannerId: null,       // banner id currently rendered on Home, or null
  lastConfig: null,          // encrypted config from /connect (handed to the native tunnel)
  liveSpeed: { down: 0, up: 0 }, // bytes/s from the native tunnel status stream
  pingByServer: {},         // server id → measured TCP latency (ms), real probes only
  pingAt: {},               // server id → timestamp of the last probe (60 s cache)
  connectedSeconds: 0,
  timerId: null,
  connectTimeoutId: null,
  search: '',
  region: 'all',             // all | favorites | europe | asia | america
  expanded: {},
};

/* ---------- theme ---------- */
function resolveTheme() {
  if (state.theme === 'system') {
    return window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
  }
  return state.theme;
}
function applyTheme() {
  const theme = resolveTheme();
  document.documentElement.classList.toggle('dark', theme === 'dark');
  document.querySelectorAll('[data-theme-btn]').forEach((b) => {
    const active = b.dataset.themeBtn === state.theme;
    b.classList.toggle('mv-theme-active', active);
  });
  try { localStorage.setItem('meta-vpn-theme', state.theme); } catch (e) { /* storage unavailable */ }
  applySystemBars();
}
function setTheme(theme) {
  state.theme = theme;
  applyTheme();
  showToast(theme === 'system' ? 'تم روی حالت سیستم تنظیم شد' : theme === 'dark' ? 'تم تیره فعال شد' : 'تم روشن فعال شد');
}

/* ---------- accent color (WISH 4 + WISH 20 "مداد رنگی") ---------- */
const ACCENT_NAMES = { mint: 'سبز نعنایی', blue: 'آبی', violet: 'بنفش', orange: 'نارنجی', rose: 'صورتی', teal: 'فیروزه‌ای', custom: 'رنگ دلخواه' };

/* --- color math (WISH 20): derive a full accent palette from one hex,
   clamping shades so text/icons stay readable on the accent. --- */
function hexToRgb(hex) {
  const m = /^#?([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$/.exec(hex || '');
  if (!m) return null;
  let h = m[1];
  if (h.length === 3) h = h.split('').map((c) => c + c).join('');
  const n = parseInt(h, 16);
  return { r: (n >> 16) & 255, g: (n >> 8) & 255, b: n & 255 };
}
function rgbToHex(r, g, b) {
  const c = (v) => Math.max(0, Math.min(255, Math.round(v))).toString(16).padStart(2, '0');
  return `#${c(r)}${c(g)}${c(b)}`;
}
function mixHex(a, b, t) { // t = fraction of b (0..1)
  const A = hexToRgb(a); const B = hexToRgb(b);
  if (!A || !B) return a;
  return rgbToHex(A.r + (B.r - A.r) * t, A.g + (B.g - A.g) * t, A.b + (B.b - A.b) * t);
}
function relativeLuminance(hex) {
  const c = hexToRgb(hex);
  if (!c) return 0;
  const f = (v) => { const s = v / 255; return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4); };
  return 0.2126 * f(c.r) + 0.7152 * f(c.g) + 0.0722 * f(c.b);
}
function contrastRatio(fg, bg) {
  const l1 = relativeLuminance(fg); const l2 = relativeLuminance(bg);
  const hi = Math.max(l1, l2); const lo = Math.min(l1, l2);
  return (hi + 0.05) / (lo + 0.05);
}
/* Push `fg` toward `toward` (#000000 or #ffffff) until it reaches `min`
   contrast against `bg` (or 14 steps, then return the best effort). */
function adjustForContrast(fg, bg, min, toward) {
  let best = fg; let bestRatio = contrastRatio(fg, bg);
  for (let i = 1; i <= 14; i += 1) {
    const cand = mixHex(fg, toward, i * 0.06);
    const r = contrastRatio(cand, bg);
    if (r > bestRatio) { best = cand; bestRatio = r; }
    if (r >= min) return cand;
  }
  return best;
}
function isValidHex(hex) { return /^#[0-9a-fA-F]{6}$/.test(hex || ''); }
function normalizeHex(hex) {
  const c = hexToRgb(hex);
  return c ? rgbToHex(c.r, c.g, c.b) : null;
}
/* Item-24 surface formulas, identical percentages to the preset blocks in
   styles.css. Dark surfaces reference var(--mv-primary) so they re-tint
   for free; light surfaces are built per pick from the VIVID base below —
   the old var(--mv-primary-container) reference mixed a small % of the
   (possibly muted) pick over white, so a muted pick left backgrounds
   looking untinted (BUG 26). Same percentages, preset-strength base. */
function customSurfacesLight(vivid) {
  const m = (pct) => `color-mix(in srgb, ${vivid} ${pct}%, #ffffff)`;
  return {
    '--mv-surface': m(6),
    '--mv-surface-dim': m(12),
    '--mv-surface-bright': m(6),
    '--mv-surface-lowest': m(3),
    '--mv-surface-low': m(8),
    '--mv-surface-container': m(11),
    '--mv-surface-high': m(13),
    '--mv-surface-highest': m(15),
    '--mv-surface-variant': m(15),
    '--mv-background': m(6),
  };
}
const CUSTOM_SURFACES_DARK = {
  '--mv-surface': 'color-mix(in srgb, var(--mv-primary) 7%, #0f1715)',
  '--mv-surface-dim': 'color-mix(in srgb, var(--mv-primary) 7%, #0b1512)',
  '--mv-surface-bright': 'color-mix(in srgb, var(--mv-primary) 9%, #172421)',
  '--mv-surface-lowest': 'color-mix(in srgb, var(--mv-primary) 7%, #172421)',
  '--mv-surface-low': 'color-mix(in srgb, var(--mv-primary) 7%, #172421)',
  '--mv-surface-container': 'color-mix(in srgb, var(--mv-primary) 10%, #1d2f2a)',
  '--mv-surface-high': 'color-mix(in srgb, var(--mv-primary) 12%, #223731)',
  '--mv-surface-highest': 'color-mix(in srgb, var(--mv-primary) 12%, #28382f)',
  '--mv-surface-variant': 'color-mix(in srgb, var(--mv-primary) 12%, #223731)',
  '--mv-background': 'color-mix(in srgb, var(--mv-primary) 7%, #0f1715)',
};
/* Derive the same token set the preset blocks in styles.css override, from
   one user-picked hex — for light and dark.
   BUG 26 — preset-strength derivation: the presets' primaries/containers
   are vivid (light S 77–95%, dark S 45–95% at near-full value), while the
   old code mixed the pick 45% toward black (light) / 50% toward white
   (dark) in RGB space — a muted pick like #B55757 became a dark muddy
   maroon in light mode (#5e2d2d, S 35%) and a washed-out pink in dark
   mode (#dcb0b0, S 39%). So derive from a VIVID version of the pick in
   HSV space — same hue, saturation lifted to preset level (>= 0.85,
   unless the pick is near-gray, where the neutral is honored) and value
   lifted (>= 0.92) — and use it as the base for primary/secondary/fixed
   and for the light surface tint. The CONTAINER stays the exact picked
   hex, so the splash, power disc and palette preview show what the user
   chose. */
function deriveCustomAccent(hex) {
  const c = normalizeHex(hex) || '#2dbe8c';
  const pickHsv = hexToHsv(c);
  const vividS = pickHsv.s < 0.2 ? pickHsv.s : Math.max(pickHsv.s, 0.85);
  const vivid = hsvToHex(pickHsv.h, vividS, Math.max(pickHsv.v, 0.92));
  const light = customSurfacesLight(vivid);
  const dark = { ...CUSTOM_SURFACES_DARK };
  // Container = the picked color itself; readability comes from the on-color.
  light['--mv-primary-container'] = c;
  dark['--mv-primary-container'] = c;
  // On-container: light tint vs dark shade — whichever reads on the container.
  const onLight = mixHex(c, '#ffffff', 0.85);
  const onDark = mixHex(c, '#000000', 0.8);
  const pickOn = (bg) => (contrastRatio(onLight, bg) >= contrastRatio(onDark, bg) ? onLight : onDark);
  light['--mv-on-primary-container'] = pickOn(c);
  dark['--mv-on-primary-container'] = pickOn(c);
  // Primary: vivid at preset-like value, nudged only as far as contrast
  // needs (small RGB steps from a vivid start keep the saturation; the
  // old single 45%/50% jump killed it).
  light['--mv-primary'] = adjustForContrast(hsvToHex(pickHsv.h, vividS, 0.88), '#ffffff', 4.5, '#000000');
  light['--mv-on-primary'] = '#ffffff';
  dark['--mv-primary'] = adjustForContrast(hsvToHex(pickHsv.h, vividS, 0.96), '#0b0f0d', 4.5, '#ffffff');
  dark['--mv-on-primary'] = '#0f1715';
  // Secondary: same shape, a touch deeper than primary in light mode.
  light['--mv-secondary'] = adjustForContrast(hsvToHex(pickHsv.h, vividS, 0.78), '#ffffff', 4.5, '#000000');
  light['--mv-on-secondary'] = '#ffffff';
  dark['--mv-secondary'] = dark['--mv-primary'];
  dark['--mv-on-secondary'] = '#0f1715';
  // Secondary containers: light tint (light) / deep shade (dark) + on-colors.
  light['--mv-secondary-container'] = mixHex(vivid, '#ffffff', 0.85);
  light['--mv-on-secondary-container'] = adjustForContrast(mixHex(vivid, '#000000', 0.55), light['--mv-secondary-container'], 4.5, '#000000');
  dark['--mv-secondary-container'] = mixHex(vivid, '#000000', 0.8);
  dark['--mv-on-secondary-container'] = adjustForContrast(mixHex(vivid, '#ffffff', 0.55), dark['--mv-secondary-container'], 4.5, '#ffffff');
  // Tint + inverse + fixed: mirror the preset pattern.
  light['--mv-surface-tint'] = light['--mv-primary'];
  dark['--mv-surface-tint'] = dark['--mv-primary'];
  light['--mv-inverse-primary'] = mixHex(vivid, '#ffffff', 0.5);
  dark['--mv-inverse-primary'] = mixHex(vivid, '#000000', 0.55);
  light['--mv-primary-fixed'] = mixHex(vivid, '#ffffff', 0.75);
  dark['--mv-primary-fixed'] = light['--mv-primary-fixed'];
  light['--mv-primary-fixed-dim'] = mixHex(vivid, '#ffffff', 0.55);
  dark['--mv-primary-fixed-dim'] = light['--mv-primary-fixed-dim'];
  light['--mv-on-primary-fixed-variant'] = adjustForContrast(mixHex(vivid, '#000000', 0.55), light['--mv-primary-fixed'], 4.5, '#000000');
  dark['--mv-on-primary-fixed-variant'] = mixHex(vivid, '#ffffff', 0.7);
  return { light, dark };
}
/* The custom palette lives in a generated <style> block appended last in
   <head>, so :root[data-accent="custom"] / .dark[data-accent="custom"] win
   the cascade exactly like the preset blocks in styles.css — in both themes,
   with no JS re-application on theme switch. */
let customAccentStyle = null;
function applyCustomAccentStyle(hex) {
  const pal = deriveCustomAccent(hex);
  const rule = (sel, vars) => `${sel}{${Object.entries(vars).map(([k, v]) => `${k}:${v};`).join('')}}`;
  if (!customAccentStyle) {
    customAccentStyle = document.createElement('style');
    customAccentStyle.id = 'mv-custom-accent';
    document.head.appendChild(customAccentStyle);
  }
  customAccentStyle.textContent = rule(':root[data-accent="custom"]', pal.light)
    + rule('.dark[data-accent="custom"]', pal.dark);
}
function clearCustomAccentStyle() {
  if (customAccentStyle) customAccentStyle.textContent = '';
}
function applyAccent() {
  const accent = ACCENT_NAMES[state.accent] ? state.accent : 'mint';
  document.documentElement.dataset.accent = accent;
  if (accent === 'custom') {
    const color = isValidHex(state.customColor) ? state.customColor : '#2dbe8c';
    state.customColor = color;
    applyCustomAccentStyle(color);
  } else {
    clearCustomAccentStyle();
  }
  document.querySelectorAll('[data-accent-btn]').forEach((b) => {
    const active = b.dataset.accentBtn === accent;
    const check = b.querySelector('.mv-accent-check');
    if (check) check.classList.toggle('hidden', !active);
    b.classList.toggle('ring-2', active);
    b.style.setProperty('--tw-ring-color', active ? 'var(--mv-primary)' : 'transparent');
  });
  // Custom entry: shows the picked color (with a readable check) while
  // the custom color is active, and a pencil on the surface otherwise.
  const swatch = document.getElementById('accent-custom-swatch');
  if (swatch) {
    const pencil = swatch.querySelector('.mv-custom-pencil');
    if (accent === 'custom') {
      swatch.style.background = state.customColor;
      if (pencil) pencil.classList.add('hidden');
    } else {
      swatch.style.background = '';
      if (pencil) pencil.classList.remove('hidden');
    }
    const checkEl = swatch.querySelector('.mv-accent-check');
    if (checkEl) checkEl.style.color = (accent === 'custom' && relativeLuminance(state.customColor) > 0.5) ? '#1f2937' : '';
  }
  try {
    localStorage.setItem('meta-vpn-accent', accent);
    if (accent === 'custom') localStorage.setItem('meta-vpn-custom-color', state.customColor);
  } catch (e) { /* storage unavailable */ }
  // BUG 18/BUG 2 — the accent changes the splash/bar colors too: repaint the
  // system bars now, not only after the splash hides (init used to call
  // applyTheme before applyAccent, so a saved non-mint accent left the bars
  // mint until the splash timeout).
  applySystemBars();
}
function setAccent(accent) {
  if (!ACCENT_NAMES[accent]) return;
  state.accent = accent;
  applyAccent();
  showToast(`رنگ تم به ${ACCENT_NAMES[accent]} تغییر کرد`);
}
/* WISH 20 — free-form color ("مداد رنگی"): applying a picked hex.
   The derivation + persistence are shared by v1 (native sheet, rejected)
   and v2 (in-app palette below). */
function setCustomAccent(hex) {
  const color = normalizeHex(hex);
  if (!color) return;
  state.accent = 'custom';
  state.customColor = color;
  applyAccent();
}

/* HSV helpers for the in-app palette (WISH 20 v2). */
function rgbToHsv(r, g, b) {
  r /= 255; g /= 255; b /= 255;
  const max = Math.max(r, g, b); const min = Math.min(r, g, b); const d = max - min;
  let h = 0;
  if (d !== 0) {
    if (max === r) h = ((g - b) / d) % 6;
    else if (max === g) h = (b - r) / d + 2;
    else h = (r - g) / d + 4;
    h *= 60; if (h < 0) h += 360;
  }
  return { h, s: max === 0 ? 0 : d / max, v: max };
}
function hsvToRgb(h, s, v) {
  const c = v * s; const x = c * (1 - Math.abs(((h / 60) % 2) - 1)); const m = v - c;
  let r = 0; let g = 0; let b = 0;
  if (h < 60) { r = c; g = x; } else if (h < 120) { r = x; g = c; }
  else if (h < 180) { g = c; b = x; } else if (h < 240) { g = x; b = c; }
  else if (h < 300) { r = x; b = c; } else { r = c; b = x; }
  return { r: Math.round((r + m) * 255), g: Math.round((g + m) * 255), b: Math.round((b + m) * 255) };
}
function hsvToHex(h, s, v) { const c = hsvToRgb(h, s, v); return rgbToHex(c.r, c.g, c.b); }
function hexToHsv(hex) {
  const c = hexToRgb(hex);
  return c ? rgbToHsv(c.r, c.g, c.b) : { h: 160, s: 0.68, v: 0.75 };
}

/* WISH 20 v2 — in-app color palette ("مداد رنگی"). v1 opened the native
   OS color sheet and the user rejected it as ugly, so v2 is a bottom sheet
   built from the app's own components: SV square, hue strip, live preview,
   suggested shades. The draft lives only in the sheet until «تأیید»;
   «لغو», the dim or the X discards it without touching the theme. */
let paletteDraft = null;
/* Suggested shades: same hue, five (saturation, value) steps from deep to pale. */
const PALETTE_SHADES = [
  { s: 0.85, v: 0.35 }, { s: 0.9, v: 0.55 }, { s: 0.85, v: 0.75 }, { s: 0.65, v: 0.92 }, { s: 0.4, v: 0.97 },
];
/* Shades-row rebuild cache (palette jank fix, 2026-12-09): the shade colors
   depend only on the hue, and the ring highlight only on the nearest
   shade — so during an SV drag (hue fixed) rebuilding 5 buttons +
   listeners on every pointermove is pure churn on a phone WebView. Rebuild
   only when the hue or the nearest shade actually changes. */
let lastShadeHue = null;
let lastShadeNearest = -1;
function nearestShadeIndex(s, v) {
  let best = 0; let bestD = Infinity;
  PALETTE_SHADES.forEach((sh, i) => {
    const d = Math.abs(sh.s - s) + Math.abs(sh.v - v);
    if (d < bestD) { bestD = d; best = i; }
  });
  return best;
}
/* The palette opens on the color the app is showing now: the saved custom
   color, else the active accent's container (real Chromium resolves the
   var; jsdom does not, so it falls back to the saved custom color). */
function paletteCurrentHex() {
  if (state.accent === 'custom' && isValidHex(state.customColor)) return state.customColor;
  try {
    const c = (window.getComputedStyle(document.documentElement).getPropertyValue('--mv-primary-container') || '').trim();
    if (isValidHex(c)) return c;
  } catch (e) { /* no computed custom properties (jsdom) */ }
  return isValidHex(state.customColor) ? state.customColor : '#2dbe8c';
}
function openPalette() {
  // BUG (palette hang, 2026-12-09): the guided tour sits above the palette
  // (z-90) and its dim swallows every tap, so a user who opens the palette
  // mid-tour sees nothing respond. Opening the palette is a deliberate
  // move away from the tour — hide the tour overlay first (without
  // marking it done; it still owes its once-after-login showing).
  if (tourStepIndex >= 0) hideTourOverlay();
  paletteDraft = hexToHsv(paletteCurrentHex());
  renderPalette();
  const sheet = document.getElementById('palette-sheet');
  if (sheet) sheet.classList.remove('hidden');
}
function closePalette() {
  const sheet = document.getElementById('palette-sheet');
  if (sheet) sheet.classList.add('hidden');
  paletteDraft = null;
}
function renderPalette() {
  if (!paletteDraft) return;
  const { h, s, v } = paletteDraft;
  const hex = hsvToHex(h, s, v);
  const hueEl = document.getElementById('palette-sv-hue');
  if (hueEl) hueEl.style.background = `hsl(${Math.round(h)}, 100%, 50%)`;
  const svThumb = document.getElementById('palette-sv-thumb');
  if (svThumb) { svThumb.style.left = `${s * 100}%`; svThumb.style.top = `${(1 - v) * 100}%`; }
  const hueThumb = document.getElementById('palette-hue-thumb');
  if (hueThumb) hueThumb.style.left = `${(h / 360) * 100}%`;
  const preview = document.getElementById('palette-preview');
  if (preview) preview.style.background = hex;
  const hexEl = document.getElementById('palette-preview-hex');
  if (hexEl) hexEl.textContent = hex.toUpperCase();
  const shadesEl = document.getElementById('palette-shades');
  if (shadesEl) {
    // Rebuild only when the hue or the nearest shade changed (see cache
    // above) — during a drag the thumb/preview/hex update every move, the
    // shade buttons do not need to be recreated.
    const hueKey = Math.round(h);
    const nearKey = nearestShadeIndex(s, v);
    if (shadesEl.childElementCount === 0 || hueKey !== lastShadeHue || nearKey !== lastShadeNearest) {
      lastShadeHue = hueKey; lastShadeNearest = nearKey;
      shadesEl.innerHTML = '';
      PALETTE_SHADES.forEach((sh, si) => {
        const b = document.createElement('button');
        b.type = 'button';
        b.className = 'palette-shade w-9 h-9 rounded-full shadow-sm shrink-0 transition-transform active:scale-90';
        const shHex = hsvToHex(h, sh.s, sh.v);
        b.style.background = shHex;
        b.setAttribute('aria-label', shHex);
        if (si === nearKey) {
          b.classList.add('ring-2', 'ring-offset-2');
          b.style.setProperty('--tw-ring-color', 'var(--mv-primary)');
          b.style.setProperty('--tw-ring-offset-color', 'var(--mv-surface-lowest)');
        }
        b.addEventListener('click', () => { paletteDraft = { h, s: sh.s, v: sh.v }; renderPalette(); });
        shadesEl.appendChild(b);
      });
    }
  }
}
/* Pointer drag on a picker area: pointer events where available, mouse
   fallback otherwise. The handler reads the live bounding rect, so it
   works in the real WebView and (with a stubbed rect) in jsdom tests. */
function paletteDrag(el, onPoint) {
  if (!el) return;
  const hasPointer = typeof window.PointerEvent !== 'undefined';
  const downEvt = hasPointer ? 'pointerdown' : 'mousedown';
  const moveEvt = hasPointer ? 'pointermove' : 'mousemove';
  const upEvt = hasPointer ? 'pointerup' : 'mouseup';
  el.addEventListener(downEvt, (e) => {
    e.preventDefault();
    try { if (e.target && e.target.setPointerCapture) e.target.setPointerCapture(e.pointerId); } catch (err) { /* no capture (jsdom) */ }
    const apply = (ev) => {
      const r = el.getBoundingClientRect();
      if (!r.width || !r.height) return;
      onPoint(
        Math.max(0, Math.min(1, (ev.clientX - r.left) / r.width)),
        Math.max(0, Math.min(1, (ev.clientY - r.top) / r.height)),
      );
    };
    apply(e);
    const move = (ev) => apply(ev);
    const up = () => { window.removeEventListener(moveEvt, move); window.removeEventListener(upEvt, up); };
    window.addEventListener(moveEvt, move);
    window.addEventListener(upEvt, up);
  });
}
function initPalette() {
  paletteDrag(document.getElementById('palette-sv'), (fx, fy) => {
    if (!paletteDraft) return;
    paletteDraft.s = fx; paletteDraft.v = 1 - fy; renderPalette();
  });
  paletteDrag(document.getElementById('palette-hue'), (fx) => {
    if (!paletteDraft) return;
    paletteDraft.h = fx * 360; renderPalette();
  });
  const closeBtn = document.getElementById('palette-close');
  if (closeBtn) closeBtn.addEventListener('click', closePalette);
  const cancelBtn = document.getElementById('palette-cancel');
  if (cancelBtn) cancelBtn.addEventListener('click', closePalette);
  const dim = document.getElementById('palette-dim');
  if (dim) dim.addEventListener('click', closePalette);
  const confirmBtn = document.getElementById('palette-confirm');
  if (confirmBtn) confirmBtn.addEventListener('click', () => {
    if (!paletteDraft) return;
    const hex = hsvToHex(paletteDraft.h, paletteDraft.s, paletteDraft.v);
    closePalette();
    setCustomAccent(hex);
    showToast('رنگ دلخواه تنظیم شد');
  });
}

/* ---------- Android system bars (BUG 2) ---------- */
/* Native bridge (SystemBars plugin, android/app/.../SystemBarsPlugin.java):
   paints the status bar + navigation bar in the current theme color and
   flips the icon contrast. On the web / in tests window.Capacitor is absent
   and this is a silent no-op. The static fallback lives in styles.xml. */
function applySystemBars() {
  try {
    const C = window.Capacitor;
    if (!C || !C.isNativePlatform || !C.isNativePlatform()) return;
    const plugin = C.Plugins && C.Plugins.SystemBars;
    if (!plugin || !plugin.setColors) return;
    const dark = resolveTheme() === 'dark';
    // While the mint splash is showing, the bars stay mint for a seamless
    // launch; afterwards they follow the theme.
    const splash = document.getElementById('splash');
    const splashVisible = splash && !splash.classList.contains('mv-splash-hide');
    let color;
    let lightIcons;
    if (splashVisible) {
      const accent = (window.getComputedStyle(document.documentElement).getPropertyValue('--mv-primary-container') || '').trim();
      color = accent || '#2dbe8c';
      lightIcons = true;
    } else {
      // BUG 26 — the bars were hardcoded to the mint surface for every
      // accent, so green stayed at the top and bottom of the screen even
      // with a custom color. Follow the theme surface like everything else.
      const cs = window.getComputedStyle(document.documentElement);
      color = (cs.getPropertyValue(dark ? '--mv-surface-dim' : '--mv-surface') || '').trim()
        || (dark ? '#0b1512' : '#f0fcf6');
      lightIcons = dark;
    }
    const p = plugin.setColors({ statusBar: color, navigationBar: color, lightIcons });
    if (p && p.catch) p.catch(() => {});
  } catch (e) { /* native bridge unavailable */ }
}

/* ---------- toast ---------- */
let toastTimer = null;
function showToast(message) {
  const toast = document.getElementById('toast');
  const msg = document.getElementById('toast-message');
  if (!toast || !msg) return;
  msg.textContent = message;
  toast.classList.remove('mv-toast-hidden');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toast.classList.add('mv-toast-hidden'), 2200);
}

/* ---------- navigation ---------- */
function showScreen(name) {
  state.screen = name;
  // BUG (palette hang, 2026-12-09): the guided tour is a guide, not a
  // lock. If the user navigates away on their own (bottom nav, back
  // buttons), hide its overlay so it stops swallowing taps — but do NOT
  // mark the tour done: it still owes the user its once-after-login
  // showing (the smoke tour test and the approved tour behavior require
  // the flag to be set only by an explicit تمام / رد کردن / dim tap).
  // Tour-driven navigation (goTourStep) sets tourOwnNav so advancing the
  // tour does not hide it.
  if (tourStepIndex >= 0 && !tourOwnNav) hideTourOverlay();
  // TOUR FIX (2026-12-09): the tour is owed until finished/skipped. If
  // it was hidden by a navigation or the palette, coming back home
  // re-shows it at step 1 instead of losing the once-after-login
  // showing for the session. goTourStep sets tourStepIndex before
  // calling showScreen, so its own navigation never re-triggers here.
  if (name === 'home' && tourOwed && !isTourDone() && tourStepIndex < 0) {
    startTour();
    return;
  }
  document.querySelectorAll('.screen').forEach((s) => s.classList.toggle('active', s.id === `screen-${name}`));
  // The login screen is a full-screen flow: hide the bottom navigation.
  const bottomNav = document.getElementById('bottom-nav');
  if (bottomNav) bottomNav.classList.toggle('hidden', name === 'login');
  document.querySelectorAll('[data-nav]').forEach((a) => {
    const active = a.dataset.nav === name;
    a.classList.toggle('active', active);
    a.classList.toggle('text-[var(--mv-primary)]', active);
  });
  // BUG 16 — each screen is its own scroller now; reset it (the document
  // no longer scrolls). window.scrollTo stays as a harmless fallback.
  const active = document.querySelector('.screen.active');
  if (active) active.scrollTop = 0;
  window.scrollTo(0, 0);
  // House ads refresh when entering Home / Servers (server-driven slots,
  // hidden when empty); the home banner re-renders on entering Home.
  if (name === 'home' || name === 'servers') {
    refreshAds().catch(() => { /* ads stay as-is */ });
    if (name === 'home') renderHomeBanner();
  }
}

/* ---------- first-run guided tour (WISH 30) ---------- */
const TOUR_STEPS = [
  { screen: 'home', target: '#power-btn', text: 'برای اتصال، دکمه‌ی پاور را بزنید' },
  { screen: 'servers', target: '#pinned-list [data-server]', text: 'برای عوض کردن سرور، روی هر سرور بزنید؛ درجا وصل می‌شود و به صفحه‌ی اصلی برمی‌گردد' },
  { screen: 'settings', target: '#theme-segmented', text: 'تم و رنگ اکسنت را از اینجا عوض کنید' },
];
let tourStepIndex = -1; // -1 = tour not open
/* Set while goTourStep navigates to its step's screen, so the
   user-navigation check in showScreen does not end the tour. */
let tourOwnNav = false;

function isTourDone() {
  try { return localStorage.getItem('meta-vpn-tour-done') === '1'; } catch (e) { return false; }
}

function positionTourRing() {
  const ring = document.getElementById('tour-ring');
  if (!ring || tourStepIndex < 0) return;
  const step = TOUR_STEPS[tourStepIndex];
  const el = step ? document.querySelector(step.target) : null;
  if (!el) { ring.style.display = 'none'; return; }
  ring.style.display = '';
  // Bring the target into view (each screen scrolls its own container);
  // getBoundingClientRect afterwards is viewport-relative, like the
  // fixed overlay, so the ring lands exactly on the target.
  if (el.scrollIntoView) el.scrollIntoView({ block: 'center' });
  const r = el.getBoundingClientRect();
  const pad = 8;
  ring.style.left = `${Math.max(8, r.left - pad)}px`;
  ring.style.top = `${Math.max(8, r.top - pad)}px`;
  ring.style.width = `${r.width + pad * 2}px`;
  ring.style.height = `${r.height + pad * 2}px`;
  ring.dataset.tourTarget = step.target;
}

function goTourStep(i) {
  tourStepIndex = i;
  const step = TOUR_STEPS[i];
  const overlay = document.getElementById('tour-overlay');
  if (!overlay || !step) return;
  overlay.classList.remove('hidden');
  tourOwnNav = true;
  showScreen(step.screen);
  tourOwnNav = false;
  document.getElementById('tour-text').textContent = step.text;
  document.getElementById('tour-step-label').textContent = `${faNum(i + 1)} از ${faNum(TOUR_STEPS.length)}`;
  document.querySelectorAll('#tour-dots .tour-dot').forEach((d, di) => {
    d.className = `tour-dot w-2 h-2 rounded-full ${di === i ? 'bg-[var(--mv-primary-container)]' : 'bg-surface-container-highest'}`;
  });
  document.getElementById('tour-next').textContent = i === TOUR_STEPS.length - 1 ? 'تمام' : 'بعدی';
  positionTourRing();
}

/* True while the first-run tour is owed: it started (first login /
   restored session / replay) and has not been finished (تمام) or
   skipped (رد کردن) yet. */
let tourOwed = false;

function startTour() {
  // TOUR FIX (2026-12-09): the tour is OWED until it is finished or
  // skipped. hideTourOverlay only hides it (navigation, palette) — the
  // showing is still owed, so coming back home re-shows it (showScreen)
  // instead of losing the once-after-login showing for the session.
  tourOwed = true;
  // A dialog that is already showing (restored session: the inbox
  // refresh lands before the splash timeout starts the tour) would sit
  // above the tour (z-[110]) and hide it completely. Park it: the tour
  // owns the screen now, and finishTour re-checks, so the dialog comes
  // back right after the tour ends instead of covering it.
  hideDialogMessage();
  goTourStep(0);
}

/* Hide the tour overlay WITHOUT marking the tour done: the user walked
   away (navigated, opened the palette), so the overlay must stop
   blocking — but the tour still owes its once-after-login showing, which
   only an explicit تمام / رد کردن / dim tap completes (finishTour). */
function hideTourOverlay() {
  tourStepIndex = -1;
  const overlay = document.getElementById('tour-overlay');
  if (overlay) overlay.classList.add('hidden');
}

function finishTour() {
  tourStepIndex = -1;
  tourOwed = false;
  try { localStorage.setItem('meta-vpn-tour-done', '1'); } catch (e) { /* ignore */ }
  document.getElementById('tour-overlay').classList.add('hidden');
  // A dialog that waited out the tour (checkPendingDialog defers while
  // the tour is open) appears now, instead of having covered the tour.
  checkPendingDialog();
}

function nextTourStep() {
  if (tourStepIndex === TOUR_STEPS.length - 1) finishTour();
  else goTourStep(tourStepIndex + 1);
}

/* ---------- home: connect flow (SIMULATED — see header note) ---------- */
const HOME_COPY = {
  disconnected: {
    pillDot: 'bg-slate-500', pillText: 'آماده اتصال', pillClass: 'text-[#3d4a42] dark:text-slate-300',
    title: 'غیرفعال', titleClass: 'text-[#131e1a] dark:text-white',
    subtitle: '', buttonLabel: 'لمس برای اتصال',
  },
  connecting: {
    pillDot: 'bg-[#d99b26]', pillText: 'در حال اتصال...', pillClass: 'text-tertiary',
    title: 'در حال اتصال...', titleClass: 'text-[var(--mv-primary)]',
    subtitle: 'در حال برقراری تونل امن...', buttonLabel: 'در حال اتصال...',
  },
  connected: {
    pillDot: 'bg-[var(--mv-primary)]', pillText: 'متصل', pillClass: 'text-[var(--mv-primary)]',
    title: 'متصل', titleClass: 'text-[var(--mv-primary)]',
    subtitle: 'تونل امن و رمزنگاری‌شده فعال است', buttonLabel: 'متصل',
  },
};

function renderHome() {
  const copy = HOME_COPY[state.homeState];
  const pill = document.getElementById('home-pill');
  const dot = document.getElementById('home-pill-dot');
  const pillText = document.getElementById('home-pill-text');
  const title = document.getElementById('home-title');
  const subtitle = document.getElementById('home-subtitle');
  const btn = document.getElementById('power-btn');
  const icon = document.getElementById('power-icon');
  const label = document.getElementById('power-label');
  const arc = document.getElementById('power-arc');
  const rings = document.getElementById('power-rings');
  if (!pill) return;

  dot.className = `w-2 h-2 rounded-full ${copy.pillDot}`;
  pillText.textContent = copy.pillText;
  pillText.className = `font-label-md text-[13px] font-medium ${copy.pillClass}`;
  title.textContent = copy.title;
  title.className = `font-headline-md text-[22px] font-bold ${copy.titleClass}`;
  subtitle.textContent = copy.subtitle;

  // Button + icon per state (light + dark handled by .mv-btn-* in styles.css)
  btn.classList.remove('mv-btn-disconnected', 'mv-btn-connecting', 'mv-btn-connected');
  icon.classList.remove('mv-icon-glow', 'mv-spinner');
  arc.classList.add('hidden');
  // WISH 10 — rings ripple outward while connected, wave in amber while connecting.
  rings.classList.toggle('mv-rippling', state.homeState === 'connected');
  rings.classList.toggle('mv-waving', state.homeState === 'connecting');
  if (state.homeState === 'disconnected') {
    btn.classList.add('mv-btn-disconnected');
    icon.className = 'material-symbols-outlined text-[44px] text-[#6c7a72] dark:text-slate-400 group-hover:text-[var(--mv-primary)] transition-colors duration-200';
  } else if (state.homeState === 'connecting') {
    btn.classList.add('mv-btn-connecting');
    icon.className = 'material-symbols-outlined text-[44px] text-[#d99b26]';
    arc.classList.remove('hidden');
    arc.classList.add('mv-spinner');
    icon.classList.add('mv-icon-glow');
  } else {
    btn.classList.add('mv-btn-connected');
    icon.className = 'material-symbols-outlined text-[44px] text-white dark:text-[#0f1715]';
    icon.classList.add('mv-icon-glow');
  }
  label.textContent = copy.buttonLabel;
  label.className = state.homeState === 'connected'
    ? 'text-[11px] font-semibold text-white dark:text-[#0f1715] mt-1'
    : 'text-[11px] font-medium text-[#6c7a72] dark:text-slate-400 mt-1 group-hover:text-[#3d4a42] dark:group-hover:text-slate-200';

  renderHomeServerCard();
  updateTimerLabel();
}

function updateTimerLabel() {
  const el = document.getElementById('home-timer');
  if (el) el.textContent = formatTimer(state.connectedSeconds);
}

function renderHomeServerCard() {
  const nameEl = document.getElementById('home-server-name');
  const codeEl = document.getElementById('home-server-code');
  const pingEl = document.getElementById('home-server-ping');
  const pingWrap = document.getElementById('home-server-ping-wrap');
  const chipEl = document.getElementById('home-server-chip');
  const subEl = document.getElementById('home-server-sub');
  if (!nameEl) return;
  const server = SERVERS.find((s) => s.id === state.selectedServerId);
  if (!server) {
    // Honest empty state: no upstream accounts yet, so no servers at all.
    nameEl.textContent = 'سروری در دسترس نیست';
    codeEl.textContent = '—';
    if (pingEl) pingEl.textContent = '';
    if (pingWrap) pingWrap.classList.add('hidden');
    if (chipEl) chipEl.textContent = '';
    if (subEl) subEl.textContent = 'هنوز سروری از سمت متا اضافه نشده است';
    return;
  }
  const country = countryOf(server);
  nameEl.textContent = `${country.name} – ${server.city.replace(/ ۰\d$/, '')}`;
  // The chip shows the country flag. (It used to show country.id — fine
  // when ids were 'de'/'nl', but the live panel sends numeric group ids
  // like 88001, which rendered as a bare number on the card.)
  codeEl.textContent = country.flag || '🌐';
  // Suggested chip: the selected server is the panel's suggestion, or
  // the user's own pick. (The old «هوشمند (کمترین تأخیر)» claimed a
  // measured lowest latency the app never measured.)
  if (chipEl) chipEl.textContent = server.id === state.suggestedServerId ? 'پیشنهادی متا' : 'انتخاب شما';
  // The chip shows the measured latency (ms) once a real probe has
  // run for the selected server, or the live up/down speed while
  // connected (renderSpeed owns the text then). While nothing has been
  // measured the chip stays hidden — never a fake number.
  const pingMs = state.pingByServer[server.id];
  if (pingWrap) pingWrap.classList.toggle('hidden',
    state.homeState !== 'connected' && pingMs == null);
  if (pingEl && state.homeState !== 'connected') {
    pingEl.textContent = pingMs != null ? `${faNum(pingMs)}ms` : '';
  }
  if (subEl) subEl.textContent = 'تونل مستقیم ابری';
}

/* Real connect — /connect returns the (encrypted) config in `info`, and
   when the native tunnel is present the blob goes straight to it
   (decryption + protocol translation happen in native code). In the web
   preview there is no native plugin, so the app stays honestly
   disconnected. The connected state + timer only become reachable through
   the native bridge. */
async function startConnect() {
  if (state.homeState !== 'disconnected') return;
  if (SERVERS.length === 0) {
    showToast('سروری برای اتصال در دسترس نیست');
    return;
  }
  state.homeState = 'connecting';
  renderHome();
  try {
    const res = await apiConnect(state.selectedServerId);
    if (!res || !res.info) {
      state.homeState = 'disconnected';
      renderHome();
      showToast('سروری برای اتصال در دسترس نیست');
      return;
    }
    state.lastConfig = res.info;
    try { localStorage.setItem('meta-vpn-last-server', state.selectedServerId); } catch (e) { /* ignore */ }
    if (!Tunnel.available) {
      // Web preview: config received, but no native tunnel to run it.
      state.homeState = 'disconnected';
      renderHome();
      showToast('تنظیمات اتصال دریافت شد؛ تونل فقط در اپ اندروید کار می‌کند');
      return;
    }
    const server = SERVERS.find((s) => s.id === state.selectedServerId);
    const s = Tunnel.settings();
    try { localStorage.setItem('meta-vpn-was-connected', '1'); } catch (e) { /* ignore */ }
    await Tunnel.connect({
      config: res.info,
      serverName: server ? `${countryOf(server)?.name || ''} – ${server.city}` : '',
      serverId: String(state.selectedServerId),
      token: api.token || '',
      adblock: s.adblock, directIr: s.directIr, killSwitch: s.killSwitch, autoConnect: s.autoConnect,
    });
    setConnected();
    // Measure the connected server's latency with the same blob —
    // no second /connect call.
    measurePing(state.selectedServerId, res.info);
  } catch (e) {
    state.homeState = 'disconnected';
    renderHome();
    if (e && e.code === 'vpn_permission_required') {
      showToast('برای اتصال، اجازهٔ VPN را در پنجرهٔ سیستم تأیید کنید');
    } else if (e && e.code === 'network') {
      showToast('به سرور متصل نشد؛ اینترنت را بررسی کنید');
    } else if (e && e.code === 'no_native') {
      showToast('تنظیمات اتصال دریافت شد؛ تونل فقط در اپ اندروید کار می‌کند');
    } else {
      showToast(e && e.message ? e.message : 'اتصال ناموفق بود؛ دوباره تلاش کنید');
    }
  }
}

/* Real ping — TCP connect time to the selected server's proxy
   host:port, measured natively from the /connect blob (the host:port
   lives only in that encrypted blob; the server list carries no
   address). One probe per server per 60 s, only on select/connect —
   never a loop, never a fake number: a failed probe leaves the ping
   hidden. In the web preview there is no native plugin, so nothing is
   ever shown. */
async function measurePing(serverId, configOverride) {
  if (!Tunnel.available || !serverId) return;
  const now = Date.now();
  if (state.pingAt[serverId] && now - state.pingAt[serverId] < 60_000) return;
  state.pingAt[serverId] = now; // reserve the slot so a concurrent call skips
  try {
    let config = configOverride;
    if (!config) {
      const res = await apiConnect(serverId);
      if (!res || !res.info) { delete state.pingAt[serverId]; return; }
      config = res.info;
    }
    const r = await Tunnel.pingConfig(config);
    if (r && typeof r.ms === 'number') {
      state.pingByServer[serverId] = Math.round(r.ms);
      renderHome();
      renderServers();
    } else {
      delete state.pingAt[serverId];
    }
  } catch (e) { delete state.pingAt[serverId]; /* probe failed — leave hidden */ }
}

/* Connected: the 1 s interval ticks the timer and polls native status for
   the live speed readout + the server's fresh remaining GB (the tunnel
   reports usage deltas to the panel itself, so metering survives the UI
   being closed; remainingGb arrives with each report's auth_user). */
function setConnected() {
  state.homeState = 'connected';
  state.connectedSeconds = 0;
  state.liveSpeed = { down: 0, up: 0 };
  renderHome();
  if (state.timerId) clearInterval(state.timerId);
  state.timerId = setInterval(() => {
    state.connectedSeconds += 1;
    updateTimerLabel();
    Tunnel.getStatus().then((st) => { if (st) applyTunnelStatus(st); }).catch(() => { /* keep timer */ });
  }, 1000);
  Tunnel.onStatus((st) => { if (st) applyTunnelStatus(st); });
}

function applyTunnelStatus(st) {
  if (!st) return;
  state.liveSpeed = { down: st.downlinkRate || 0, up: st.uplinkRate || 0 };
  if (st.state === 'error' || st.state === 'disconnected') {
    // The tunnel died unexpectedly (with kill-switch on, the native side
    // holds the TUN blocked until the user reconnects or turns it off).
    if (state.homeState === 'connected') {
      clearInterval(state.timerId);
      state.timerId = null;
      state.homeState = 'disconnected';
      state.connectedSeconds = 0;
      state.liveSpeed = { down: 0, up: 0 };
      renderHome();
      showToast(st.error || 'اتصال قطع شد');
    }
    return;
  }
  if (st.remainingGb != null && state.profile && !state.profile.is_unlimited) {
    state.profile.remaining_gb = st.remainingGb;
    if (state.profile.total_quota_gb != null) {
      state.profile.used_gb = Math.max(0, Math.round((state.profile.total_quota_gb - st.remainingGb) * 10000) / 10000);
    }
    renderProfile();
  }
  renderSpeed();
}

/* Live up/down readout in the server card's speed chip (connected only). */
function renderSpeed() {
  const pingEl = document.getElementById('home-server-ping');
  if (!pingEl || state.homeState !== 'connected') return;
  pingEl.textContent = `↓ ${formatSpeed(state.liveSpeed.down)}  ↑ ${formatSpeed(state.liveSpeed.up)}`;
}

/* ---------- split tunneling (real, 2026-12-09) ----------
   The bypass list lives per-device only (localStorage mirror + native
   prefs, which the service reads at TUN establish time) — no panel
   change. Checking an app applies on the next connect; if the tunnel
   is up, the native service rebuilds the TUN with the new list
   (reconnect, same server/config). */
let splitApps = [];    // [{package, label}] from the native PackageManager
let splitBypass = [];  // package names chosen by the user

function splitBypassStored() {
  try {
    const raw = localStorage.getItem('meta-vpn-split-bypass');
    const parsed = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? parsed.filter((p) => typeof p === 'string') : [];
  } catch (e) { return []; }
}

function updateSplitRow() {
  const sub = document.getElementById('split-tunneling-sub');
  if (!sub) return;
  const n = splitBypass.length;
  sub.textContent = n === 0
    ? 'دور زدن فیلترشکن برای اپ‌های بانکی و ایرانی (.ir)'
    : `دور زدن فیلترشکن برای اپ‌های بانکی و ایرانی (.ir) • ${faNum(n)} اپ انتخاب شده`;
}

async function openSplitTunneling() {
  showScreen('split');
  splitBypass = splitBypassStored();
  const emptyEl = document.getElementById('split-empty');
  const listEl = document.getElementById('split-list');
  if (!Tunnel.available) {
    // Web preview: no PackageManager — say so honestly, no fake list.
    if (emptyEl) {
      emptyEl.classList.remove('hidden');
      emptyEl.textContent = 'لیست اپ‌های نصب‌شده فقط در اپ اندروید در دسترس است.';
    }
    if (listEl) listEl.innerHTML = '';
    return;
  }
  if (emptyEl) emptyEl.classList.add('hidden');
  try {
    const r = await Tunnel.getInstalledApps();
    splitApps = (r && r.apps) || [];
    renderSplitList();
  } catch (e) {
    if (emptyEl) {
      emptyEl.classList.remove('hidden');
      emptyEl.textContent = 'دریافت لیست اپ‌ها ممکن نشد؛ دوباره تلاش کنید.';
    }
  }
}

function renderSplitList() {
  const listEl = document.getElementById('split-list');
  if (!listEl) return;
  const q = ((document.getElementById('split-search') || {}).value || '').trim().toLowerCase();
  const apps = splitApps.filter((a) => !q
    || a.label.toLowerCase().includes(q) || a.package.toLowerCase().includes(q));
  if (apps.length === 0) {
    listEl.innerHTML = '<p class="text-center text-[12px] text-on-surface-variant py-6">اپی با این مشخصات یافت نشد</p>';
    return;
  }
  listEl.innerHTML = apps.map((a) => {
    const on = splitBypass.includes(a.package);
    return `<label class="w-full flex items-center justify-between gap-2 p-3 rounded-xl border bg-white dark:bg-[#111e1a] border-[#bbcac0]/50 dark:border-white/[0.08] cursor-pointer">
      <span class="flex items-center gap-3 min-w-0">
        <span class="flex flex-col min-w-0 text-right">
          <span class="font-semibold text-[14px] text-on-surface truncate">${escapeHtml(a.label)}</span>
          <span class="text-[11px] text-on-surface-variant truncate" dir="ltr">${escapeHtml(a.package)}</span>
        </span>
      </span>
      <input type="checkbox" data-split-app="${escapeHtml(a.package)}" ${on ? 'checked' : ''} class="w-5 h-5 accent-[var(--mv-primary)] shrink-0">
    </label>`;
  }).join('');
}

async function onSplitToggle(pkg, on) {
  splitBypass = splitBypassStored();
  if (on && !splitBypass.includes(pkg)) splitBypass.push(pkg);
  if (!on) splitBypass = splitBypass.filter((p) => p !== pkg);
  try { localStorage.setItem('meta-vpn-split-bypass', JSON.stringify(splitBypass)); } catch (e) { /* ignore */ }
  updateSplitRow();
  try {
    const r = await Tunnel.setSplitBypass(splitBypass);
    if (r && r.reconnecting) showToast('در حال اعمال — اتصال دوباره برقرار می‌شود');
  } catch (e) { /* stored locally; applies at the next connect */ }
}

/* ---------- auto-connect (native app only) ----------
   After a fresh login or a restored session, if auto-connect is on and the
   app was connected when it last closed, reconnect to the last server
   (or the first available one). Runs once per app start. */
let _autoConnectTried = false;
function maybeAutoConnect() {
  if (_autoConnectTried || !Tunnel.available || !state.loggedIn) return;
  _autoConnectTried = true;
  const s = Tunnel.settings();
  let wasConnected = false;
  try { wasConnected = localStorage.getItem('meta-vpn-was-connected') === '1'; } catch (e) { /* ignore */ }
  if (!s.autoConnect || !wasConnected || SERVERS.length === 0) return;
  let lastId = null;
  try { lastId = localStorage.getItem('meta-vpn-last-server'); } catch (e) { /* ignore */ }
  const target = SERVERS.find((x) => String(x.id) === String(lastId)) || getSuggestedServer();
  if (target) connectToServer(target.id);
}

function disconnect() {
  clearTimeout(state.connectTimeoutId);
  clearInterval(state.timerId);
  state.timerId = null;
  state.connectedSeconds = 0;
  state.liveSpeed = { down: 0, up: 0 };
  try { localStorage.setItem('meta-vpn-was-connected', '0'); } catch (e) { /* ignore */ }
  const wasConnected = state.homeState !== 'disconnected';
  state.homeState = 'disconnected';
  renderHome();
  // State flips synchronously so a server switch can startConnect at once;
  // the native teardown runs in the background.
  if (wasConnected && Tunnel.available) {
    Tunnel.disconnect().catch(() => { /* best effort */ });
  }
}

function onPowerButton() {
  if (state.homeState === 'disconnected') startConnect();
  else if (state.homeState === 'connected') disconnect();
  // taps while connecting are ignored
}

/* ---------- profile (real panel account — /auth/user) ---------- */
function renderProfile() {
  const nameEl = document.getElementById('profile-username');
  const initialEl = document.getElementById('profile-initial');
  const chip = document.getElementById('profile-status-chip');
  const planText = document.getElementById('profile-plan-text');
  const usageEl = document.getElementById('profile-usage');
  const devicesEl = document.getElementById('profile-devices');
  const serverEl = document.getElementById('profile-server');
  const noteEl = document.getElementById('profile-note');
  if (!nameEl) return;
  const p = state.profile;
  const guest = !state.loggedIn || !state.identity;
  const identity = state.identity || '';
  nameEl.textContent = guest ? 'مهمان' : identity;
  if (initialEl) initialEl.textContent = guest ? 'م' : (identity.trim().charAt(0) || 'م');
  if (chip) chip.textContent = guest ? 'مهمان' : (p && p.plan_type ? p.plan_type : 'وارد شده‌اید');
  if (planText) {
    // Unlimited plan (is_unlimited from the panel, or null quota/remaining
    // from an older panel): show نامحدود — never a 0 GB cap or a false
    // "used up" state. The usage box below («مصرف این دوره») still shows
    // the real used GB, which is consumption, not a cap.
    const unlimited = !!(p && (p.is_unlimited === true || (p.total_quota_gb == null && p.remaining_gb == null)));
    planText.textContent = guest
      ? 'هنوز اشتراکی ثبت نشده است'
      : (p ? (unlimited
        ? `${p.plan_type || ''} — نامحدود، ${faNum(p.remaining_days ?? 0)} روز مانده`
        : `${p.plan_type || ''} — ${faNum(p.remaining_gb ?? 0)} گیگابایت، ${faNum(p.remaining_days ?? 0)} روز مانده`)
      : 'اشتراک شما پس از اتصال به سرور متا فعال می‌شود');
  }
  if (usageEl) usageEl.textContent = guest ? '—' : `${faNum(p ? (p.used_gb ?? 0) : 0)} گیگابایت`;
  if (devicesEl) {
    devicesEl.textContent = guest
      ? '—'
      : `${faNum(p ? (p.active_devices ?? 0) : 0)} از ${faNum(p ? (p.max_devices ?? 0) : 0)}`;
  }
  if (serverEl) {
    const server = SERVERS.find((s) => s.id === state.selectedServerId);
    serverEl.textContent = server ? `${countryOf(server).name}` : '—';
  }
  if (noteEl) noteEl.classList.toggle('hidden', !guest);
  renderPlanElements();
  renderSettingsDevices();
}

/* ---------- settings: real devices (2026-12-09 audit) ----------
   The panel's /auth/user gives COUNTS only (active_devices / max_devices)
   — no per-device list, no model names, no last-seen times. So the
   Settings devices section shows exactly that: the real counts, this
   device (its own stored device id, first 8 chars), and — when the count
   says so — how many OTHER devices are active, without inventing names,
   models or activity times for them. The old static Samsung/Xiaomi cards
   were demo data; a per-device list + remote logout need a panel
   endpoint that does not exist yet. */
function renderSettingsDevices() {
  const badge = document.getElementById('settings-devices-badge');
  const cap = document.getElementById('settings-devices-cap');
  const list = document.getElementById('settings-devices-list');
  if (!badge || !cap || !list) return;
  const p = state.profile;
  const guest = !state.loggedIn || !p;
  if (guest) {
    badge.textContent = '—';
    cap.textContent = '—';
    list.innerHTML = '<p class="text-[12px] text-on-surface-variant text-center py-2">پس از ورود، دستگاه‌های فعال شما اینجا نمایش داده می‌شوند</p>';
    return;
  }
  const active = p.active_devices ?? 0;
  const max = p.max_devices ?? 0;
  badge.textContent = `${faNum(active)} از ${faNum(max)} دستگاه مجاز`;
  cap.textContent = `سقف مجاز: ${faNum(max)} دستگاه`;
  const shortId = escapeHtml(String(api.getDeviceId() || '').slice(0, 8));
  let html = `
    <div class="flex items-center justify-between p-3 rounded-lg bg-surface-container-low border border-primary/20">
      <div class="flex items-center gap-2 min-w-0">
        <div class="w-9 h-9 rounded-full bg-primary/10 text-primary flex items-center justify-center shrink-0">
          <span class="material-symbols-outlined text-[20px]">phone_android</span>
        </div>
        <div class="flex flex-col min-w-0">
          <div class="flex items-center gap-1.5">
            <span class="font-title-md text-[14px] font-bold text-on-surface">این دستگاه</span>
            <span class="font-label-sm text-[11px] px-1.5 py-0.5 rounded bg-secondary-container text-on-secondary-container font-semibold" dir="ltr">${shortId}</span>
          </div>
          <div class="flex items-center gap-1 mt-0.5">
            <span class="w-1.5 h-1.5 rounded-full bg-primary-container animate-pulse"></span>
            <span class="font-label-sm text-[11px] text-primary font-medium">هم‌اکنون فعال است</span>
          </div>
        </div>
      </div>
      <span class="flex items-center gap-2 shrink-0">
        <span class="material-symbols-outlined text-[18px] text-primary">verified_user</span>
        <button data-device-logout type="button" class="px-2.5 py-1 rounded-lg bg-error-container text-on-error-container font-label-sm text-[11px] font-semibold hover:opacity-90 transition-all flex items-center gap-1 shrink-0">
          <span class="material-symbols-outlined text-[14px]">logout</span><span>خروج از این دستگاه</span>
        </button>
      </span>
    </div>`;
  const others = Math.max(0, active - 1);
  if (others > 0) {
    html += `
    <div class="flex items-center justify-between p-3 rounded-lg bg-surface-container-lowest border border-surface-container">
      <div class="flex items-center gap-2 min-w-0">
        <div class="w-9 h-9 rounded-full bg-surface-container text-on-surface-variant flex items-center justify-center shrink-0">
          <span class="material-symbols-outlined text-[20px]">smartphone</span>
        </div>
        <div class="flex flex-col min-w-0">
          <span class="font-title-md text-[14px] font-semibold text-on-surface">${faNum(others)} دستگاه دیگر</span>
          <span class="font-label-sm text-[11px] text-on-surface-variant mt-0.5">جزئیات دستگاه‌های دیگر هنوز از سمت سرور در دسترس نیست</span>
        </div>
      </div>
    </div>`;
  }
  list.innerHTML = html;
}

/* ---------- plan-type elements (owner orders 2026-12-09) ---------- */
/* The plan TYPE shows ONLY in the account section («حساب کاربری» /
   Profile) — the owner decided it does not belong on Home
   («حساب کاربری تر اصلی خوب نیس», 02:38 Tehran). A GB plan shows the
   real remaining volume + a usage bar (driven by state.profile, updated
   live by the tunnel's remainingGb via applyTunnelStatus → renderProfile);
   an unlimited plan shows نامحدود and never a GB number or a fake cap.
   Source of truth: state.profile.is_unlimited (panel flag) with the
   null-quota fallback for older panels. */
function profileIsUnlimited(p) {
  return !!(p && (p.is_unlimited === true || (p.total_quota_gb == null && p.remaining_gb == null)));
}
function renderPlanElements() {
  const p = state.profile;
  const shown = state.loggedIn && !!p;
  const pWrap = document.getElementById('profile-usage-bar-wrap');
  if (pWrap) {
    pWrap.classList.toggle('hidden', !shown);
    if (shown) {
      const unlimited = profileIsUnlimited(p);
      const track = document.getElementById('profile-usage-bar-track');
      const bar = document.getElementById('profile-usage-bar');
      const text = document.getElementById('profile-usage-text');
      if (track) track.classList.toggle('hidden', unlimited);
      if (unlimited) {
        if (bar) bar.style.width = '0%';
        if (text) text.textContent = 'نامحدود';
      } else {
        const quota = p.total_quota_gb ?? 0;
        const used = p.used_gb ?? 0;
        if (bar && quota > 0) bar.style.width = `${Math.min(100, Math.max(0, (used / quota) * 100))}%`;
        if (text) text.textContent = `${faNum(used)} از ${faNum(quota)} گیگابایت مصرف شده`;
      }
    }
  }
}

/* ---------- login (real panel login — POST /auth/login, JWT) ---------- */
function showLoginError(message) {
  const el = document.getElementById('login-error');
  if (!el) return;
  if (message) { el.textContent = message; el.classList.remove('hidden'); }
  else el.classList.add('hidden');
}
function showForceLoginBtn(show) {
  const btn = document.getElementById('login-force-btn');
  if (btn) btn.classList.toggle('hidden', !show);
}

async function loginSuccess(identity, profile) {
  state.loggedIn = true;
  state.identity = identity || '';
  state.profile = profile || null;
  try {
    localStorage.setItem('meta-vpn-identity', state.identity);
  } catch (e) { /* storage unavailable */ }
  renderProfile();
  // Maintenance first (blocking, no bypass), then the forced-update
  // check — both AFTER auth, BEFORE the main UI.
  if (await checkMaintenanceMode()) {
    showScreen('home');
    return;
  }
  // Forced update is checked AFTER auth, BEFORE the main UI: a forced
  // screen stops here (the overlay sits above everything); otherwise the
  // normal post-login refresh runs.
  const update = await checkForcedUpdate();
  if (update === 'forced') {
    showScreen('home');
    return;
  }
  showScreen('home');
  showToast('خوش آمدید!');
  // Server settings sync runs BEFORE the server refresh / auto-connect:
  // maybeAutoConnect must read the server's auto_connect, not a stale
  // local value (a local true + server false used to auto-connect
  // against the panel's wish — race fixed 2026-12-09). If the panel
  // cannot be reached here, keep the local settings and say so honestly
  // instead of silently pretending the sync worked.
  const settingsSynced = await syncSettingsFromServer();
  if (!settingsSynced) showToast('تنظیمات سرور در دسترس نبود؛ تنظیمات ذخیره‌شده روی دستگاه استفاده شد');
  // Refresh live data now that we have a token.
  refreshServers().then(() => maybeAutoConnect()).catch(() => { /* toast comes from the caller */ });
  refreshNotifications().catch(() => { /* inbox stays empty until opened */ });
  refreshAds().catch(() => { /* ad slots stay hidden until the panel answers */ });
  FcmPush.register().catch(() => { /* no push on web; inbox polling still works */ });
  // WISH 30 — the tour runs once, right after the first successful login.
  if (!isTourDone()) startTour();
}

async function logout() {
  await apiLogout();
  state.loggedIn = false;
  state.identity = '';
  state.profile = null;
  state.notifications = [];
  state.unreadCount = 0;
  state.ads = { home: null, servers: null };
  state.bannerOverrideId = null;
  state.homeBannerId = null;
  hideDialogMessage();
  renderAdSlots();
  renderHomeBanner();
  FcmPush.reset();
  try {
    localStorage.removeItem('meta-vpn-identity');
  } catch (e) { /* storage unavailable */ }
  renderProfile();
  renderMessages();
  showScreen('login');
  showToast('از حساب خارج شدید');
}

/* ---------- change password (real: POST /profile/change-password) ---------- */
function showChangePasswordError(message) {
  const el = document.getElementById('change-password-error');
  if (!el) return;
  if (message) { el.textContent = message; el.classList.remove('hidden'); }
  else el.classList.add('hidden');
}
function openChangePassword() {
  const cur = document.getElementById('change-password-current');
  const nw = document.getElementById('change-password-new');
  const conf = document.getElementById('change-password-confirm');
  if (cur) cur.value = '';
  if (nw) nw.value = '';
  if (conf) conf.value = '';
  showChangePasswordError(null);
  showScreen('change-password');
}
async function submitChangePassword() {
  const cur = document.getElementById('change-password-current');
  const nw = document.getElementById('change-password-new');
  const conf = document.getElementById('change-password-confirm');
  const submit = document.getElementById('change-password-submit');
  const current = (cur.value || '').trim();
  const next = (nw.value || '').trim();
  const confirm = (conf.value || '').trim();
  if (!current || !next || !confirm) { showChangePasswordError('هر سه فیلد را کامل کنید'); return; }
  if (next.length < 4) { showChangePasswordError('رمز عبور جدید باید حداقل ۴ کاراکتر باشد'); return; }
  if (next !== confirm) { showChangePasswordError('تکرار رمز عبور با رمز جدید یکی نیست'); return; }
  showChangePasswordError(null);
  if (submit) { submit.disabled = true; submit.textContent = 'در حال تغییر...'; }
  try {
    await apiChangePassword(current, next);
    if (cur) cur.value = '';
    if (nw) nw.value = '';
    if (conf) conf.value = '';
    showScreen('profile');
    showToast('رمز عبور با موفقیت تغییر کرد');
  } catch (e) {
    if (e.code === 'auth_failed') showChangePasswordError('رمز عبور فعلی اشتباه است');
    else if (e.code === 'validation_error') showChangePasswordError(e.message || 'رمز عبور جدید باید حداقل ۴ کاراکتر باشد');
    else if (e.code === 'network') showChangePasswordError('به سرور متصل نشد؛ اینترنت را بررسی کنید');
    else showChangePasswordError(e.message || 'تغییر رمز عبور ناموفق بود');
  } finally {
    if (submit) { submit.disabled = false; submit.textContent = 'تغییر رمز عبور'; }
  }
}

/* ---------- notifications inbox (WISH 31 — real panel notifications) ---------- */
/* GET /api/v2/notifications returns { notifications: [{ id, title, body,
   type, created_at ("YYYY-MM-DD HH:MM:SS"), read }], unread_count } —
   broadcast rows + rows targeted to this user, newest first. Read state
   lives on the server: tapping an item POSTs /api/v2/notifications/:id/read.
   The legacy GET /messages (announcements) is still available via
   apiFetchMessages below, but the inbox no longer uses it. */
function formatNotificationDate(createdAt) {
  const s = String(createdAt || '').trim();
  if (!s) return '';
  const parts = s.split(' ');
  const date = parts[0] || '';
  const time = (parts[1] || '').slice(0, 5);
  return toFa(time ? `${date} ${time}` : date);
}
async function refreshNotifications() {
  if (!state.loggedIn) return false;
  try {
    const { notifications, unreadCount } = await apiFetchNotifications();
    state.notifications = notifications.map((n) => ({
      id: n.id,
      title: (n.title || '').trim() || 'پیام سرور',
      body: n.body || '',
      type: n.type || 'info',
      // Dialog/banner/ads batch (2026-12-09): kind + the four action
      // fields travel with every item; unknown kinds fall back to info.
      kind: ['info', 'dialog', 'banner'].includes(n.kind) ? n.kind : 'info',
      button_text: typeof n.button_text === 'string' ? n.button_text : '',
      button_action: typeof n.button_action === 'string' ? n.button_action : 'dismiss',
      action_url: typeof n.action_url === 'string' ? n.action_url : '',
      action_label: typeof n.action_label === 'string' ? n.action_label : '',
      date: formatNotificationDate(n.created_at),
      read: !!n.read,
    }));
    state.unreadCount = unreadCount != null
      ? unreadCount
      : state.notifications.filter((n) => !n.read).length;
    renderMessages();
    renderHomeBanner();
    checkPendingDialog();
    return true;
  } catch (e) {
    return false;
  }
}
async function markNotificationRead(id) {
  const item = (state.notifications || []).find((n) => String(n.id) === String(id));
  if (!item || item.read) return;
  // Optimistic: clear the dot + badge at once, revert if the POST fails.
  item.read = true;
  state.unreadCount = Math.max(0, state.unreadCount - 1);
  renderMessages();
  try {
    await apiMarkNotificationRead(id);
  } catch (e) {
    item.read = false;
    state.unreadCount += 1;
    renderMessages();
  }
}

function escapeHtml(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

function renderMessages() {
  const list = document.getElementById('messages-list');
  const empty = document.getElementById('messages-empty');
  const badge = document.getElementById('messages-unread-badge');
  const pushNote = document.getElementById('messages-push-note');
  const pushNoteText = document.getElementById('messages-push-note-text');
  if (!list || !empty) return;
  const msgs = state.notifications || [];
  const unread = state.unreadCount;
  if (badge) {
    badge.textContent = faNum(unread);
    badge.classList.toggle('hidden', unread === 0);
    badge.classList.toggle('flex', unread > 0);
  }
  // Push status (native only): denied/failed registration is shown
  // honestly with a retry — the web preview never shows this (no
  // plugin → the inbox itself is the delivery path).
  if (pushNote) {
    const showNote = FcmPush.available && (FcmPush.status === 'denied' || FcmPush.status === 'failed');
    pushNote.classList.toggle('hidden', !showNote);
    pushNote.classList.toggle('flex', !!showNote);
    if (showNote && pushNoteText) {
      pushNoteText.textContent = FcmPush.status === 'denied'
        ? 'اعلان‌های فوری خاموش است — دسترسی اعلان را در تنظیمات گوشی فعال کنید؛ پیام‌ها با باز کردن برنامه به‌روز می‌شوند.'
        : 'ثبت اعلان‌های فوری ناموفق بود؛ پیام‌ها با باز کردن برنامه به‌روز می‌شوند.';
    }
  }
  if (msgs.length === 0) {
    list.innerHTML = '';
    empty.classList.remove('hidden');
    return;
  }
  empty.classList.add('hidden');
  list.innerHTML = msgs.map((m) => {
    // Kind badge (پیام / دیالوگ / بنر) + the dialog button text or the
    // banner action label when the panel sent one — so a dialog/banner
    // is recognisable in the inbox before it is opened.
    const kindLabel = NOTIFICATION_KIND_LABELS[m.kind] || 'پیام';
    const actionLabel = m.kind === 'dialog'
      ? (m.button_text || '').trim()
      : (m.kind === 'banner' ? (m.action_label || '').trim() : '');
    return `
    <article data-notification-id="${escapeHtml(m.id)}" data-notification-kind="${escapeHtml(m.kind)}" class="bg-surface-container-lowest rounded-2xl border border-outline-variant/60 shadow-sm p-3.5 flex flex-col gap-1.5 cursor-pointer active:scale-[0.99] transition-transform">
      <div class="flex items-center justify-between gap-2">
        <span class="flex items-center gap-2 min-w-0">
          ${m.read ? '' : '<span class="mv-unread-dot w-2 h-2 rounded-full bg-[var(--mv-primary-container)] shrink-0" aria-label="خوانده نشده"></span>'}
          <span class="font-semibold text-[14px] text-on-surface truncate">${escapeHtml(m.title || 'پیام سرور')}</span>
        </span>
        <span class="flex items-center gap-2 shrink-0">
          <span class="text-[10px] font-semibold px-2 py-0.5 rounded-full bg-[var(--mv-primary-container)]/15 text-[var(--mv-primary)]">${escapeHtml(kindLabel)}</span>
          ${m.date ? `<span class="font-label-sm text-[11px] text-on-surface-variant" dir="ltr">${escapeHtml(m.date)}</span>` : ''}
        </span>
      </div>
      <p class="text-[13px] leading-6 text-on-surface-variant">${escapeHtml(m.body || '')}</p>
      ${actionLabel ? `<span class="text-[12px] font-bold text-[var(--mv-primary)]">${escapeHtml(actionLabel)}</span>` : ''}
    </article>`;
  }).join('');
}

/* Loading + failure states: the loading row shows while the inbox
   fetch is in flight (never flash «هنوز پیامی نرسیده است» over real
   messages); on failure the stale list stays, a toast says so, and
   with an empty list the error row offers a tap-to-retry. */
async function openMessages() {
  showScreen('messages');
  const loading = document.getElementById('messages-loading');
  const error = document.getElementById('messages-error');
  const empty = document.getElementById('messages-empty');
  const list = document.getElementById('messages-list');
  if (error) error.classList.add('hidden');
  if (empty) empty.classList.add('hidden');
  if (list) list.innerHTML = '';
  if (loading) { loading.classList.remove('hidden'); loading.classList.add('flex'); }
  const ok = await refreshNotifications();
  if (loading) { loading.classList.add('hidden'); loading.classList.remove('flex'); }
  if (!ok) {
    showToast('دریافت پیام‌ها ممکن نشد؛ دوباره تلاش کنید');
    renderMessages();
    if ((state.notifications || []).length === 0) {
      if (empty) empty.classList.add('hidden');
      if (error) error.classList.remove('hidden');
    }
  }
}

/* ---------- dialog / banner notifications + house ads (2026-12-09) ----------
   GET /api/v2/notifications items carry kind ('info'|'dialog'|'banner')
   plus button_text / button_action ('dismiss'|'update'|'link') /
   action_url / action_label. Marking one read (POST .../:id/read) IS
   dismissing it. Dialogs auto-show one at a time (newest unread first);
   banners render on Home; ad slots come from GET /api/v2/ads and are
   hidden (zero height) whenever the slot is null/disabled. */
const NOTIFICATION_KIND_LABELS = { info: 'پیام', dialog: 'دیالوگ', banner: 'بنر' };
let activeDialogId = null; // id currently shown in #dialog-message-screen, or null

function newestUnreadDialog() {
  return (state.notifications || []).find((n) => n.kind === 'dialog' && !n.read) || null;
}
function newestUnreadBanner() {
  return (state.notifications || []).find((n) => n.kind === 'banner' && !n.read) || null;
}
function showDialogMessage(item) {
  if (!item) return;
  const screen = document.getElementById('dialog-message-screen');
  if (!screen) return;
  const title = document.getElementById('dialog-message-title');
  const body = document.getElementById('dialog-message-body');
  const action = document.getElementById('dialog-message-action');
  const resellerNote = document.getElementById('dialog-message-reseller-note');
  if (title) title.textContent = item.title || 'پیام سرور';
  if (body) body.textContent = item.body || '';
  if (action) {
    action.textContent = (item.button_text || '').trim() || 'باشه';
    action.classList.remove('hidden');
    action.classList.add('flex');
  }
  if (resellerNote) resellerNote.classList.add('hidden');
  activeDialogId = item.id;
  screen.classList.remove('hidden');
  screen.classList.add('flex');
}
function hideDialogMessage() {
  const screen = document.getElementById('dialog-message-screen');
  if (!screen) return;
  screen.classList.add('hidden');
  screen.classList.remove('flex');
  activeDialogId = null;
}
/* Auto-show the newest unread dialog, one at a time. Never stacks two
   dialogs, never shows an already-read one, never pops over the
   forced-update / maintenance screens or over the inbox itself (the
   user is already looking at the list there — tapping the item opens
   it instead). Called after every inbox refresh (login/sync/FCM). */
function checkPendingDialog() {
  // TOUR FIX (2026-12-09): the tour owns the screen while it is open.
  // A dialog (z-[110]) would cover it completely, so the user would
  // see the dialog and never the tour. Defer it — finishTour re-checks,
  // so the dialog appears right after the tour ends instead of on top
  // of it.
  if (tourStepIndex >= 0) return;
  if (activeDialogId != null) return;
  if (state.screen === 'messages') return;
  const update = document.getElementById('update-screen');
  const maint = document.getElementById('maintenance-screen');
  if (update && !update.classList.contains('hidden')) return;
  if (maint && !maint.classList.contains('hidden')) return;
  const next = newestUnreadDialog();
  if (next) showDialogMessage(next);
}
/* Dismiss (× / «بستن») marks the dialog read server-side and closes it;
   if more unread dialogs wait, the next one shows. */
async function dismissDialogMessage() {
  const id = activeDialogId;
  hideDialogMessage();
  if (id != null) await markNotificationRead(id);
  checkPendingDialog();
}
/* The dialog's action button. 'dismiss' closes + marks read; 'update'
   opens the panel's link_update_app (splash) — with no link the button
   hides and the reseller note shows instead, keeping the dialog open;
   'link' opens action_url. Acting on it marks the dialog read. */
async function handleDialogAction() {
  const item = (state.notifications || []).find((n) => String(n.id) === String(activeDialogId));
  if (!item) { hideDialogMessage(); return; }
  const action = String(item.button_action || 'dismiss').trim().toLowerCase();
  if (action === 'update') {
    let link = '';
    try {
      const setting = await fetchSplashSetting();
      link = typeof setting.link_update_app === 'string' ? setting.link_update_app.trim() : '';
    } catch (e) { /* no link: reseller note below */ }
    if (link) {
      window.open(link, '_blank');
      await dismissDialogMessage();
    } else {
      const btn = document.getElementById('dialog-message-action');
      const note = document.getElementById('dialog-message-reseller-note');
      if (btn) { btn.classList.add('hidden'); btn.classList.remove('flex'); }
      if (note) note.classList.remove('hidden');
    }
    return;
  }
  if (action === 'link') {
    if (item.action_url) window.open(item.action_url, '_blank');
    await dismissDialogMessage();
    return;
  }
  await dismissDialogMessage();
}

/* ---------- home banner (newest unread kind=banner) ---------- */
function renderHomeBanner() {
  const el = document.getElementById('home-banner');
  if (!el) return;
  // An inbox tap pins that banner (shown even after the tap marked it
  // read); otherwise the newest unread banner wins.
  let item = null;
  if (state.bannerOverrideId != null) {
    item = (state.notifications || []).find((n) => String(n.id) === String(state.bannerOverrideId)) || null;
  }
  if (!item) {
    state.bannerOverrideId = null;
    item = newestUnreadBanner();
  }
  if (!item) {
    state.homeBannerId = null;
    el.classList.add('hidden');
    return;
  }
  state.homeBannerId = item.id;
  const title = document.getElementById('home-banner-title');
  const text = document.getElementById('home-banner-text');
  const action = document.getElementById('home-banner-action');
  if (title) title.textContent = item.title || 'پیام سرور';
  if (text) text.textContent = item.body || '';
  if (action) {
    const label = (item.action_label || '').trim();
    action.textContent = label;
    action.classList.toggle('hidden', !label);
  }
  el.classList.remove('hidden');
}
/* Dismiss × marks the banner read server-side and hides it (the next
   unread banner, if any, takes its place). */
async function dismissHomeBanner() {
  const id = state.homeBannerId;
  state.bannerOverrideId = null;
  state.homeBannerId = null;
  if (id != null) await markNotificationRead(id);
  renderHomeBanner();
}
/* Tapping the banner body / action label opens action_url when set —
   and does NOT mark the banner read (only dismiss does), so it shows
   again on the next sync while still unread. */
function openHomeBannerLink() {
  const item = (state.notifications || []).find((n) => String(n.id) === String(state.homeBannerId));
  if (item && item.action_url) window.open(item.action_url, '_blank');
}

/* ---------- house ad slots (GET /api/v2/ads, no third-party SDK) ---------- */
async function refreshAds() {
  if (!state.loggedIn || !api.token) return false;
  try {
    const slots = await apiFetchAds();
    state.ads = { home: slots.home || null, servers: slots.servers || null };
    renderAdSlots();
    return true;
  } catch (e) {
    return false;
  }
}
function renderAdSlot(el, slot) {
  if (!el) return;
  // A slot renders ONLY when it is a non-null, enabled object with
  // something to show; otherwise the container stays hidden with zero
  // height — never an empty box, no layout shift.
  const valid = slot && typeof slot === 'object' && slot.enabled !== false
    && (((slot.title || '').trim()) || ((slot.text || '').trim()) || slot.image);
  if (!valid) {
    el.classList.add('hidden');
    el.innerHTML = '';
    return;
  }
  const link = typeof slot.link === 'string' ? slot.link.trim() : '';
  el.classList.remove('hidden');
  el.innerHTML = `
    <button type="button" data-ad-link="${escapeHtml(link)}" aria-label="تبلیغات" class="w-full text-right bg-surface-container-lowest border border-outline-variant/60 rounded-2xl p-3 shadow-sm active:scale-[0.99] transition-transform flex flex-col gap-1.5">
      <span class="text-[10px] font-semibold text-on-surface-variant/70">تبلیغات</span>
      ${slot.image ? `<img src="${escapeHtml(slot.image)}" alt="" class="w-full rounded-xl object-cover max-h-32" onerror="this.style.display='none'">` : ''}
      ${slot.title ? `<span class="font-semibold text-[14px] text-on-surface">${escapeHtml(slot.title)}</span>` : ''}
      ${slot.text ? `<span class="text-[12px] leading-6 text-on-surface-variant">${escapeHtml(slot.text)}</span>` : ''}
    </button>`;
}
function renderAdSlots() {
  renderAdSlot(document.getElementById('ad-slot-home'), state.ads && state.ads.home);
  renderAdSlot(document.getElementById('ad-slot-servers'), state.ads && state.ads.servers);
}

/* ---------- licenses screen (MPL-2.0 attribution, static content) ---------- */
function openLicenses() {
  showScreen('licenses');
}

/* ---------- servers screen (rebuilt cleanly from the Stitch content) ---------- */
/* No ping/latency is rendered anywhere: the panel reports no ping and the
   app never measured one — the old «—» badges and «تأخیر: —» line were a
   fake ping display. Latency appears only when the tunnel can measure it
   for real (a later step); until then the rows show no latency at all. */

function serverRow(server, opts = {}) {
  const country = countryOf(server);
  const selected = server.id === state.selectedServerId;
  const connected = selected && state.homeState === 'connected';
  // Real latency, once measured for this server — nothing while
  // unmeasured (never a fake number).
  const pingMs = state.pingByServer[server.id];
  return `
  <button data-server="${server.id}" class="w-full flex items-center justify-between gap-2 p-3 rounded-xl border text-right transition-all ${selected ? 'bg-[#eaf7f0] dark:bg-[#172421] border-[var(--mv-primary)]/40' : 'bg-white dark:bg-[#111e1a] border-[#bbcac0]/50 dark:border-white/[0.08] hover:border-[var(--mv-primary)]/30'}">
    <span class="flex items-center gap-3 min-w-0">
      <span class="w-10 h-10 rounded-xl bg-surface-container dark:bg-white/[0.06] border border-[#bbcac0]/40 dark:border-white/[0.08] flex items-center justify-center text-[18px] shrink-0">${country.flag}</span>
      <span class="flex flex-col min-w-0 text-right">
        <span class="font-semibold text-[14px] text-[#131e1a] dark:text-white truncate">${server.city}${server.label ? ` — ${server.label}` : ''}</span>
        <span class="text-[11px] text-[#6c7a72] dark:text-slate-400 truncate">${country.name}${server.load == null ? '' : ` • بار مصرفی: ${faNum(server.load)}٪`}${server.tag ? ` • ${server.tag}` : ''}</span>
      </span>
    </span>
    <span class="flex items-center gap-2 shrink-0">
      ${connected ? '<span class="text-[11px] font-semibold text-[var(--mv-primary)]">متصل</span>' : ''}
      ${pingMs != null ? `<span class="text-[11px] font-semibold text-on-surface-variant" dir="ltr">${faNum(pingMs)}ms</span>` : ''}
      <span class="material-symbols-outlined text-[18px] ${server.starred ? 'text-[#d99b26]' : 'text-[#bbcac0] dark:text-slate-500'}" data-star="${server.id}" style="font-variation-settings:'FILL' ${server.starred ? 1 : 0};">star</span>
    </span>
  </button>`;
}

function countryGroup(country) {
  const servers = SERVERS.filter((s) => s.country === country.id);
  const visible = servers.filter((s) => matchesFilters(s));
  if (state.search && visible.length === 0) return '';
  const open = !!state.expanded[country.id];
  const rows = (open ? visible : []).map((s) => serverRow(s)).join('');
  return `
  <div class="bg-white dark:bg-[#111e1a] border border-[#bbcac0]/50 dark:border-white/[0.08] rounded-2xl overflow-hidden">
    <button data-country="${country.id}" class="w-full flex items-center justify-between gap-2 p-3.5 text-right">
      <span class="flex items-center gap-3 min-w-0">
        <span class="w-10 h-10 rounded-xl bg-surface-container dark:bg-white/[0.06] flex items-center justify-center text-[18px] shrink-0">${country.flag}</span>
        <span class="flex flex-col min-w-0">
          <span class="font-semibold text-[14px] text-[#131e1a] dark:text-white">${country.name}${country.nameEn ? ` (${country.nameEn})` : ''}</span>
          <span class="text-[11px] text-[#6c7a72] dark:text-slate-400">${faNum(servers.length)} سرور${country.note ? ` • ${country.note}` : ''}</span>
        </span>
      </span>
      <span class="flex items-center gap-2 shrink-0">
        <span class="material-symbols-outlined text-[#6c7a72] dark:text-slate-400 text-[20px] transition-transform ${open ? 'rotate-180' : ''}">expand_more</span>
      </span>
    </button>
    ${open ? `<div class="px-3 pb-3 flex flex-col gap-2">${rows || '<p class="text-center text-[12px] text-[#6c7a72] dark:text-slate-400 py-3">سروری با این مشخصات یافت نشد</p>'}</div>` : ''}
  </div>`;
}

function matchesFilters(server) {
  const q = state.search.trim();
  if (q) {
    const country = countryOf(server);
    const hay = `${server.city} ${server.label || ''} ${country.name} ${country.nameEn} ${server.id}`.toLowerCase();
    if (!hay.includes(q.toLowerCase())) return false;
  }
  if (state.region === 'favorites') return server.starred || server.pinned;
  if (state.region === 'europe' || state.region === 'asia' || state.region === 'america') {
    return countryOf(server).region === state.region;
  }
  return true;
}

function renderServers() {
  const featuredEl = document.getElementById('featured-card');
  // The featured card is the panel's SUGGESTED server (flag or splash id),
  // falling back to the first server — never a hardcoded SERVERS[0].
  const featured = getSuggestedServer();
  if (featured) {
    const fc = countryOf(featured);
    featuredEl.innerHTML = `
    <div class="flex items-start justify-between gap-2">
      <div class="flex flex-col gap-1 min-w-0">
        <span class="inline-flex items-center gap-1 text-[11px] font-semibold text-[var(--mv-primary)]"><span class="material-symbols-outlined text-[14px]">verified</span>پیشنهادی ویژه Meta</span>
        <span class="font-bold text-[15px] text-[#131e1a] dark:text-white">${fc.flag} ${fc.name} - ${featured.city.replace(/ ۰\d$/, '')}</span>
        <span class="text-[12px] text-[#3d4a42] dark:text-slate-300">${featured.label || 'پیشنهاد رسمی متا'}</span>
      </div>
      <button data-connect-server="${featured.id}" class="shrink-0 px-4 py-2 rounded-xl bg-[var(--mv-primary-container)] text-white text-[12px] font-bold flex items-center gap-1.5 active:scale-95 transition-transform">
        <span class="material-symbols-outlined text-[16px]">power_settings_new</span>اتصال
      </button>
    </div>`;
  } else {
    // Honest empty state — no upstream accounts yet, so no servers at all.
    featuredEl.innerHTML = `
    <div class="flex flex-col gap-1">
      <span class="font-bold text-[15px] text-[#131e1a] dark:text-white">هنوز سروری اضافه نشده است</span>
      <span class="text-[12px] text-[#3d4a42] dark:text-slate-300">به‌محض اضافه شدن سرورها از سمت متا، اینجا نمایش داده می‌شوند</span>
    </div>`;
  }

  const pinned = SERVERS.filter((s) => s.pinned && matchesFilters(s));
  document.getElementById('pinned-list').innerHTML = pinned.length
    ? pinned.map((s) => serverRow(s)).join('')
    : '<p class="text-center text-[12px] text-[#6c7a72] dark:text-slate-400 py-2">سرور سنجاق‌شده‌ای با این فیلتر نیست</p>';
  // The pinned header used to claim a hardcoded «۲ نود» — render the real count.
  const pinnedCountEl = document.getElementById('pinned-count');
  if (pinnedCountEl) pinnedCountEl.textContent = `${faNum(pinned.length)} نود • دسترسی سریع`;

  const groups = COUNTRIES
    .filter((c) => state.region === 'all' || state.region === 'favorites' || c.region === state.region)
    .map((c) => countryGroup(c))
    .filter(Boolean)
    .join('');
  document.getElementById('country-list').innerHTML = groups
    || `<div class="bg-white dark:bg-[#111e1a] border border-[#bbcac0]/50 dark:border-white/[0.08] rounded-2xl p-6 text-center">
          <span class="material-symbols-outlined text-[32px] text-[#6c7a72] dark:text-slate-400">dns</span>
          <p class="font-semibold text-[14px] text-[#131e1a] dark:text-white mt-2">${SERVERS.length === 0 ? 'هنوز سروری از سمت متا اضافه نشده است' : 'سروری با این مشخصات یافت نشد'}</p>
          <p class="text-[12px] text-[#6c7a72] dark:text-slate-400 mt-1">${SERVERS.length === 0 ? 'به‌محض اضافه شدن سرورها، اینجا نمایش داده می‌شوند.' : 'لطفاً نام کشور، شهر یا اختصار دیگری را امتحان کنید.'}</p>
        </div>`;

  document.getElementById('servers-count').textContent =
    `${faNum(COUNTRIES.length)} کشور • ${faNum(SERVERS.length)} سرور`;
}

function selectServer(id, opts = {}) {
  const server = SERVERS.find((s) => s.id === id);
  if (!server) return;
  state.selectedServerId = id;
  renderHome();
  renderServers();
  if (!opts.silent) showToast(`سرور ${server.city} انتخاب شد`);
  // Measure the newly selected server's latency (cached 60 s).
  measurePing(id);
}

function connectToServer(id) {
  if (SERVERS.length === 0) {
    showToast('سروری برای اتصال در دسترس نیست');
    return;
  }
  selectServer(id, { silent: true });
  showScreen('home');
  if (state.homeState === 'connected') disconnect();
  startConnect();
}

/* ---------- init ---------- */
let _initialized = false;
function init() {
  // Guard: DOMContentLoaded can fire more than once in some hosts/harnesses;
  // listeners must be bound exactly once or toggles fire twice (net no-op).
  if (_initialized) return;
  _initialized = true;
  try {
    const savedTheme = localStorage.getItem('meta-vpn-theme');
    if (savedTheme) state.theme = savedTheme;
    const savedAccent = localStorage.getItem('meta-vpn-accent');
    if (savedAccent && ACCENT_NAMES[savedAccent]) state.accent = savedAccent;
    const savedCustom = localStorage.getItem('meta-vpn-custom-color');
    if (savedCustom) { const c = normalizeHex(savedCustom); if (c) state.customColor = c; }
    // Real session: a stored JWT grants entry; it is validated against
    // /auth/user below. The old 'meta-vpn-logged-in' flag (and any 'guest'
    // marker) no longer opens the app on its own.
    api.token = localStorage.getItem('meta-vpn-token') || null;
    state.loggedIn = !!api.token;
    state.identity = localStorage.getItem('meta-vpn-identity') || '';
  } catch (e) { /* storage unavailable */ }
  applyTheme();
  applyAccent();
  if (window.matchMedia) {
    window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
      if (state.theme === 'system') applyTheme();
    });
  }

  // Capacitor native runtime (present only inside the Android WebView).
  if (window.Capacitor && window.Capacitor.isNativePlatform && window.Capacitor.isNativePlatform()) {
    document.documentElement.classList.add('mv-native');
  }

  // Bottom navigation + header shortcut buttons
  document.querySelectorAll('[data-nav]').forEach((el) => {
    el.addEventListener('click', (ev) => { ev.preventDefault(); showScreen(el.dataset.nav); });
  });

  // Home power button
  const powerBtn = document.getElementById('power-btn');
  if (powerBtn) powerBtn.addEventListener('click', onPowerButton);
  const homeCard = document.getElementById('home-server-card');
  if (homeCard) homeCard.addEventListener('click', () => showScreen('servers'));

  // Theme segmented control (settings screen)
  document.querySelectorAll('[data-theme-btn]').forEach((b) => {
    b.addEventListener('click', () => setTheme(b.dataset.themeBtn));
  });

  // Accent color picker (settings screen, WISH 4)
  document.querySelectorAll('[data-accent-btn]').forEach((b) => {
    if (b.id === 'accent-custom-swatch') return; // WISH 20: opens the picker, wired below
    b.addEventListener('click', () => setAccent(b.dataset.accentBtn));
  });
  // WISH 20 v2 — in-app palette ("مداد رنگی"): the pencil entry opens the
  // bottom sheet; the native OS color sheet is gone (v1, rejected as ugly).
  const customSwatch = document.getElementById('accent-custom-swatch');
  if (customSwatch) customSwatch.addEventListener('click', openPalette);
  initPalette();

  // Settings: the four tunnel toggles. Their state starts from
  // localStorage (offline-safe) and is overwritten by the server on login
  // / restored session (syncSettingsFromServer — server wins). A change
  // saves locally, reaches the native tunnel live, AND posts to the panel
  // immediately (best-effort; a failed POST is retried next launch).
  applySettingsToUI(settingsFromLocal());
  SETTING_DEFS.forEach((d) => {
    const el = document.getElementById(d.el);
    if (!el) return;
    el.addEventListener('change', () => {
      try { localStorage.setItem(d.storage, el.checked ? '1' : '0'); } catch (e) { /* ignore */ }
      Tunnel.setOptions(Tunnel.settings()).catch(() => { /* no tunnel */ });
      // Honest toast: "updated" only when the panel confirmed the write;
      // otherwise the setting is saved locally and queued for the next
      // launch — the toast says so instead of faking a server sync.
      pushSettingsPatch({ [d.key]: el.checked }).then((ok) => {
        showToast(ok ? 'تنظیم با موفقیت به‌روزرسانی شد' : 'تنظیم ذخیره شد؛ همگام‌سازی با سرور در ورود بعد انجام می‌شود');
      });
    });
  });
  // Split tunneling (real, 2026-12-09): the row opens the app picker;
  // the subtitle shows the bypass count.
  const splitRow = document.getElementById('split-tunneling-row');
  if (splitRow) splitRow.addEventListener('click', openSplitTunneling);
  const splitBack = document.getElementById('split-back-btn');
  if (splitBack) splitBack.addEventListener('click', () => showScreen('settings'));
  const splitSearch = document.getElementById('split-search');
  if (splitSearch) splitSearch.addEventListener('input', renderSplitList);
  const splitList = document.getElementById('split-list');
  if (splitList) splitList.addEventListener('change', (ev) => {
    const cb = ev.target.closest('[data-split-app]');
    if (cb) onSplitToggle(cb.dataset.splitApp, cb.checked);
  });
  splitBypass = splitBypassStored();
  updateSplitRow();

  // WISH 30 — first-run guided tour controls + replay row (Settings).
  const tourNext = document.getElementById('tour-next');
  if (tourNext) tourNext.addEventListener('click', nextTourStep);
  const tourSkip = document.getElementById('tour-skip');
  if (tourSkip) tourSkip.addEventListener('click', finishTour);
  // TOUR FIX (2026-12-09): NO dim-tap dismiss. The dim must NOT end
  // the tour: step 1 points at the power button and tells the user to
  // tap it — but the dim covers the button, so a tap there (or any
  // stray tap right as the tour appears after login) hit the dim and
  // finished the tour before the user ever saw it (reproduced in real
  // Chromium: a tap ~300ms after the login click set the done flag and
  // the tour never showed). The dim stays a passive blocker; the only
  // exits are بعدی / تمام and رد کردن.
  const tourReplay = document.getElementById('tour-replay-btn');
  if (tourReplay) tourReplay.addEventListener('click', startTour);
  window.addEventListener('resize', () => { if (tourStepIndex >= 0) positionTourRing(); });

  // WISH 31 — notifications inbox (GET /api/v2/notifications). Tapping
  // an item marks THAT item read on the server (POST .../:id/read).
  const messagesRow = document.getElementById('messages-row-btn');
  if (messagesRow) messagesRow.addEventListener('click', openMessages);
  const messagesBack = document.getElementById('messages-back-btn');
  if (messagesBack) messagesBack.addEventListener('click', () => showScreen('settings'));
  // Inbox error row: tap to retry the fetch. Push note: tap to retry
  // FCM registration, then re-render the note from the new status.
  const messagesError = document.getElementById('messages-error');
  if (messagesError) messagesError.addEventListener('click', openMessages);
  const pushRetry = document.getElementById('messages-push-retry-btn');
  if (pushRetry) pushRetry.addEventListener('click', () => {
    FcmPush.register().then(() => renderMessages()).catch(() => renderMessages());
  });
  const licensesRow = document.getElementById('licenses-row-btn');
  if (licensesRow) licensesRow.addEventListener('click', openLicenses);
  const licensesBack = document.getElementById('licenses-back-btn');
  if (licensesBack) licensesBack.addEventListener('click', () => showScreen('settings'));
  const messagesList = document.getElementById('messages-list');
  if (messagesList) {
    messagesList.addEventListener('click', (ev) => {
      const item = ev.target.closest('[data-notification-id]');
      if (!item) return;
      const id = item.dataset.notificationId;
      const notif = (state.notifications || []).find((n) => String(n.id) === String(id));
      // Tapping still marks read (existing optimistic behaviour) — and
      // a dialog / banner tap also opens it where it lives.
      markNotificationRead(id);
      if (!notif) return;
      if (notif.kind === 'dialog') {
        showDialogMessage(notif);
      } else if (notif.kind === 'banner') {
        state.bannerOverrideId = notif.id;
        showScreen('home');
        renderHomeBanner();
      }
    });
  }
  renderMessages();

  // Forced / optional update screen: «بعداً» only exists in optional mode
  // (the button is hidden when the update is forced).
  const updateDismiss = document.getElementById('update-dismiss-btn');
  if (updateDismiss) updateDismiss.addEventListener('click', hideUpdateScreen);

  // Dialog message (kind=dialog): «بستن» / × dismiss (marks read +
  // shows the next queued dialog); the action button follows
  // button_action (dismiss / update / link).
  const dlgDismiss = document.getElementById('dialog-message-dismiss');
  if (dlgDismiss) dlgDismiss.addEventListener('click', () => { dismissDialogMessage().catch(() => { /* stays open */ }); });
  const dlgClose = document.getElementById('dialog-message-close');
  if (dlgClose) dlgClose.addEventListener('click', () => { dismissDialogMessage().catch(() => { /* stays open */ }); });
  const dlgAction = document.getElementById('dialog-message-action');
  if (dlgAction) dlgAction.addEventListener('click', () => { handleDialogAction().catch(() => { /* stays open */ }); });

  // Home banner (kind=banner): × dismisses (marks read); tapping the
  // body / action label opens action_url WITHOUT marking read.
  const bannerDismiss = document.getElementById('home-banner-dismiss');
  if (bannerDismiss) bannerDismiss.addEventListener('click', (ev) => { ev.stopPropagation(); dismissHomeBanner().catch(() => { /* stays */ }); });
  const bannerBody = document.getElementById('home-banner-body');
  if (bannerBody) bannerBody.addEventListener('click', openHomeBannerLink);

  // House ad slots: tapping a rendered ad opens its link (when set).
  // The listener sits on the container, so re-renders keep working.
  ['ad-slot-home', 'ad-slot-servers'].forEach((slotId) => {
    const slot = document.getElementById(slotId);
    if (slot) slot.addEventListener('click', (ev) => {
      const target = ev.target.closest ? ev.target.closest('[data-ad-link]') : null;
      if (target && target.dataset.adLink) window.open(target.dataset.adLink, '_blank');
    });
  });

  // Maintenance screen: «تلاش دوباره» re-checks the panel (forced fresh
  // fetch, not the cache); if maintenance is still on, the screen stays.
  const maintRetry = document.getElementById('maintenance-retry-btn');
  if (maintRetry) maintRetry.addEventListener('click', () => { checkMaintenanceMode(true).catch(() => { /* still offline */ }); });

  // Change password (real: POST /profile/change-password) — the Settings
  // row and the Profile row both open the same screen.
  const cpRowSettings = document.getElementById('change-password-row');
  if (cpRowSettings) cpRowSettings.addEventListener('click', openChangePassword);
  const cpRowProfile = document.getElementById('change-password-row-profile');
  if (cpRowProfile) cpRowProfile.addEventListener('click', openChangePassword);
  const cpBack = document.getElementById('change-password-back-btn');
  if (cpBack) cpBack.addEventListener('click', () => showScreen('profile'));
  const cpSubmit = document.getElementById('change-password-submit');
  if (cpSubmit) cpSubmit.addEventListener('click', submitChangePassword);
  ['change-password-current', 'change-password-new', 'change-password-confirm'].forEach((id) => {
    const input = document.getElementById(id);
    if (input) input.addEventListener('keydown', (ev) => { if (ev.key === 'Enter') submitChangePassword(); });
  });

  // Device logout: the "this device" card in Settings logs THIS device
  // out (POST /auth/logout removes this session server-side) — the same
  // real logout as the Profile button, from the device that owns it.
  const devicesList = document.getElementById('settings-devices-list');
  if (devicesList) {
    devicesList.addEventListener('click', (ev) => {
      if (ev.target.closest('[data-device-logout]')) logout();
    });
  }

  // Servers screen: search + filters + delegation
  const search = document.getElementById('server-search');
  if (search) {
    search.addEventListener('input', () => { state.search = search.value; renderServers(); });
  }
  document.querySelectorAll('[data-region]').forEach((chip) => {
    chip.addEventListener('click', () => {
      state.region = chip.dataset.region;
      document.querySelectorAll('[data-region]').forEach((c) => c.classList.toggle('mv-chip-active', c === chip));
      renderServers();
    });
  });
  const pingAll = document.getElementById('ping-all-btn');
  if (pingAll) {
    pingAll.addEventListener('click', async () => {
      // Refresh: re-fetch the server list from the panel. (The old
      // «تست پینگ همه» label promised a measurement the app never made.)
      try {
        await refreshServers();
        showToast('لیست سرورها به‌روز شد');
      } catch (e) {
        showToast('به سرور متصل نشد؛ اینترنت را بررسی کنید');
      }
    });
  }
  const autoBtn = document.getElementById('auto-connect-btn');
  if (autoBtn) {
    autoBtn.addEventListener('click', () => {
      if (SERVERS.length === 0) {
        showToast('سروری برای اتصال در دسترس نیست');
        return;
      }
      // Instant connect goes to the panel's suggested server.
      const suggested = getSuggestedServer();
      connectToServer(suggested.id);
    });
  }
  const serversSection = document.getElementById('screen-servers');
  if (serversSection) {
    serversSection.addEventListener('click', (ev) => {
      const star = ev.target.closest('[data-star]');
      if (star) {
        ev.stopPropagation();
        const s = SERVERS.find((x) => x.id === star.dataset.star);
        if (s) { s.starred = !s.starred; renderServers(); }
        return;
      }
      const connectBtn = ev.target.closest('[data-connect-server]');
      if (connectBtn) { connectToServer(connectBtn.dataset.connectServer); return; }
      const countryBtn = ev.target.closest('[data-country]');
      if (countryBtn) {
        const id = countryBtn.dataset.country;
        state.expanded[id] = !state.expanded[id];
        renderServers();
        return;
      }
      const row = ev.target.closest('[data-server]');
      // WISH 25 — tapping a server connects to it at once and goes home.
      if (row) {
        connectToServer(row.dataset.server);
      }
    });
  }

  // Profile: invite code + plan button + logout (real logout now)
  const inviteBtn = document.getElementById('invite-btn');
  if (inviteBtn) {
    inviteBtn.addEventListener('click', () => {
      // The panel issues no per-user invite code (no such endpoint) — never
      // copy a fake code. The personal code is issued by the reseller.
      showToast('کد دعوت شخصی شما را نماینده‌ی فروش صادر می‌کند');
    });
  }
  const planBtn = document.getElementById('profile-plan-btn');
  if (planBtn) planBtn.addEventListener('click', () => showScreen('login'));

  // WISH 29 — redeem an invite code (real: POST /off-code-check, which
  // validates AND applies the gift in one call).
  const redeemInput = document.getElementById('redeem-code-input');
  const redeemBtn = document.getElementById('redeem-code-btn');
  async function redeemCode() {
    const code = (redeemInput.value || '').trim();
    if (!code) { showToast('اول کد دعوت را وارد کنید'); return; }
    redeemBtn.disabled = true;
    try {
      const res = await apiRedeem(code);
      if (res.auth_user) { state.profile = res.auth_user; renderProfile(); }
      redeemInput.value = '';
      showToast(res.message || 'کد هدیه با موفقیت اعمال شد');
    } catch (e) {
      if (e.status === 404) showToast('کد هدیه نامعتبر است یا منقضی شده است');
      else if (e.status === 409) showToast('شما قبلاً از این کد هدیه استفاده کرده‌اید');
      else if (e.status === 410) showToast('ظرفیت استفاده از این کد هدیه به پایان رسیده است');
      else if (e.code === 'network') showToast('به سرور متصل نشد؛ اینترنت را بررسی کنید');
      else showToast('ثبت کد ناموفق بود');
    } finally {
      redeemBtn.disabled = false;
    }
  }
  if (redeemBtn) redeemBtn.addEventListener('click', redeemCode);
  if (redeemInput) redeemInput.addEventListener('keydown', (ev) => { if (ev.key === 'Enter') redeemCode(); });
  const logoutBtn = document.getElementById('logout-btn');
  if (logoutBtn) logoutBtn.addEventListener('click', logout);

  // Login flow (real panel login — POST /auth/login, JWT). No code flow,
  // no guest entry (WISH 23). On device_locked the "force" button appears:
  // «خروج از دستگاه‌های دیگر و ورود» retries with force:true.
  const identityInput = document.getElementById('login-identity');
  const passwordInput = document.getElementById('login-password');
  const pwToggle = document.getElementById('login-password-visibility');
  if (pwToggle && passwordInput) {
    pwToggle.addEventListener('click', () => {
      const show = passwordInput.type === 'password';
      passwordInput.type = show ? 'text' : 'password';
      const eyeOpen = document.getElementById('login-eye-open');
      const eyeClosed = document.getElementById('login-eye-closed');
      if (eyeOpen) eyeOpen.classList.toggle('hidden', show);
      if (eyeClosed) eyeClosed.classList.toggle('hidden', !show);
      pwToggle.setAttribute('aria-label', show ? 'پنهان کردن رمز عبور' : 'نمایش رمز عبور');
    });
  }
  const passwordSubmit = document.getElementById('login-password-submit');
  const forceBtn = document.getElementById('login-force-btn');
  async function submitLogin(force) {
    const username = (identityInput.value || '').trim();
    const pw = (passwordInput.value || '');
    if (!username) { showLoginError('نام کاربری را وارد کنید'); return; }
    if (pw.length < 4) { showLoginError('رمز عبور را کامل وارد کنید'); return; }
    showLoginError(null);
    showForceLoginBtn(false);
    passwordSubmit.disabled = true;
    passwordSubmit.textContent = 'در حال ورود...';
    try {
      const profile = await apiLogin(username, pw, force);
      loginSuccess(username, profile);
    } catch (e) {
      if (e.code === 'device_locked') {
        showLoginError('این اکانت در دستگاه دیگری فعال است');
        showForceLoginBtn(true);
      } else if (e.code === 'auth_failed') {
        showLoginError('نام کاربری یا رمز عبور اشتباه است');
      } else if (e.code === 'network') {
        showLoginError('به سرور متصل نشد؛ اینترنت را بررسی کنید');
      } else {
        showLoginError(e.message || 'ورود ناموفق بود');
      }
    } finally {
      passwordSubmit.disabled = false;
      passwordSubmit.textContent = 'ورود';
    }
  }
  if (passwordSubmit) {
    passwordSubmit.addEventListener('click', () => submitLogin(false));
  }
  if (forceBtn) {
    forceBtn.addEventListener('click', () => submitLogin(true));
  }
  if (passwordInput) {
    passwordInput.addEventListener('keydown', (ev) => { if (ev.key === 'Enter') submitLogin(false); });
  }

  renderHome();
  renderServers();
  renderProfile();
  // BUG 7 — version comes from APP_VERSION, one place for every screen.
  document.querySelectorAll('.mv-app-version').forEach((el) => { el.textContent = `نسخه ${APP_VERSION}`; });
  showScreen(state.loggedIn ? 'home' : 'login');
  // Maintenance is checked on launch too (public endpoint, no auth):
  // when the panel is under maintenance the blocking screen covers the
  // login screen as well — there is no bypass.
  checkMaintenanceMode().catch(() => { /* offline: normal flow */ });
  // Restored session: validate the stored JWT with the panel. A dead token
  // (expired/revoked) drops back to the login screen; a live one loads the
  // real profile + servers + messages. Re-login on every launch would burn
  // the panel's device slots (each login counts as a new device).
  if (state.loggedIn) {
    apiValidateSession().then((profile) => {
      if (profile) {
        state.profile = profile;
        renderProfile();
        // Maintenance first (blocking), then the forced-update check —
        // both AFTER auth, BEFORE the main UI.
        checkMaintenanceMode().then((maint) => {
          if (maint) return;
          checkForcedUpdate().then(async (update) => {
            if (update === 'forced') return;
            // Server settings sync runs BEFORE auto-connect (same race as
            // loginSuccess: the server's auto_connect must decide). If
            // it fails, keep local settings and say so honestly.
            const settingsSynced = await syncSettingsFromServer();
            if (!settingsSynced) showToast('تنظیمات سرور در دسترس نبود؛ تنظیمات ذخیره‌شده روی دستگاه استفاده شد');
            refreshServers().then(() => maybeAutoConnect()).catch(() => { /* empty list until the panel answers */ });
            refreshNotifications().catch(() => { /* inbox stays empty until opened */ });
            refreshAds().catch(() => { /* ad slots stay hidden until the panel answers */ });
            FcmPush.register().catch(() => { /* no push on web; inbox polling still works */ });
          });
        });
      } else {
        state.loggedIn = false;
        state.identity = '';
        state.profile = null;
        try { localStorage.removeItem('meta-vpn-identity'); } catch (e) { /* ignore */ }
        renderProfile();
        showScreen('login');
      }
    });
  }
  // Splash (WISH 5 + BUG 14): 3s, fade out, then repaint the
  // system bars for the theme (they were mint while the splash showed).
  setTimeout(() => {
    const splash = document.getElementById('splash');
    if (splash) splash.classList.add('mv-splash-hide');
    applySystemBars();
    // BUG 15 — after the 0.5s fade, remove the splash from layout entirely
    // so its texts can never ghost over the login/home texts; repaint the
    // system bars once more now that the splash is fully gone.
    setTimeout(() => {
      if (splash) splash.style.display = 'none';
      applySystemBars();
      // WISH 30b — first open: the tour must come by itself. loginSuccess
      // covers a fresh login, but a restored session never runs it, so the
      // tour also starts here once the splash is gone.
      if (state.loggedIn && !isTourDone()) startTour();
    }, 600);
  }, 3000);
}

if (typeof document !== 'undefined') {
  document.addEventListener('DOMContentLoaded', init);
}

/* Exposed for local verification only (not used by the UI). */
if (typeof module !== 'undefined' && module.exports) {
  module.exports = {
    get SERVERS() { return SERVERS; },
    get COUNTRIES() { return COUNTRIES; },
    formatTimer, toFa, matchesFilters, state, api, API_BASE, applyServerData,
    Tunnel, formatSpeed,
  };
}
