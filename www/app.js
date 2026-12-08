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
  accent: 'mint',            // mint | blue | violet | orange | rose | teal | custom
  customColor: '#2dbe8c',    // user-picked accent (WISH 20 — "مداد رنگی")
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
/* Item-24 surface formulas, identical to the preset blocks in styles.css:
   light = a small % of the container over white; dark = a small % of the
   primary over the dark base, so dark surfaces stay dark. They reference
   the vars, so the generated custom palette re-tints them for free. */
const CUSTOM_SURFACES_LIGHT = {
  '--mv-surface': 'color-mix(in srgb, var(--mv-primary-container) 6%, #ffffff)',
  '--mv-surface-dim': 'color-mix(in srgb, var(--mv-primary-container) 12%, #ffffff)',
  '--mv-surface-bright': 'color-mix(in srgb, var(--mv-primary-container) 6%, #ffffff)',
  '--mv-surface-lowest': 'color-mix(in srgb, var(--mv-primary-container) 3%, #ffffff)',
  '--mv-surface-low': 'color-mix(in srgb, var(--mv-primary-container) 8%, #ffffff)',
  '--mv-surface-container': 'color-mix(in srgb, var(--mv-primary-container) 11%, #ffffff)',
  '--mv-surface-high': 'color-mix(in srgb, var(--mv-primary-container) 13%, #ffffff)',
  '--mv-surface-highest': 'color-mix(in srgb, var(--mv-primary-container) 15%, #ffffff)',
  '--mv-surface-variant': 'color-mix(in srgb, var(--mv-primary-container) 15%, #ffffff)',
  '--mv-background': 'color-mix(in srgb, var(--mv-primary-container) 6%, #ffffff)',
};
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
   one user-picked hex — for light and dark. */
function deriveCustomAccent(hex) {
  const c = normalizeHex(hex) || '#2dbe8c';
  const light = { ...CUSTOM_SURFACES_LIGHT };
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
  // Primary: dark shade in light mode (reads on white), light tint in dark.
  light['--mv-primary'] = adjustForContrast(mixHex(c, '#000000', 0.45), '#ffffff', 4.5, '#000000');
  light['--mv-on-primary'] = '#ffffff';
  dark['--mv-primary'] = adjustForContrast(mixHex(c, '#ffffff', 0.5), '#0b0f0d', 4.5, '#ffffff');
  dark['--mv-on-primary'] = '#0f1715';
  // Secondary: same shape, a touch deeper than primary in light mode.
  light['--mv-secondary'] = adjustForContrast(mixHex(c, '#000000', 0.55), '#ffffff', 4.5, '#000000');
  light['--mv-on-secondary'] = '#ffffff';
  dark['--mv-secondary'] = dark['--mv-primary'];
  dark['--mv-on-secondary'] = '#0f1715';
  // Secondary containers: light tint (light) / deep shade (dark) + on-colors.
  light['--mv-secondary-container'] = mixHex(c, '#ffffff', 0.85);
  light['--mv-on-secondary-container'] = adjustForContrast(mixHex(c, '#000000', 0.55), light['--mv-secondary-container'], 4.5, '#000000');
  dark['--mv-secondary-container'] = mixHex(c, '#000000', 0.8);
  dark['--mv-on-secondary-container'] = adjustForContrast(mixHex(c, '#ffffff', 0.55), dark['--mv-secondary-container'], 4.5, '#ffffff');
  // Tint + inverse + fixed: mirror the preset pattern.
  light['--mv-surface-tint'] = light['--mv-primary'];
  dark['--mv-surface-tint'] = dark['--mv-primary'];
  light['--mv-inverse-primary'] = mixHex(c, '#ffffff', 0.5);
  dark['--mv-inverse-primary'] = mixHex(c, '#000000', 0.55);
  light['--mv-primary-fixed'] = mixHex(c, '#ffffff', 0.75);
  dark['--mv-primary-fixed'] = light['--mv-primary-fixed'];
  light['--mv-primary-fixed-dim'] = mixHex(c, '#ffffff', 0.55);
  dark['--mv-primary-fixed-dim'] = light['--mv-primary-fixed-dim'];
  light['--mv-on-primary-fixed-variant'] = adjustForContrast(mixHex(c, '#000000', 0.55), light['--mv-primary-fixed'], 4.5, '#000000');
  dark['--mv-on-primary-fixed-variant'] = mixHex(c, '#ffffff', 0.7);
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
    shadesEl.innerHTML = '';
    PALETTE_SHADES.forEach((sh) => {
      const b = document.createElement('button');
      b.type = 'button';
      b.className = 'palette-shade w-9 h-9 rounded-full shadow-sm shrink-0 transition-transform active:scale-90';
      const shHex = hsvToHex(h, sh.s, sh.v);
      b.style.background = shHex;
      b.setAttribute('aria-label', shHex);
      if (Math.abs(sh.s - s) < 0.06 && Math.abs(sh.v - v) < 0.06) {
        b.classList.add('ring-2', 'ring-offset-2');
        b.style.setProperty('--tw-ring-color', 'var(--mv-primary)');
        b.style.setProperty('--tw-ring-offset-color', 'var(--mv-surface-lowest)');
      }
      b.addEventListener('click', () => { paletteDraft = { h, s: sh.s, v: sh.v }; renderPalette(); });
      shadesEl.appendChild(b);
    });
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
      color = dark ? '#0b1512' : '#f0fcf6';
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
  // BUG 16 — each screen is its own scroller now; reset it (the document
  // no longer scrolls). window.scrollTo stays as a harmless fallback.
  const active = document.querySelector('.screen.active');
  if (active) active.scrollTop = 0;
  window.scrollTo(0, 0);
}

