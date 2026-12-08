'use strict';
/* ============================================================================
   Meta VPN — scaffold app logic
   ----------------------------------------------------------------------------
   PLACEHOLDER — SIMULATED CONNECTION ONLY. There is no real VPN/VLESS tunnel
   yet: the power button pretends to connect (disconnected -> connecting ->
   connected) so the UI flow can be reviewed. The real tunnel will be wired
   through a native Android VpnService bridge in a later step.
   Sample server data below is copied from the Stitch design export; it is NOT
   live data and must be replaced by the Meta backend API (login, subscription,
   server list, config delivery).
   ========================================================================== */

/* ---------- helpers ---------- */
const FA_DIGITS = '۰۱۲۳۴۵۶۷۸۹';
const toFa = (s) => String(s).replace(/\d/g, (d) => FA_DIGITS[Number(d)]);
const faNum = (n) => toFa(n);
const formatTimer = (totalSeconds) => {
  const h = String(Math.floor(totalSeconds / 3600)).padStart(2, '0');
  const m = String(Math.floor((totalSeconds % 3600) / 60)).padStart(2, '0');
  const s = String(totalSeconds % 60).padStart(2, '0');
  return toFa(`${h}:${m}:${s}`);
};

/* ---------- sample server data (from the Stitch export) ---------- */
const COUNTRIES = [
  { id: 'de', name: 'آلمان', nameEn: 'Germany', flag: '🇩🇪', region: 'europe', note: 'بهترین سرعت', servers: 4 },
  { id: 'nl', name: 'هلند', nameEn: 'Netherlands', flag: '🇳🇱', region: 'europe', note: 'آمستردام و روتردام', servers: 3 },
  { id: 'fi', name: 'فنلاند', nameEn: 'Finland', flag: '🇫🇮', region: 'europe', note: 'هلسینکی', servers: 2 },
  { id: 'fr', name: 'فرانسه', nameEn: 'France', flag: '🇫🇷', region: 'europe', note: 'پاریس و مارسی', servers: 3 },
  { id: 'gb', name: 'انگلستان', nameEn: 'United Kingdom', flag: '🇬🇧', region: 'europe', note: 'لندن و منچستر', servers: 2 },
  { id: 'tr', name: 'ترکیه', nameEn: 'Türkiye', flag: '🇹🇷', region: 'asia', note: 'پینگ نزدیک', servers: 2 },
];

const SERVERS = [
  { id: 'frankfurt-01', country: 'de', city: 'فرانکفورت ۰۱', label: 'استاندارد', ping: 32, load: 28, pinned: true, starred: true, featured: true, featuredNote: 'سازگار با ایرانسل و همراه‌اول' },
  { id: 'frankfurt-02', country: 'de', city: 'فرانکفورت ۰۲', label: 'ضد فیلتر', ping: 35, load: 31, pinned: false, starred: true, tag: 'همراه اول و ایرانسل' },
  { id: 'berlin-01', country: 'de', city: 'برلین ۰۱', label: 'پرسرعت', ping: 38, load: 44, pinned: false, starred: false, tag: 'ویژه دانلود' },
  { id: 'nuremberg-03', country: 'de', city: 'نورنبرگ ۰۳', label: '', ping: 42, load: 20, pinned: false, starred: false },
  { id: 'amsterdam-01', country: 'nl', city: 'آمستردام ۰۱', label: 'پرسرعت', ping: 45, load: 36, pinned: true, starred: false },
  { id: 'amsterdam-02', country: 'nl', city: 'آمستردام ۰۲', label: '', ping: 47, load: 41, pinned: false, starred: false },
  { id: 'rotterdam-02', country: 'nl', city: 'روتردام ۰۲', label: '', ping: 48, load: 33, pinned: false, starred: false },
  { id: 'helsinki-01', country: 'fi', city: 'هلسینکی ۰۱', label: '', ping: 52, load: 29, pinned: false, starred: false },
  { id: 'helsinki-02', country: 'fi', city: 'هلسینکی ۰۲', label: '', ping: 55, load: 38, pinned: false, starred: false },
  { id: 'paris-01', country: 'fr', city: 'پاریس ۰۱', label: '', ping: 74, load: 47, pinned: false, starred: false },
  { id: 'paris-02', country: 'fr', city: 'پاریس ۰۲', label: '', ping: 76, load: 52, pinned: false, starred: false },
  { id: 'marseille-02', country: 'fr', city: 'مارسی ۰۲', label: '', ping: 79, load: 44, pinned: false, starred: false },
  { id: 'london-01', country: 'gb', city: 'لندن ۰۱', label: '', ping: 82, load: 58, pinned: false, starred: false },
  { id: 'manchester-02', country: 'gb', city: 'منچستر ۰۲', label: '', ping: 86, load: 61, pinned: false, starred: false },
  { id: 'istanbul-01', country: 'tr', city: 'استانبول ۰۱', label: '', ping: 40, load: 34, pinned: false, starred: false },
  { id: 'istanbul-02', country: 'tr', city: 'استانبول ۰۲', label: 'پینگ پایین', ping: 42, load: 30, pinned: false, starred: false },
];