/* ---------- first-run guided tour (WISH 30) ---------- */
const TOUR_STEPS = [
  { screen: 'home', target: '#power-btn', text: 'برای اتصال، دکمه‌ی پاور را بزنید' },
  { screen: 'servers', target: '#pinned-list [data-server]', text: 'برای عوض کردن سرور، روی هر سرور بزنید؛ درجا وصل می‌شود و به صفحه‌ی اصلی برمی‌گردد' },
  { screen: 'settings', target: '#theme-segmented', text: 'تم و رنگ اکسنت را از اینجا عوض کنید' },
];
let tourStepIndex = -1; // -1 = tour not open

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
  showScreen(step.screen);
  document.getElementById('tour-text').textContent = step.text;
  document.getElementById('tour-step-label').textContent = `${faNum(i + 1)} از ${faNum(TOUR_STEPS.length)}`;
  document.querySelectorAll('#tour-dots .tour-dot').forEach((d, di) => {
    d.className = `tour-dot w-2 h-2 rounded-full ${di === i ? 'bg-[var(--mv-primary-container)]' : 'bg-surface-container-highest'}`;
  });
  document.getElementById('tour-next').textContent = i === TOUR_STEPS.length - 1 ? 'تمام' : 'بعدی';
  positionTourRing();
}

function startTour() { goTourStep(0); }

function finishTour() {
  tourStepIndex = -1;
  try { localStorage.setItem('meta-vpn-tour-done', '1'); } catch (e) { /* ignore */ }
  document.getElementById('tour-overlay').classList.add('hidden');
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
  // WISH 30 — the tour runs once, right after the first successful login.
  if (!isTourDone()) startTour();
}

function logout() {
  state.loggedIn = false;
  state.identity = '';
  try {
    localStorage.removeItem('meta-vpn-logged-in');
    localStorage.removeItem('meta-vpn-identity');
  } catch (e) { /* storage unavailable */ }
  renderProfile();
  showScreen('login');
  showToast('از حساب خارج شدید');
}

/* ---------- server messages inbox (WISH 31) ---------- */
/* Messages arrive from the Meta panel later; it fills the same
   localStorage key, so the inbox below needs no change then.
   Shape: [{ title, body, date, read }] — read=false counts as unread. */
function loadServerMessages() {
  try {
    const raw = localStorage.getItem('meta-vpn-server-messages');
    const arr = raw ? JSON.parse(raw) : [];
    return Array.isArray(arr) ? arr : [];
  } catch (e) { return []; }
}

function escapeHtml(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

function renderMessages() {
  const list = document.getElementById('messages-list');
  const empty = document.getElementById('messages-empty');
  const badge = document.getElementById('messages-unread-badge');
  if (!list || !empty) return;
  const msgs = loadServerMessages();
  const unread = msgs.filter((m) => !m.read).length;
  if (badge) {
    badge.textContent = faNum(unread);
    badge.classList.toggle('hidden', unread === 0);
    badge.classList.toggle('flex', unread > 0);
  }
  if (msgs.length === 0) {
    list.innerHTML = '';
    empty.classList.remove('hidden');
    return;
  }
  empty.classList.add('hidden');
  list.innerHTML = msgs.map((m) => `
    <article class="bg-surface-container-lowest rounded-2xl border border-outline-variant/60 shadow-sm p-3.5 flex flex-col gap-1.5">
      <div class="flex items-center justify-between gap-2">
        <span class="font-semibold text-[14px] text-on-surface">${escapeHtml(m.title || 'پیام سرور')}</span>
        ${m.date ? `<span class="font-label-sm text-[11px] text-on-surface-variant shrink-0">${escapeHtml(m.date)}</span>` : ''}
      </div>
      <p class="text-[13px] leading-6 text-on-surface-variant">${escapeHtml(m.body || '')}</p>
    </article>`).join('');
}

function openMessages() {
  renderMessages();
  showScreen('messages');
  // Opening the inbox marks everything read; the badge clears.
  try {
    const msgs = loadServerMessages();
    if (msgs.some((m) => !m.read)) {
      localStorage.setItem('meta-vpn-server-messages', JSON.stringify(msgs.map((m) => ({ ...m, read: true }))));
      renderMessages();
    }
  } catch (e) { /* ignore */ }
}

/* ---------- servers screen (rebuilt cleanly from the Stitch content) ---------- */
function pingBadge(server) {
  const good = server.ping <= 50;
  return `<span class="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[11px] font-semibold ${good ? 'bg-surface-container dark:bg-surface-container-lowest text-[var(--mv-primary)]' : 'bg-[#ffdeae]/40 text-[#7f5700]'}">${faNum(server.ping)} ms</span>`;
}

function serverRow(server, opts = {}) {
  const country = countryOf(server);
  const selected = server.id === state.selectedServerId;
  const connected = selected && state.homeState === 'connected';
  return `
  <button data-server="${server.id}" class="w-full flex items-center justify-between gap-2 p-3 rounded-xl border text-right transition-all ${selected ? 'bg-[#eaf7f0] dark:bg-[#172421] border-[var(--mv-primary)]/40' : 'bg-white dark:bg-[#111e1a] border-[#bbcac0]/50 dark:border-white/[0.08] hover:border-[var(--mv-primary)]/30'}">
    <span class="flex items-center gap-3 min-w-0">
      <span class="w-10 h-10 rounded-xl bg-surface-container dark:bg-white/[0.06] border border-[#bbcac0]/40 dark:border-white/[0.08] flex items-center justify-center text-[18px] shrink-0">${country.flag}</span>
      <span class="flex flex-col min-w-0 text-right">
        <span class="font-semibold text-[14px] text-[#131e1a] dark:text-white truncate">${server.city}${server.label ? ` — ${server.label}` : ''}</span>
        <span class="text-[11px] text-[#6c7a72] dark:text-slate-400 truncate">${country.name} • بار مصرفی: ${faNum(server.load)}٪${server.tag ? ` • ${server.tag}` : ''}</span>
      </span>
    </span>
    <span class="flex items-center gap-2 shrink-0">
      ${connected ? '<span class="text-[11px] font-semibold text-[var(--mv-primary)]">متصل</span>' : pingBadge(server)}
      <span class="material-symbols-outlined text-[18px] ${server.starred ? 'text-[#d99b26]' : 'text-[#bbcac0] dark:text-slate-500'}" data-star="${server.id}" style="font-variation-settings:'FILL' ${server.starred ? 1 : 0};">star</span>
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
  <div class="bg-white dark:bg-[#111e1a] border border-[#bbcac0]/50 dark:border-white/[0.08] rounded-2xl overflow-hidden">
    <button data-country="${country.id}" class="w-full flex items-center justify-between gap-2 p-3.5 text-right">
      <span class="flex items-center gap-3 min-w-0">
        <span class="w-10 h-10 rounded-xl bg-surface-container dark:bg-white/[0.06] flex items-center justify-center text-[18px] shrink-0">${country.flag}</span>
        <span class="flex flex-col min-w-0">
          <span class="font-semibold text-[14px] text-[#131e1a] dark:text-white">${country.name} (${country.nameEn})</span>
          <span class="text-[11px] text-[#6c7a72] dark:text-slate-400">${faNum(servers.length)} سرور • میانگین پینگ: ${faNum(avgPing)}ms • ${country.note}</span>
        </span>
      </span>
      <span class="flex items-center gap-2 shrink-0">
        ${pingBadge({ ping: avgPing })}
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
  const featured = SERVERS.find((s) => s.featured);
  const fc = countryOf(featured);
  document.getElementById('featured-card').innerHTML = `
    <div class="flex items-start justify-between gap-2">
      <div class="flex flex-col gap-1 min-w-0">
        <span class="inline-flex items-center gap-1 text-[11px] font-semibold text-[var(--mv-primary)]"><span class="material-symbols-outlined text-[14px]">verified</span>پیشنهادی ویژه Meta</span>
        <span class="font-bold text-[15px] text-[#131e1a] dark:text-white">${fc.flag} ${fc.name} - ${featured.city.replace(/ ۰\d$/, '')}</span>
        <span class="text-[12px] text-[#3d4a42] dark:text-slate-300">${featured.featuredNote}</span>
        <span class="text-[11px] text-[#6c7a72] dark:text-slate-400">تأخیر: ${faNum(featured.ping)} میلی‌ثانیه • بار ترافیک: ${faNum(32)}٪</span>
      </div>
      <button data-connect-server="${featured.id}" class="shrink-0 px-4 py-2 rounded-xl bg-[var(--mv-primary-container)] text-white text-[12px] font-bold flex items-center gap-1.5 active:scale-95 transition-transform">
        <span class="material-symbols-outlined text-[16px]">power_settings_new</span>اتصال
      </button>
    </div>`;

  const pinned = SERVERS.filter((s) => s.pinned && matchesFilters(s));
  document.getElementById('pinned-list').innerHTML = pinned.length
    ? pinned.map((s) => serverRow(s)).join('')
    : '<p class="text-center text-[12px] text-[#6c7a72] dark:text-slate-400 py-2">سرور سنجاق‌شده‌ای با این فیلتر نیست</p>';

  const groups = COUNTRIES
    .filter((c) => state.region === 'all' || state.region === 'favorites' || c.region === state.region)
    .map((c) => countryGroup(c))
    .filter(Boolean)
    .join('');
  document.getElementById('country-list').innerHTML = groups
    || `<div class="bg-white dark:bg-[#111e1a] border border-[#bbcac0]/50 dark:border-white/[0.08] rounded-2xl p-6 text-center">
          <span class="material-symbols-outlined text-[32px] text-[#6c7a72] dark:text-slate-400">search_off</span>
          <p class="font-semibold text-[14px] text-[#131e1a] dark:text-white mt-2">سروری با این مشخصات یافت نشد</p>
          <p class="text-[12px] text-[#6c7a72] dark:text-slate-400 mt-1">لطفاً نام کشور، شهر یا اختصار دیگری را امتحان کنید.</p>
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
    const savedCustom = localStorage.getItem('meta-vpn-custom-color');
    if (savedCustom) { const c = normalizeHex(savedCustom); if (c) state.customColor = c; }
    const savedLogin = localStorage.getItem('meta-vpn-logged-in');
    // WISH 23 — only a real username+password login grants entry; a stored
    // 'guest' marker from the old build no longer opens the app.
    state.loggedIn = savedLogin === '1';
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

  // Settings: auto-connect toggle persists locally (placeholder for native pref)
  const autoConnect = document.getElementById('setting-auto-connect');
  if (autoConnect) {
    try { autoConnect.checked = localStorage.getItem('meta-vpn-autoconnect') !== '0'; } catch (e) { /* ignore */ }
    autoConnect.addEventListener('change', () => {
      try { localStorage.setItem('meta-vpn-autoconnect', autoConnect.checked ? '1' : '0'); } catch (e) { /* ignore */ }
      showToast('تنظیم با موفقیت به‌روزرسانی شد');
    });
  }
  // WISH 32 — adblock + direct routing for Iranian sites. Saved settings
  // only until the real tunnel (Meta panel) activates them — same as the
  // other simulated settings. Default OFF (opt-in), unlike auto-connect.
  function bindSettingToggle(id, key) {
    const el = document.getElementById(id);
    if (!el) return;
    try { el.checked = localStorage.getItem(key) === '1'; } catch (e) { /* ignore */ }
    el.addEventListener('change', () => {
      try { localStorage.setItem(key, el.checked ? '1' : '0'); } catch (e) { /* ignore */ }
      showToast('تنظیم با موفقیت به‌روزرسانی شد');
    });
  }
  bindSettingToggle('setting-adblock', 'meta-vpn-adblock');
  bindSettingToggle('setting-direct-ir', 'meta-vpn-direct-ir');
  document.querySelectorAll('[data-settings-row]').forEach((row) => {
    row.addEventListener('click', () => showToast(row.dataset.settingsRow));
  });

  // WISH 30 — first-run guided tour controls + replay row (Settings).
  const tourNext = document.getElementById('tour-next');
  if (tourNext) tourNext.addEventListener('click', nextTourStep);
  const tourSkip = document.getElementById('tour-skip');
  if (tourSkip) tourSkip.addEventListener('click', finishTour);
  const tourReplay = document.getElementById('tour-replay-btn');
  if (tourReplay) tourReplay.addEventListener('click', startTour);
  window.addEventListener('resize', () => { if (tourStepIndex >= 0) positionTourRing(); });

  // WISH 31 — server messages inbox.
  const messagesRow = document.getElementById('messages-row-btn');
  if (messagesRow) messagesRow.addEventListener('click', openMessages);
  const messagesBack = document.getElementById('messages-back-btn');
  if (messagesBack) messagesBack.addEventListener('click', () => showScreen('settings'));
  renderMessages();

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
      // WISH 25 — tapping a server connects to it at once and goes home.
      if (row) connectToServer(row.dataset.server);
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

  // WISH 29 — redeem an invite code (simulated until the Meta backend exists)
  const redeemInput = document.getElementById('redeem-code-input');
  const redeemBtn = document.getElementById('redeem-code-btn');
  function redeemCode() {
    const code = (redeemInput.value || '').trim();
    if (!code) { showToast('اول کد دعوت را وارد کنید'); return; }
    try { localStorage.setItem('meta-vpn-redeemed-code', code); } catch (e) { /* ignore */ }
    redeemInput.value = '';
    showToast(`کد دعوت ${code} ثبت شد`);
  }
  if (redeemBtn) redeemBtn.addEventListener('click', redeemCode);
  if (redeemInput) redeemInput.addEventListener('keydown', (ev) => { if (ev.key === 'Enter') redeemCode(); });
  const logoutBtn = document.getElementById('logout-btn');
  if (logoutBtn) logoutBtn.addEventListener('click', logout);

  // Login flow (WISH 5 + WISH 23 — username + password only, simulated
  // until the Meta backend exists; no code flow, no guest entry)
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
  if (passwordSubmit) {
    passwordSubmit.addEventListener('click', () => {
      const username = (identityInput.value || '').trim();
      const pw = (passwordInput.value || '');
      if (!username) { showToast('نام کاربری را وارد کنید'); return; }
      if (pw.length < 4) { showToast('رمز عبور را کامل وارد کنید'); return; }
      loginSuccess(username);
    });
  }

  renderHome();
  renderServers();
  renderProfile();
  // BUG 7 — version comes from APP_VERSION, one place for every screen.
  document.querySelectorAll('.mv-app-version').forEach((el) => { el.textContent = `نسخه ${APP_VERSION}`; });
  showScreen(state.loggedIn ? 'home' : 'login');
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
  module.exports = { SERVERS, COUNTRIES, formatTimer, toFa, matchesFilters, state };
}