const countryOf = (server) => COUNTRIES.find((c) => c.id === server.country);
const serverLabel = (server) => {
  const c = countryOf(server);
  return `${c.name} - ${server.city.replace(/ ۰\d$/, '').replace(/ ۰\d$/, '')}`;
};

/* ---------- app version (single source; shown in Settings/Profile/Login) ---------- */
const APP_VERSION = '۱.۰'; // package.json 1.0.0 / versionCode 1 / versionName "1.0"

/* ---------- app state ---------- */
const state = {
  screen: 'home',
  homeState: 'disconnected', // disconnected | connecting | connected
  theme: 'system',           // system | light | dark
  accent: 'mint',            // mint | blue | violet | orange | rose | teal
  loggedIn: false,
  identity: '',              // phone or email used to sign in (demo flow)
  selectedServerId: 'frankfurt-01',
  connectedSeconds: 0,
  timerId: null,
  connectTimeoutId: null,
  search: '',
  region: 'all',             // all | favorites | europe | asia | america
  expanded: { de: true },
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

/* ---------- accent color (WISH 4) ---------- */
const ACCENT_NAMES = { mint: 'سبز نعنایی', blue: 'آبی', violet: 'بنفش', orange: 'نارنجی', rose: 'صورتی', teal: 'فیروزه‌ای' };
function applyAccent() {
  const accent = ACCENT_NAMES[state.accent] ? state.accent : 'mint';
  document.documentElement.dataset.accent = accent;
  document.querySelectorAll('[data-accent-btn]').forEach((b) => {
    const active = b.dataset.accentBtn === accent;
    const check = b.querySelector('.mv-accent-check');
    if (check) check.classList.toggle('hidden', !active);
    b.classList.toggle('ring-2', active);
    b.style.setProperty('--tw-ring-color', active ? 'var(--mv-primary)' : 'transparent');
  });
  try { localStorage.setItem('meta-vpn-accent', accent); } catch (e) { /* storage unavailable */ }
}
function setAccent(accent) {
  if (!ACCENT_NAMES[accent]) return;
  state.accent = accent;
  applyAccent();
  showToast(`رنگ تم به ${ACCENT_NAMES[accent]} تغییر کرد`);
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
      // Bars follow the theme surface, which itself follows the accent.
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
  document.querySelectorAll('.screen').forEach((s) => s.classList.toggle('active', s.id === `screen-${name}`));
  // The login screen is a full-screen flow: hide the bottom navigation.
  const bottomNav = document.getElementById('bottom-nav');
  if (bottomNav) bottomNav.classList.toggle('hidden', name === 'login');
  document.querySelectorAll('[data-nav]').forEach((a) => {
    const active = a.dataset.nav === name;
    a.classList.toggle('active', active);
    a.classList.toggle('text-[var(--mv-primary)]', active);
  });
  window.scrollTo(0, 0);
}

/* ---------- home: connect flow (SIMULATED — see header note) ---------- */
const HOME_COPY = {
  disconnected: {
    pillDot: 'bg-slate-500', pillText: 'آماده اتصال', pillClass: 'text-on-surface-variant dark:text-slate-300',
    title: 'غیرفعال', titleClass: 'text-on-surface dark:text-white',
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
    icon.className = 'material-symbols-outlined text-[44px] text-outline dark:text-slate-400 group-hover:text-[var(--mv-primary)] transition-colors duration-200';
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
    : 'text-[11px] font-medium text-outline dark:text-slate-400 mt-1 group-hover:text-on-surface-variant dark:group-hover:text-slate-200';

  renderHomeServerCard();
  updateTimerLabel();
}

function updateTimerLabel() {
  const el = document.getElementById('home-timer');
  if (el) el.textContent = formatTimer(state.connectedSeconds);
}

function renderHomeServerCard() {
  const server = SERVERS.find((s) => s.id === state.selectedServerId) || SERVERS[0];
  const country = countryOf(server);
  const nameEl = document.getElementById('home-server-name');
  const codeEl = document.getElementById('home-server-code');
  const pingEl = document.getElementById('home-server-ping');
  if (!nameEl) return;
  nameEl.textContent = `${country.name} – ${server.city.replace(/ ۰\d$/, '')}`;
  codeEl.textContent = country.id.toUpperCase();
  pingEl.textContent = state.homeState === 'connected' ? 'متصل' : `${faNum(server.ping)} ms`;
}

function startConnect() {
  if (state.homeState !== 'disconnected') return;
  state.homeState = 'connecting';
  renderHome();
  // PLACEHOLDER: simulated handshake delay. Real flow: ask the native
  // VpnService bridge to start the tunnel with the selected server config.
  state.connectTimeoutId = setTimeout(() => {
    state.homeState = 'connected';
    state.connectedSeconds = 0;
    updateTimerLabel();
    state.timerId = setInterval(() => { state.connectedSeconds += 1; updateTimerLabel(); }, 1000);
    renderHome();
  }, 1800);
}

function disconnect() {
  clearTimeout(state.connectTimeoutId);
  clearInterval(state.timerId);
  state.timerId = null;
  state.connectedSeconds = 0;
  state.homeState = 'disconnected';
  renderHome();
}

function onPowerButton() {
  if (state.homeState === 'disconnected') startConnect();
  else if (state.homeState === 'connected') disconnect();
  // taps while connecting are ignored
}

/* ---------- profile (WISH 9 — neutral placeholder until a real backend exists) ---------- */
function renderProfile() {
  const nameEl = document.getElementById('profile-username');
  const initialEl = document.getElementById('profile-initial');
  const chip = document.getElementById('profile-status-chip');
  const planText = document.getElementById('profile-plan-text');
  if (!nameEl) return;
  const guest = !state.loggedIn || !state.identity;
  const identity = state.identity || '';
  nameEl.textContent = guest ? 'مهمان' : identity;
  if (initialEl) initialEl.textContent = guest ? 'م' : (identity.trim().charAt(0) || 'م');
  if (chip) chip.textContent = guest ? 'مهمان' : 'وارد شده‌اید';
  if (planText) planText.textContent = guest
    ? 'هنوز اشتراکی ثبت نشده است'
    : 'اشتراک شما پس از اتصال به سرور متا فعال می‌شود';
}

/* ---------- login (WISH 5 — UI-only demo flow; there is NO Meta backend yet,
   so sign-in is simulated and will be wired to the real backend later) ---------- */
function showLoginStep(step) {
  const s1 = document.getElementById('login-step-1');
  const s2 = document.getElementById('login-step-2');
  if (!s1 || !s2) return;
  s1.classList.toggle('hidden', step !== 1);
  s1.classList.toggle('flex', step === 1);
  s2.classList.toggle('hidden', step !== 2);
  s2.classList.toggle('flex', step === 2);
}

function loginSuccess(identity) {
  state.loggedIn = true;
  state.identity = identity || '';
  try {
    localStorage.setItem('meta-vpn-logged-in', '1');
    localStorage.setItem('meta-vpn-identity', state.identity);
  } catch (e) { /* storage unavailable */ }
  renderProfile();
  showScreen('home');
  showToast('خوش آمدید! (ورود نمایشی — اتصال واقعی به‌زودی)');
}

function logout() {
  state.loggedIn = false;
  state.identity = '';
  try {
    localStorage.removeItem('meta-vpn-logged-in');
    localStorage.removeItem('meta-vpn-identity');
  } catch (e) { /* storage unavailable */ }
  showLoginStep(1);
  renderProfile();
  showScreen('login');
  showToast('از حساب خارج شدید');
}

/* ---------- servers screen (rebuilt cleanly from the Stitch content) ---------- */
function pingBadge(server) {
  const good = server.ping <= 50;
  return `<span class="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold ${good ? 'bg-surface-container dark:bg-surface-lowest text-[var(--mv-primary)]' : 'bg-[#ffdeae]/40 text-[#7f5700]'}">${faNum(server.ping)} ms</span>`;
}

function serverRow(server, opts = {}) {
  const country = countryOf(server);
  const selected = server.id === state.selectedServerId;
  const connected = selected && state.homeState === 'connected';
  return `
  <button data-server="${server.id}" class="w-full flex items-center justify-between gap-2 p-3 rounded-xl border text-right transition-all ${selected ? 'bg-surface-low dark:bg-surface-lowest border-[var(--mv-primary)]/40' : 'bg-white dark:bg-surface border-outline-variant/50 dark:border-white/[0.08] hover:border-[var(--mv-primary)]/30'}">
    <span class="flex items-center gap-3 min-w-0">
      <span class="w-10 h-10 rounded-xl bg-surface-container dark:bg-white/[0.06] border border-outline-variant/40 dark:border-white/[0.08] flex items-center justify-center text-[18px] shrink-0">${country.flag}</span>
      <span class="flex flex-col min-w-0 text-right">
        <span class="font-semibold text-[14px] text-on-surface dark:text-white truncate">${server.city}${server.label ? ` — ${server.label}` : ''}</span>
        <span class="text-[11px] text-outline dark:text-slate-400 truncate">${country.name} • بار مصرفی: ${faNum(server.load)}٪${server.tag ? ` • ${server.tag}` : ''}</span>
      </span>
    </span>
    <span class="flex items-center gap-2 shrink-0">
      ${connected ? '<span class="text-[11px] font-semibold text-[var(--mv-primary)]">متصل</span>' : pingBadge(server)}
      <span class="material-symbols-outlined text-[18px] ${server.starred ? 'text-[#d99b26]' : 'text-outline-variant dark:text-slate-500'}" data-star="${server.id}" style="font-variation-settings:'FILL' ${server.starred ? 1 : 0};">star</span>
    </span>
  </button>`;
}

function countryGroup(country) {
  const servers = SERVERS.filter((s) => s.country === country.id);
  const visible = servers.filter((s) => matchesFilters(s));
  if (state.search && visible.length === 0) return '';
  const avgPing = Math.round(servers.reduce((a, s) => a + s.ping, 0) / servers.length);
  const open = !!state.expanded[country.id];
  const rows = (open ? visible : []).map((s) => serverRow(s)).join('');
  return `
  <div class="bg-white dark:bg-surface border border-outline-variant/50 dark:border-white/[0.08] rounded-2xl overflow-hidden">
    <button data-country="${country.id}" class="w-full flex items-center justify-between gap-2 p-3.5 text-right">
      <span class="flex items-center gap-3 min-w-0">
        <span class="w-10 h-10 rounded-xl bg-surface-container dark:bg-white/[0.06] flex items-center justify-center text-[18px] shrink-0">${country.flag}</span>
        <span class="flex flex-col min-w-0">
          <span class="font-semibold text-[14px] text-on-surface dark:text-white">${country.name} (${country.nameEn})</span>
          <span class="text-[11px] text-outline dark:text-slate-400">${faNum(servers.length)} سرور • میانگین پینگ: ${faNum(avgPing)}ms • ${country.note}</span>
        </span>
      </span>
      <span class="flex items-center gap-2 shrink-0">
        ${pingBadge({ ping: avgPing })}
        <span class="material-symbols-outlined text-outline dark:text-slate-400 text-[20px] transition-transform ${open ? 'rotate-180' : ''}">expand_more</span>
      </span>
    </button>
    ${open ? `<div class="px-3 pb-3 flex flex-col gap-2">${rows || '<p class="text-center text-[12px] text-outline dark:text-slate-400 py-3">سروری با این مشخصات یافت نشد</p>'}</div>` : ''}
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
  const featured = SERVERS.find((s) => s.featured);
  const fc = countryOf(featured);
  document.getElementById('featured-card').innerHTML = `
    <div class="flex items-start justify-between gap-2">
      <div class="flex flex-col gap-1 min-w-0">
        <span class="inline-flex items-center gap-1 text-[11px] font-semibold text-[var(--mv-primary)]"><span class="material-symbols-outlined text-[14px]">verified</span>پیشنهادی ویژه Meta</span>
        <span class="font-bold text-[15px] text-on-surface dark:text-white">${fc.flag} ${fc.name} - ${featured.city.replace(/ ۰\d$/, '')}</span>
        <span class="text-[12px] text-on-surface-variant dark:text-slate-300">${featured.featuredNote}</span>
        <span class="text-[11px] text-outline dark:text-slate-400">تأخیر: ${faNum(featured.ping)} میلی‌ثانیه • بار ترافیک: ${faNum(32)}٪</span>
      </div>
      <button data-connect-server="${featured.id}" class="shrink-0 px-4 py-2 rounded-xl bg-[var(--mv-primary-container)] text-white text-[12px] font-bold flex items-center gap-1.5 active:scale-95 transition-transform">
        <span class="material-symbols-outlined text-[16px]">power_settings_new</span>اتصال
      </button>
    </div>`;

  const pinned = SERVERS.filter((s) => s.pinned && matchesFilters(s));
  document.getElementById('pinned-list').innerHTML = pinned.length
    ? pinned.map((s) => serverRow(s)).join('')
    : '<p class="text-center text-[12px] text-outline dark:text-slate-400 py-2">سرور سنجاق‌شده‌ای با این فیلتر نیست</p>';

  const groups = COUNTRIES
    .filter((c) => state.region === 'all' || state.region === 'favorites' || c.region === state.region)
    .map((c) => countryGroup(c))
    .filter(Boolean)
    .join('');
  document.getElementById('country-list').innerHTML = groups
    || `<div class="bg-white dark:bg-surface border border-outline-variant/50 dark:border-white/[0.08] rounded-2xl p-6 text-center">
          <span class="material-symbols-outlined text-[32px] text-outline dark:text-slate-400">search_off</span>
          <p class="font-semibold text-[14px] text-on-surface dark:text-white mt-2">سروری با این مشخصات یافت نشد</p>
          <p class="text-[12px] text-outline dark:text-slate-400 mt-1">لطفاً نام کشور، شهر یا اختصار دیگری را امتحان کنید.</p>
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
}

function connectToServer(id) {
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
    const savedLogin = localStorage.getItem('meta-vpn-logged-in');
    state.loggedIn = savedLogin === '1' || savedLogin === 'guest';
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
    b.addEventListener('click', () => setAccent(b.dataset.accentBtn));
  });

  // Settings: auto-connect toggle persists locally (placeholder for native pref)
  const autoConnect = document.getElementById('setting-auto-connect');
  if (autoConnect) {
    try { autoConnect.checked = localStorage.getItem('meta-vpn-autoconnect') !== '0'; } catch (e) { /* ignore */ }
    autoConnect.addEventListener('change', () => {
      try { localStorage.setItem('meta-vpn-autoconnect', autoConnect.checked ? '1' : '0'); } catch (e) { /* ignore */ }
      showToast('تنظیم با موفقیت به‌روزرسانی شد');
    });
  }
  document.querySelectorAll('[data-settings-row]').forEach((row) => {
    row.addEventListener('click', () => showToast(row.dataset.settingsRow));
  });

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
    pingAll.addEventListener('click', () => {
      // PLACEHOLDER: fake re-ping. Real flow: measure latency to each node.
      SERVERS.forEach((s) => { s.ping = Math.max(18, s.ping + Math.floor(Math.random() * 7) - 3); });
      renderServers();
      renderHome();
      showToast('پینگ سرورها به‌روز شد');
    });
  }
  const autoBtn = document.getElementById('auto-connect-btn');
  if (autoBtn) {
    autoBtn.addEventListener('click', () => {
      const fastest = [...SERVERS].sort((a, b) => a.ping - b.ping)[0];
      connectToServer(fastest.id);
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
      if (row) selectServer(row.dataset.server);
    });
  }

  // Profile: invite code + plan button + logout (real logout now)
  const inviteBtn = document.getElementById('invite-btn');
  if (inviteBtn) {
    inviteBtn.addEventListener('click', async () => {
      const code = 'META-4812';
      try { await navigator.clipboard.writeText(code); showToast(`کد دعوت کپی شد: ${code}`); }
      catch (e) { showToast(`کد دعوت شما: ${code}`); }
    });
  }
  const planBtn = document.getElementById('profile-plan-btn');
  if (planBtn) planBtn.addEventListener('click', () => showScreen('login'));
  const logoutBtn = document.getElementById('logout-btn');
  if (logoutBtn) logoutBtn.addEventListener('click', logout);

  // Login flow (WISH 5 — simulated until the Meta backend exists)
  const identityInput = document.getElementById('login-identity');
  const sendCodeBtn = document.getElementById('login-send-code');
  if (sendCodeBtn) {
    sendCodeBtn.addEventListener('click', () => {
      const value = (identityInput.value || '').trim();
      const isEmail = value.includes('@');
      const digits = value.replace(/\D/g, '');
      const emailOk = /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(value);
      if ((!isEmail && digits.length < 10) || (isEmail && !emailOk)) {
        showToast('شماره موبایل یا ایمیل معتبر وارد کنید');
        return;
      }
      state.identity = value;
      const target = document.getElementById('login-code-target');
      if (target) target.textContent = `کد ۶ رقمی به ${value} ارسال شد`;
      showLoginStep(2);
      const first = document.querySelector('.login-code-digit');
      if (first) first.focus();
      showToast('کد ورود ارسال شد (نمایشی)');
    });
  }
  const passwordToggle = document.getElementById('login-password-toggle');
  const passwordBlock = document.getElementById('login-password-block');
  if (passwordToggle && passwordBlock) {
    passwordToggle.addEventListener('click', () => {
      const open = passwordBlock.classList.contains('hidden');
      passwordBlock.classList.toggle('hidden', !open);
      passwordBlock.classList.toggle('flex', open);
    });
  }
  const passwordSubmit = document.getElementById('login-password-submit');
  if (passwordSubmit) {
    passwordSubmit.addEventListener('click', () => {
      const pw = (document.getElementById('login-password').value || '');
      if (!(identityInput.value || '').trim()) { showToast('اول شماره یا ایمیل را وارد کنید'); return; }
      if (pw.length < 4) { showToast('رمز عبور را کامل وارد کنید'); return; }
      loginSuccess(identityInput.value.trim());
    });
  }
  const guestBtn = document.getElementById('login-guest');
  if (guestBtn) {
    guestBtn.addEventListener('click', () => {
      state.loggedIn = true;
      state.identity = '';
      try { localStorage.setItem('meta-vpn-logged-in', 'guest'); } catch (e) { /* ignore */ }
      renderProfile();
      showScreen('home');
      showToast('به‌عنوان مهمان وارد شدید');
    });
  }
  // Verification-code digits: auto-advance, backspace, paste
  const codeDigits = [...document.querySelectorAll('.login-code-digit')];
  codeDigits.forEach((input, i) => {
    input.addEventListener('input', () => {
      input.value = input.value.replace(/\D/g, '').slice(0, 1);
      if (input.value && i < codeDigits.length - 1) codeDigits[i + 1].focus();
    });
    input.addEventListener('keydown', (e) => {
      if (e.key === 'Backspace' && !input.value && i > 0) codeDigits[i - 1].focus();
    });
    input.addEventListener('paste', (e) => {
      e.preventDefault();
      const text = ((e.clipboardData || window.clipboardData || {}).getData || (() => ''))('text') || '';
      const nums = text.replace(/\D/g, '').slice(0, 6).split('');
      nums.forEach((d, j) => { if (codeDigits[j]) codeDigits[j].value = d; });
      if (nums.length) codeDigits[Math.min(nums.length, 5)].focus();
    });
  });
  const verifyBtn = document.getElementById('login-verify');
  if (verifyBtn) {
    verifyBtn.addEventListener('click', () => {
      const code = codeDigits.map((d) => d.value).join('');
      if (code.length < 6) { showToast('کد ۶ رقمی را کامل وارد کنید'); return; }
      verifyBtn.disabled = true;
      verifyBtn.textContent = 'در حال بررسی...';
      setTimeout(() => {
        verifyBtn.disabled = false;
        verifyBtn.textContent = 'تأیید و ورود';
        loginSuccess(state.identity);
      }, 900);
    });
  }
  const resendBtn = document.getElementById('login-resend');
  if (resendBtn) resendBtn.addEventListener('click', () => showToast('کد جدید ارسال شد (نمایشی)'));
  const backBtn = document.getElementById('login-back');
  if (backBtn) backBtn.addEventListener('click', () => showLoginStep(1));

  renderHome();
  renderServers();
  renderProfile();
  // BUG 7 — version comes from APP_VERSION, one place for every screen.
  document.querySelectorAll('.mv-app-version').forEach((el) => { el.textContent = `نسخه ${APP_VERSION}`; });
  showScreen(state.loggedIn ? 'home' : 'login');
  // Splash (WISH 5): fade out shortly after launch, then repaint the
  // system bars for the theme (they were mint while the splash showed).
  setTimeout(() => {
    const splash = document.getElementById('splash');
    if (!splash) { applySystemBars(); return; }
    splash.classList.add('mv-splash-hide');
    let done = false;
    const removeSplash = () => { if (done) return; done = true; splash.style.display = 'none'; };
    splash.addEventListener('transitionend', (e) => { if (e.propertyName === 'opacity') removeSplash(); });
    setTimeout(removeSplash, 700);
    applySystemBars();
  }, 3000);
}

if (typeof document !== 'undefined') {
  document.addEventListener('DOMContentLoaded', init);
}

/* Exposed for local verification only (not used by the UI). */
if (typeof module !== 'undefined' && module.exports) {
  module.exports = { SERVERS, COUNTRIES, formatTimer, toFa, matchesFilters, state };
}
