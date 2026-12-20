/* Smoke test for the Meta VPN web UI (www/).
   Loads www/index.html in jsdom, evals www/app.js, and exercises:
   navigation, the REAL panel wiring (mocked fetch — live checks run in the
   Chromium harness instead), server-list rendering/search, theme switching,
   the login/splash flow, the accent picker, and the Stitch-defect fixes. */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const { JSDOM, VirtualConsole } = require('jsdom');

const vc = new VirtualConsole();
vc.on('jsdomError', (e) => console.log('JSDOM ERROR:', e.message, e.stack ? e.stack.split('\n')[1] : ''));
vc.on('error', (...a) => console.log('VC ERROR:', ...a));

const root = process.env.PROJECT_ROOT || path.resolve(__dirname, '..');
const html = fs.readFileSync(path.join(root, 'www', 'index.html'), 'utf-8');
const appJs = fs.readFileSync(path.join(root, 'www', 'app.js'), 'utf-8');
const css = fs.readFileSync(path.join(root, 'www', 'styles.css'), 'utf-8');

/* ---------- mocked panel API (mirrors the live shapes probed 2026-12-09) ---------- */
const MOCK_USER = {
  username: 'app_test', plan_type: 'STARTER', remaining_gb: 10, used_gb: 0,
  total_quota_gb: 10, remaining_days: 30, total_days: 30,
  max_devices: 1, active_devices: 1, expiry_date: '2027-01-07 20:50:31',
};
const MOCK_USER_UNLIMITED = {
  username: 'unlim_test', plan_type: 'STARTER', remaining_gb: null, used_gb: 3.5,
  total_quota_gb: null, remaining_days: 30, total_days: 30,
  max_devices: 1, active_devices: 1, expiry_date: '2027-01-07 20:50:31',
  is_unlimited: true,
};
const MOCK_SERVERS = {
  status: 200,
  message: 'سرورها با موفقیت دریافت شدند',
  categories: [{
    id: 14, name: 'سرورهای برنامه', sort: 0,
    servers: [
      {
        id: 1, name: 'آلمان', image: '🇩🇪',
        children: [
          { id: 11, name: 'فرانکفورت ۰۱', link: 'vless://mock' },
          { id: 12, name: 'فرانکفورت ۰۲', link: 'vless://mock' },
        ],
      },
      {
        id: 2, name: 'هلند', image: '🇳🇱',
        children: [{ id: 21, name: 'آمستردام ۰۱', link: 'vless://mock' }],
      },
    ],
  }],
};
const MOCK_MESSAGES = {
  status: 200,
  current: '📢 به Meta VPN خوش آمدید! 🎉\n\nاین یک پیام تست از سمت سرور است.',
  messages: [{
    id: 1,
    body: '📢 به Meta VPN خوش آمدید! 🎉\n\nاین یک پیام تست از سمت سرور است. پنل متا با موفقیت نصب شد و به‌زودی سرورها اضافه می‌شوند.',
    created_ts: 1796763033, date: '2026-12-08', time: '12:00',
  }],
};
/* 2026-12-09 — settings sync / notifications / splash / FCM mocks.
   MOCK_SETTINGS and MOCK_NOTIFICATIONS are stateful (the app POSTs back),
   so sections that need fresh values reset them first. */
const MOCK_SETTINGS = { adblock: false, direct_ir: false, kill_switch: false, auto_connect: true };
const MOCK_NOTIFICATIONS = [{
  id: 1,
  title: 'به Meta VPN خوش آمدید! 🎉',
  body: '📢 به Meta VPN خوش آمدید! 🎉\n\nاین یک پیام تست از سمت سرور است. پنل متا با موفقیت نصب شد و به‌زودی سرورها اضافه می‌شوند.',
  type: 'info', created_at: '2026-12-08 12:00:00', read: false,
}];
const MOCK_SPLASH = { min_version_code: '1', force_update_version_code: '1', last_version_code: '1', link_update_app: '' };
/* 2026-12-09 — house ad slots (dialog/banner/ads batch). Stateful like
   MOCK_NOTIFICATIONS; null = hidden. Sections reset it first. */
const MOCK_ADS = { home: null, servers: null };
function mockFetch(url, opts = {}) {
  const method = (opts.method || 'GET').toUpperCase();
  const u = String(url);
  const path = u.replace(/^https?:\/\/[^/]+\/meta-api/, ''); // strip host + API base
  const headers = opts.headers || {};
  const auth = headers.Authorization || headers.authorization || '';
  const parseBody = () => {
    const b = opts.body;
    if (b == null) return {};
    if (typeof b === 'string') {
      try { return JSON.parse(b); } catch (e) {
        const out = {};
        new URLSearchParams(b).forEach((v, k) => { out[k] = v; });
        return out;
      }
    }
    return {};
  };
  const body = parseBody();
  const resp = (status, data) => ({
    ok: status >= 200 && status < 300, status,
    json: async () => data,
  });
  if (path === '/auth/login' && method === 'POST') {
    if (body.username === 'app_test' && body.password === 'TestMeta-2026!') {
      return Promise.resolve(resp(200, { status: 200, token: 'mock-token', auth_user: MOCK_USER }));
    }
    if (body.username === 'test_meta' && body.force) {
      return Promise.resolve(resp(200, {
        status: 200, token: 'mock-token-meta', device_switched: true,
        auth_user: { ...MOCK_USER, username: 'test_meta', plan_type: 'STARTER' },
      }));
    }
    if (body.username === 'test_meta') {
      return Promise.resolve(resp(422, { status: 422, message: 'این اکانت در گوشی دیگری فعال می باشد', code: 'device_locked', switch_available: true }));
    }
    return Promise.resolve(resp(422, { status: 422, message: 'نام کاربری یا رمز عبور اشتباه است', code: 'auth_failed' }));
  }
  if (path === '/auth/user' && method === 'GET') {
    if (auth === 'Bearer mock-token') return Promise.resolve(resp(200, { status: 200, auth_user: MOCK_USER }));
    if (auth === 'Bearer mock-token-unlimited') return Promise.resolve(resp(200, { status: 200, auth_user: MOCK_USER_UNLIMITED }));
    if (auth === 'Bearer mock-token-meta') return Promise.resolve(resp(200, { status: 200, auth_user: { ...MOCK_USER, username: 'test_meta' } }));
    return Promise.resolve(resp(401, { status: 401, message: 'توکن ارسال نشده است', code: 'auth_required' }));
  }
  if (path === '/servers' && method === 'GET') {
    if (mockFetch.emptyServers) return Promise.resolve(resp(200, { status: 200, message: 'سرورها با موفقیت دریافت شدند', categories: [] }));
    if (mockFetch.useSuggestedServers) return Promise.resolve(resp(200, MOCK_SERVERS_SUGGESTED));
    return Promise.resolve(resp(200, MOCK_SERVERS));
  }
  if (path === '/messages' && method === 'GET') return Promise.resolve(resp(200, MOCK_MESSAGES));
  if (path === '/api/v2/settings' && method === 'GET') {
    return Promise.resolve(resp(200, { settings: { ...MOCK_SETTINGS } }));
  }
  if (path === '/api/v2/settings' && method === 'POST') {
    mockFetch.settingsPosts.push({ ...body });
    Object.assign(MOCK_SETTINGS, body);
    return Promise.resolve(resp(200, { settings: { ...MOCK_SETTINGS } }));
  }
  if (path === '/api/v2/notifications' && method === 'GET') {
    const list = MOCK_NOTIFICATIONS.map((n) => ({ ...n }));
    return Promise.resolve(resp(200, {
      notifications: list,
      unread_count: list.filter((n) => !n.read).length,
    }));
  }
  if (path.startsWith('/api/v2/notifications/') && path.endsWith('/read') && method === 'POST') {
    const id = Number(path.split('/')[4]); // /api/v2/notifications/:id/read
    const n = MOCK_NOTIFICATIONS.find((x) => x.id === id);
    if (!n) return Promise.resolve(resp(404, { success: false, message: 'اعلان یافت نشد' }));
    n.read = true;
    mockFetch.readPosts.push(id);
    return Promise.resolve(resp(200, { ok: true }));
  }
  if (path === '/api/v2/splash' && method === 'GET') {
    return Promise.resolve(resp(200, { status: 200, setting: { ...MOCK_SPLASH } }));
  }
  if (path === '/api/v2/ads' && method === 'GET') {
    mockFetch.adsCalls.push(1);
    return Promise.resolve(resp(200, {
      slots: {
        home: MOCK_ADS.home ? { ...MOCK_ADS.home } : null,
        servers: MOCK_ADS.servers ? { ...MOCK_ADS.servers } : null,
      },
    }));
  }
  if (path === '/api/v2/fcm-token' && method === 'POST') {
    mockFetch.fcmPosts.push(body);
    return Promise.resolve(resp(200, { ok: true }));
  }
  if (path === '/profile/change-password' && method === 'POST') {
    mockFetch.changePasswordPosts.push({ ...body });
    if (body.current_password !== 'TestMeta-2026!') {
      return Promise.resolve(resp(422, { status: 422, message: 'رمز عبور فعلی اشتباه است', code: 'auth_failed' }));
    }
    if (!body.password || body.password.length < 4) {
      return Promise.resolve(resp(422, { status: 422, message: 'رمز عبور جدید باید حداقل ۴ کاراکتر باشد', code: 'validation_error' }));
    }
    return Promise.resolve(resp(200, { status: 200, message: 'رمز عبور با موفقیت تغییر کرد' }));
  }
  if (path === '/off-code-check' && method === 'POST') {
    if (body.code === 'META-TEST1') {
      return Promise.resolve(resp(200, {
        status: 200, message: 'کد هدیه با موفقیت اعمال شد (+۵ گیگابایت، +۷ روز)',
        auth_user: { ...MOCK_USER, remaining_gb: 15, total_quota_gb: 15, remaining_days: 37, total_days: 37 },
      }));
    }
    return Promise.resolve(resp(404, { status: 404, message: 'کد هدیه نامعتبر است یا منقضی شده است', code: 'code_not_found' }));
  }
  if (path === '/connect' && method === 'POST') {
    // §23: connectInfo lets the tunnel harness return a (mock) encrypted
    // config; the default null keeps the honest no-config behaviour.
    return Promise.resolve(resp(200, { status: 200, message: 'اتصال موفق', info: mockFetch.connectInfo || null }));
  }
  if (path === '/auth/logout' && method === 'POST') {
    return Promise.resolve(resp(200, { status: 200, message: 'خروج با موفقیت انجام شد' }));
  }
  return Promise.resolve(resp(404, { error: 'Not Found' }));
}
mockFetch.settingsPosts = [];
mockFetch.readPosts = [];
mockFetch.fcmPosts = [];
mockFetch.adsCalls = [];
mockFetch.changePasswordPosts = [];
/* Suggested-server variant of the mock list: Amsterdam is the panel's
   suggestion (flag), Frankfurt is not. Section 27 switches the /servers
   mock to this with mockFetch.useSuggestedServers. */
const MOCK_SERVERS_SUGGESTED = JSON.parse(JSON.stringify(MOCK_SERVERS));
MOCK_SERVERS_SUGGESTED.categories[0].servers[1].children[0].suggested = true;

const dom = new JSDOM(html, {
  url: 'http://localhost/',
  pretendToBeVisual: true,
  virtualConsole: vc,
  runScripts: 'dangerously',
  // Round 4, item 22 — Tailwind is precompiled (no CDN script, no inline
  // config block). The stub stays as a harmless guard for any stray
  // window.tailwind reference.
  beforeParse(window) {
    window.tailwind = { config: {} };
    window.fetch = mockFetch; // the app talks to the panel through fetch
  },
});
const { window } = dom;
const { document } = window;

let failures = 0;
function check(name, cond, extra = '') {
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}${extra ? ' — ' + extra : ''}`);
  if (!cond) failures += 1;
}

// Run the app script inside jsdom's VM context (window.eval is an indirect
// eval and would run in Node scope, where `document` is undefined), then fire
// DOMContentLoaded to trigger init().
vm.runInContext(appJs, dom.getInternalVMContext());
// The app gates on a stored JWT: seed a signed-in session so init lands on
// home, then validates the token against the mocked /auth/user.
window.localStorage.setItem('meta-vpn-token', 'mock-token');
window.localStorage.setItem('meta-vpn-identity', 'app_test');
document.dispatchEvent(new window.Event('DOMContentLoaded'));

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
  // Let init's async session validation + server/message refresh settle.
  await sleep(50);
  // 1. Initial state
  check('home screen active on load', document.getElementById('screen-home').classList.contains('active'));
  check('home title starts as disconnected', document.getElementById('home-title').textContent === 'غیرفعال');
  check('timer starts at zero', document.getElementById('home-timer').textContent === '۰۰:۰۰:۰۰');

  // 2. FIX — home header is Persian, not "Home"
  const homeH1 = document.querySelector('#screen-home h1').textContent;
  check('home header is Persian (fix #2)', homeH1 === 'صفحه اصلی', `got: ${homeH1}`);
  const strayEnglish = [...document.querySelectorAll('h1')].map((h) => h.textContent).filter((t) => t === 'Home');
  check('no "Home" heading remains', strayEnglish.length === 0);

  // 3. FIX — Meta wordmark SVG present, no "img" placeholder text in headers
  const logos = document.querySelectorAll('svg[aria-label="Meta logo"]');
  check('Meta wordmark SVG in all six sub-headers', logos.length === 6, `found ${logos.length}`);
  const imgPlaceholder = document.body.textContent.includes('img') && [...document.querySelectorAll('header')].some((h) => h.textContent.trim() === 'img');
  check('no "img" placeholder in headers (fix #3)', !imgPlaceholder);

  // 4. Server list rendered from the (mocked) panel — 2 countries, 3 nodes
  const countryGroups = document.querySelectorAll('#country-list > div');
  check('2 country groups rendered', countryGroups.length === 2, `found ${countryGroups.length}`);
  // Regression (2026-12-09, real phone): group headers rendered "سوئد ()" —
  // nameEn is never populated, so the parens must be omitted when empty.
  check('no empty "()" in country group headers',
    ![...countryGroups].some((g) => g.textContent.includes('()')),
    'a header still shows empty parens');
  const allRows = document.querySelectorAll('#pinned-list [data-server], #country-list [data-server]');
  check('server rows present (pinned + expanded Germany)', allRows.length === 3, `found ${allRows.length}`);
  const rows = document.querySelectorAll('#country-list [data-server]');
  check('Germany group expanded by default shows 2 servers', rows.length === 2, `found ${rows.length}`);
  const pinned = document.querySelectorAll('#pinned-list [data-server]');
  check('1 pinned server (the first one)', pinned.length === 1, `found ${pinned.length}`);
  check('featured card mentions Frankfurt', document.getElementById('featured-card').textContent.includes('فرانکفورت'));
  check('home card chip shows the country flag, not the numeric group id',
    document.getElementById('home-server-code').textContent === '🇩🇪');
  check('servers count reads ۲ کشور • ۳ سرور',
    document.getElementById('servers-count').textContent.includes('۲ کشور')
    && document.getElementById('servers-count').textContent.includes('۳ سرور'));

  // 5. Search filters
  const search = document.getElementById('server-search');
  search.value = 'هلند';
  search.dispatchEvent(new window.Event('input', { bubbles: true }));
  const afterSearch = document.querySelectorAll('#country-list > div');
  check('search "هلند" narrows to 1 country group', afterSearch.length === 1, `found ${afterSearch.length}`);
  search.value = 'zzzz-no-match';
  search.dispatchEvent(new window.Event('input', { bubbles: true }));
  check('no-match search shows empty state', document.getElementById('country-list').textContent.includes('سروری با این مشخصات یافت نشد'));
  search.value = '';
  search.dispatchEvent(new window.Event('input', { bubbles: true }));

  // 6. Navigation
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('nav to settings works', document.getElementById('screen-settings').classList.contains('active'));
  document.querySelector('[data-nav="profile"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('nav to profile works', document.getElementById('screen-profile').classList.contains('active'));
  document.querySelector('[data-nav="home"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('nav back home works', document.getElementById('screen-home').classList.contains('active'));

  // 7. Real connect flow: the panel's /connect returns info:null (no usable
  // config yet), so the app must NEVER fake "connected" — it shows the
  // honest no-server toast and stays disconnected.
  document.getElementById('power-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('power tap enters connecting state', document.getElementById('home-title').textContent === 'در حال اتصال...');
  await sleep(100);
  check('no config back: stays disconnected (never fakes connected)',
    document.getElementById('home-title').textContent === 'غیرفعال');
  check('no config back: honest no-server toast',
    document.getElementById('toast-message').textContent.includes('سروری برای اتصال در دسترس نیست'));

  // 7b. WISH 30b — first open: the tour comes by itself. The harness
  // seeded a restored session (no login happened yet), so the tour must
  // already be open from init, once the splash is gone.
  await sleep(3600);
  check('tour auto-shows on first open for a restored session (wish #30b)',
    !document.getElementById('tour-overlay').classList.contains('hidden'));

  // 8. Power tap while disconnected stays disconnected (no crash, no fake state)
  document.getElementById('power-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('power tap again stays disconnected', document.getElementById('home-title').textContent === 'غیرفعال');
  check('timer stays at zero without a tunnel', document.getElementById('home-timer').textContent === '۰۰:۰۰:۰۰');

  // 9. Theme switching (settings segmented control)
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.querySelector('[data-theme-btn="dark"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('dark theme applies .dark to <html>', document.documentElement.classList.contains('dark'));
  document.querySelector('[data-theme-btn="light"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('light theme removes .dark', !document.documentElement.classList.contains('dark'));

  // 10. WISH 25 — tapping a server goes to Home at once; with no usable
  // config back it must NOT fake a connection.
  document.querySelector('[data-nav="servers"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  // Netherlands group is collapsed; expand it first via its header
  document.querySelector('[data-country="2"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  document.querySelector('[data-server="21"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tapping Amsterdam updates home server name', document.getElementById('home-server-name').textContent.includes('آمستردام'));
  check('tapping a server switches to the Home screen (wish #25)', document.getElementById('screen-home').classList.contains('active'));
  await sleep(100);
  check('tapping a server does NOT fake a connection (wish #25)',
    document.getElementById('home-title').textContent === 'غیرفعال'
    && document.getElementById('toast-message').textContent.includes('سروری برای اتصال در دسترس نیست'));

  // 10b. BUG 28 — no hover:bg-on-primary-container anywhere: in light mode
  // --mv-on-primary-container is #ffffff, and sticky :hover on touch turns
  // a primary button white with invisible white text (invite button).
  check('no hover:bg-on-primary-container (bug #28)', !html.includes('hover:bg-on-primary-container'));
  check('invite button keeps its primary background (bug #28)',
    document.getElementById('invite-btn').className.includes('bg-primary')
    && !document.getElementById('invite-btn').className.includes('hover:bg-on-primary-container'));

  // 10c. WISH 29 — a place to enter (redeem) an invite code, on Profile.
  // Real: POST /off-code-check validates AND applies the gift in one call.
  document.querySelector('[data-nav="profile"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('redeem invite code input exists (wish #29)', !!document.getElementById('redeem-code-input'));
  check('redeem invite code button exists (wish #29)', !!document.getElementById('redeem-code-btn'));
  const redeemInput = document.getElementById('redeem-code-input');
  redeemInput.value = 'META-TEST1';
  document.getElementById('redeem-code-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('redeeming a valid code clears the input (wish #29)', redeemInput.value === '');
  check('redeeming a valid code shows the applied message (wish #29)',
    document.getElementById('toast-message').textContent.includes('اعمال شد'));
  check('redeeming a valid code updates the profile quota (wish #29)',
    document.getElementById('profile-plan-text').textContent.includes('۱۵'));
  redeemInput.value = 'NOPE-0000';
  document.getElementById('redeem-code-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('an invalid code keeps the input for correction (wish #29)', redeemInput.value === 'NOPE-0000');
  check('an invalid code shows the not-found message (wish #29)',
    document.getElementById('toast-message').textContent.includes('نامعتبر است'));

  // 11. BUG 11 — icons bundled locally, no icon CDN at runtime
  check('no Material Symbols CDN link in index.html (bug #11)',
    !html.includes('Material+Symbols') && !html.includes('family=Material'));
  const iconFont = fs.readFileSync(path.join(root, 'www', 'fonts', 'material-symbols-outlined.woff2'));
  check('bundled icon font exists and is a small woff2 subset',
    iconFont.length > 1000 && iconFont.length < 200000 && iconFont.slice(0, 4).toString() === 'wOF2',
    `${iconFont.length} bytes`);
  check('@font-face for Material Symbols with font-display: block',
    css.includes('@font-face') && css.includes('font-display: block') && css.includes('fonts/material-symbols-outlined.woff2'));
  check('.material-symbols-outlined class defined locally in styles.css',
    css.includes('.material-symbols-outlined {'));

  // 12. BUG 1 + BUG 3 — rings centered, horizontal scroll locked
  const rings = document.getElementById('power-rings');
  check('power rings are 3 centered ring divs', rings && rings.children.length === 3
    && [...rings.children].every((d, i) => d.classList.contains(`mv-ring-${i + 1}`)));
  check('overflow-x locked in styles.css (bug #16: document never scrolls)',
    css.includes('overflow: hidden; margin: 0; padding: 0;'));

  // 13. BUG 6 + BUG 7 — disconnected title is dark in light mode; version is 1.0
  const titleCls = document.getElementById('home-title').className;
  check('disconnected title is not white-on-light (bug #6)', titleCls.includes('text-[#131e1a]'), `class: ${titleCls}`);
  check('version reads ۱.۱ everywhere (bug #7)',
    [...document.querySelectorAll('.mv-app-version')].every((el) => el.textContent === 'نسخه ۱.۱'));

  // 14. WISH 4 — accent picker re-themes and persists
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.querySelector('[data-accent-btn="blue"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('accent picker sets data-accent=blue', document.documentElement.dataset.accent === 'blue');
  check('accent persists in localStorage', window.localStorage.getItem('meta-vpn-accent') === 'blue');
  document.querySelector('[data-accent-btn="mint"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('accent picker restores mint', document.documentElement.dataset.accent === 'mint');

  // REDO 18 — exactly one check mark is visible at a time (round 2 showed
  // checks on ALL dots; run #9's mechanism is preserved, this asserts it).
  const visibleChecks = () => [...document.querySelectorAll('.mv-accent-check')].filter((c) => !c.classList.contains('hidden'));
  document.querySelector('[data-accent-btn="violet"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('exactly one accent check visible (violet active)', visibleChecks().length === 1
    && visibleChecks()[0].closest('[data-accent-btn]').dataset.accentBtn === 'violet',
    `visible: ${visibleChecks().length}`);
  document.querySelector('[data-accent-btn="mint"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('exactly one accent check visible (mint active)', visibleChecks().length === 1
    && visibleChecks()[0].closest('[data-accent-btn]').dataset.accentBtn === 'mint');

  // 15. WISH 5 + WISH 23 — splash fades out; login is username + password only
  check('splash hides after launch', document.getElementById('splash').classList.contains('mv-splash-hide'));
  // REDO 15 — after the fade the splash leaves layout entirely (no ghosting).
  await sleep(400);
  check('splash is display:none after fade (bug #15)',
    document.getElementById('splash').style.display === 'none',
    `display: ${document.getElementById('splash').style.display || '(unset)'}`);
  document.querySelector('[data-nav="profile"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.getElementById('logout-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('logout shows login screen and hides bottom nav',
    document.getElementById('screen-login').classList.contains('active')
    && document.getElementById('bottom-nav').classList.contains('hidden'));
  check('logout clears the stored token',
    window.localStorage.getItem('meta-vpn-token') === null);
  // WISH 23 — username + password only: fields exist, code flow + guest gone.
  check('login has username field with نام کاربری placeholder (bug #23)',
    document.getElementById('login-identity') !== null
    && document.getElementById('login-identity').placeholder === 'نام کاربری');
  check('login has password field + show/hide toggle (bug #23)',
    document.getElementById('login-password') !== null
    && document.getElementById('login-password').type === 'password'
    && document.getElementById('login-password-visibility') !== null);
  check('login has one ورود button (bug #23)',
    document.getElementById('login-password-submit') !== null
    && document.getElementById('login-password-submit').textContent.trim() === 'ورود');
  check('6-digit code flow gone from the login form (bug #23)',
    document.getElementById('login-step-2') === null
    && document.querySelectorAll('.login-code-digit').length === 0
    && document.getElementById('login-send-code') === null
    && document.getElementById('login-verify') === null
    && document.getElementById('login-resend') === null
    && document.getElementById('login-back') === null);
  check('guest entry gone (bug #23)', document.getElementById('login-guest') === null
    && !html.includes('login-guest') && !appJs.includes("savedLogin === 'guest'"));
  // Visibility toggle flips the input type (inline SVG eye, no font glyph).
  document.getElementById('login-password-visibility').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('password visibility toggle shows the password (bug #23)',
    document.getElementById('login-password').type === 'text');
  document.getElementById('login-password-visibility').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('password visibility toggle hides it again (bug #23)',
    document.getElementById('login-password').type === 'password');
  // Client-side validation: empty username / short password stay on login.
  document.getElementById('login-identity').value = '';
  document.getElementById('login-password').value = '';
  document.getElementById('login-password-submit').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('empty username is rejected (bug #23)',
    document.getElementById('screen-login').classList.contains('active'));
  document.getElementById('login-identity').value = 'app_test';
  document.getElementById('login-password').value = '123';
  document.getElementById('login-password-submit').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('password shorter than 4 chars is rejected (bug #23)',
    document.getElementById('screen-login').classList.contains('active'));
  // Real login (mocked panel): wrong password → Persian error, stays on login.
  document.getElementById('login-identity').value = 'app_test';
  document.getElementById('login-password').value = 'wrongpass';
  document.getElementById('login-password-submit').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('wrong password stays on login with a Persian error',
    document.getElementById('screen-login').classList.contains('active')
    && document.getElementById('login-error').textContent.includes('نام کاربری یا رمز عبور اشتباه است'));
  // device_locked → the force button appears; force login switches devices.
  document.getElementById('login-identity').value = 'test_meta';
  document.getElementById('login-password').value = 'whatever1234';
  document.getElementById('login-password-submit').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('device_locked shows the force-login button',
    document.getElementById('screen-login').classList.contains('active')
    && !document.getElementById('login-force-btn').classList.contains('hidden')
    && document.getElementById('login-error').textContent.includes('دستگاه دیگری'));
  document.getElementById('login-force-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('force login switches devices and shows home',
    document.getElementById('screen-home').classList.contains('active')
    && !document.getElementById('bottom-nav').classList.contains('hidden'));
  // Back to the app_test account with the real password.
  document.querySelector('[data-nav="profile"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.getElementById('logout-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  document.getElementById('login-identity').value = 'app_test';
  document.getElementById('login-password').value = 'TestMeta-2026!';
  document.getElementById('login-password-submit').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('username + password signs in and shows home (bug #23)',
    document.getElementById('screen-home').classList.contains('active')
    && !document.getElementById('bottom-nav').classList.contains('hidden'));
  check('login stores the JWT (bug #23)', window.localStorage.getItem('meta-vpn-token') === 'mock-token');
  check('profile shows the real plan after login',
    document.getElementById('profile-username').textContent === 'app_test'
    && document.getElementById('profile-plan-text').textContent.includes('STARTER'));

  // 16. REDO round 2 (items 14–19) — one item at a time, run #9 look preserved
  // 14 — text fonts local, Tailwind Play CDN stays
  check('no Google Fonts text links in index.html (bug #14)',
    !html.includes('fonts.googleapis.com') && !html.includes('fonts.gstatic.com'));
  // ROUND 4, item 22 — Tailwind is precompiled; the Play CDN is gone.
  check('Tailwind Play CDN gone (bug #22)', !html.includes('cdn.tailwindcss.com'));
  check('no inline tailwind.config script remains (bug #22)', !html.includes('tailwind.config ='));
  check('precompiled tailwind.css is the only stylesheet (bug #22)',
    html.includes('<link rel="stylesheet" href="tailwind.css">') && !html.includes('href="styles.css"'));
  const builtCssPath = path.join(root, 'www', 'tailwind.css');
  const builtCssExists = fs.existsSync(builtCssPath);
  check('precompiled www/tailwind.css exists — run `npm run build:css` (bug #22)', builtCssExists);
  const builtCss = builtCssExists ? fs.readFileSync(builtCssPath, 'utf-8') : '';
  check('precompiled CSS has core utilities (bug #22)',
    builtCss.includes('.bg-surface') && builtCss.includes('.dark\\:bg-surface-dim')
    && builtCss.includes('.text-\\[20px\\]') && builtCss.includes('.bg-\\[var\\(--mv-surface-glass\\)\\]'));
  const tailwindConfig = fs.readFileSync(path.join(root, 'tailwind.config.js'), 'utf-8');
  check('tailwind.config.js keeps darkMode class + content scan (bug #22)',
    tailwindConfig.includes('darkMode: "class"') && tailwindConfig.includes("'./www/index.html'")
    && tailwindConfig.includes("'./www/app.js'"));
  const pkg = JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf-8'));
  check('package.json has build:css script + tailwindcss devDependency (bug #22)',
    pkg.scripts && pkg.scripts['build:css'] === 'tailwindcss -i www/styles.css -o www/tailwind.css'
    && pkg.devDependencies && pkg.devDependencies.tailwindcss);
  const workflow = fs.readFileSync(path.join(root, '.github', 'workflows', 'android.yml'), 'utf-8');
  check('workflow builds Tailwind CSS before cap sync (bug #22)',
    workflow.includes('npm run build:css')
    && workflow.indexOf('npm run build:css') < workflow.indexOf('npx cap sync android'));
  const gitignore = fs.readFileSync(path.join(root, '.gitignore'), 'utf-8');
  check('www/tailwind.css is gitignored (bug #22)', gitignore.includes('www/tailwind.css'));
  for (const f of ['vazirmatn-arabic.woff2', 'vazirmatn-latin.woff2', 'plus-jakarta-sans-latin.woff2']) {
    const buf = fs.readFileSync(path.join(root, 'www', 'fonts', f));
    check(`bundled text font ${f} is a woff2`, buf.length > 1000 && buf.slice(0, 4).toString() === 'wOF2', `${buf.length} bytes`);
  }
  check('@font-face for Vazirmatn + Plus Jakarta Sans with font-display: swap',
    css.includes("font-family: 'Vazirmatn'") && css.includes("font-family: 'Plus Jakarta Sans'") && css.includes('font-display: swap'));
  check('splash lasts 3s (bug #14)', appJs.includes('}, 3000);'));
  // 15 — splash glow element present (layout + fade covered in section 15)
  check('splash has glow element (bug #15)', document.querySelector('.mv-splash-glow') !== null);
  // 17 — M mark everywhere, shield gone
  check('9 M-mark gradients (splash, login, home header, 5 sub-headers, change-password)',
    document.querySelectorAll('linearGradient[id^="mv-m-grad"]').length === 9,
    `found ${document.querySelectorAll('linearGradient[id^="mv-m-grad"]').length}`);
  check('no shield SVG path remains (item #17)', !html.includes('M12 2l8 3v6c0 5-3.5 9.4'));
  check('no shield ligature remains',
    [...document.querySelectorAll('.material-symbols-outlined')].every((el) => el.textContent.trim() !== 'shield'));
  check('bottom-nav home tab uses inline home SVG',
    document.querySelector('[data-nav="home"] svg') !== null);
  // 18 — accent specificity + paler palettes + leftover greens
  check('light accent selectors use :root[data-accent] (bug #18)',
    ['blue', 'violet', 'orange', 'rose', 'teal'].every((a) => css.includes(`:root[data-accent="${a}"]`)));
  check('no bare [data-accent] light selector remains',
    !/^\[data-accent="/m.test(css));
  check('paler light palettes (blue + violet)',
    css.includes('--mv-primary: #2563eb; --mv-primary-container: #3b82f6;')
    && css.includes('--mv-primary: #7c3aed; --mv-primary-container: #8b5cf6;'));
  check('no hardcoded green on accent surfaces (bug #18 ext)',
    !css.includes('rgba(0, 108, 76') && !css.includes('rgba(45, 190, 140'));
  check('accent surfaces use accent tokens',
    css.includes('color-mix(in srgb, var(--mv-primary-container) 8%, #ffffff)'));
  const barCalls = (appJs.match(/applySystemBars\(\)/g) || []).length;
  check('applySystemBars re-applied on accent change + splash hide (bugs #2/#18)',
    barCalls >= 5, `${barCalls} occurrences`);
  // 19 — rings modest bump only
  check('connected rippling rings modest 68% (bug #19)',
    css.includes('--mv-primary-container) 68%, transparent'));
  check('no round-2 88% ring opacity', !css.includes(') 88%, transparent'));
  // 16 — scroll hardening (layout verified separately in real Chromium)
  // ROUND 4: the document never scrolls; each screen is its own fixed-height
  // scroller (old WebView on the user's POCO X3 would not scroll the document).
  check('document never scrolls; screens are fixed-height scrollers (bug #16)',
    css.includes('html, body { width: 100%; max-width: 100%; overflow: hidden; margin: 0; padding: 0; }')
    && css.includes('.screen.active { display: flex; height: 100vh; height: 100dvh; overflow-y: auto; }'));
  check('no touch-action declaration that could break the chips row (bug #16)',
    !/touch-action\s*:/.test(css));
  // ROUND 4, item 21 — connected inner disc fades out in light mode.
  check('power disc span carries .power-disc class (bug #21)',
    document.querySelector('#power-btn .power-disc') !== null);
  check('connected disc is transparent (bug #21)',
    css.includes('#power-btn.mv-btn-connected .power-disc')
    && css.includes('background: transparent; border-color: transparent;'));
  // ROUND 4, item 24 — neutral surfaces take a pale tint of the accent.
  // The disconnected power disc keeps its pale bg (intentional — it fades
  // out only when connected, bug #21); the page surfaces below must not.
  check('no hardcoded mint page background in index.html (bug #24)',
    !html.includes('bg-[#f0fcf6] dark:bg-[#0b1512]') && !html.includes('bg-[#f0fcf6]/80')
    && !html.includes('bg-surface/85') && !html.includes('hover:bg-[#e4f1ea]')
    && !html.includes('bg-[#e4f1ea]') && !html.includes('from-[#e4f1ea]'));
  check('no hardcoded mint track in app.js (bug #24)', !appJs.includes('bg-[#e4f1ea]'));
  check('system-bars fallback is the only hardcoded mint left in app.js (bug #24)',
    (appJs.match(/#f0fcf6/g) || []).length === 1
    && appJs.includes("|| (dark ? '#0b1512' : '#f0fcf6')"));
  check('surface-glass token defined; frosted headers use it (bug #24)',
    html.includes('--mv-surface-glass:') && html.includes('bg-[var(--mv-surface-glass)]'));
  check('body uses the surface token, not a hardcoded color (bug #24)',
    html.includes('bg-surface dark:bg-surface-dim'));
  const lightTint = (css.match(/--mv-surface: color-mix\(in srgb, var\(--mv-primary-container\) 6%, #ffffff\);/g) || []).length;
  check('all 5 light accents tint surfaces pale (bug #24)', lightTint === 5, `${lightTint}/5`);
  const darkTint = (css.match(/--mv-surface: color-mix\(in srgb, var\(--mv-primary\) 7%, #0f1715\);/g) || []).length;
  check('all 5 dark accents tint surfaces but stay dark (bug #24)', darkTint === 5, `${darkTint}/5`);
  check('mint has no surface override — its surfaces stay exactly as now (bug #24)',
    !css.includes('[data-accent="mint"]'));

  // 17. WISH 30 — first-run guided tour (shown once after the first login;
  // section 15's login happened with the flag absent, so it is open now)
  check('tour overlay exists (wish #30)', !!document.getElementById('tour-overlay'));
  check('tour shows after first login (wish #30)', !document.getElementById('tour-overlay').classList.contains('hidden'));
  check('tour step 1 on home, power button target (wish #30)',
    document.getElementById('screen-home').classList.contains('active')
    && document.getElementById('tour-ring').dataset.tourTarget === '#power-btn');
  check('tour card shows step 1 of 3 (wish #30)',
    document.getElementById('tour-step-label').textContent.includes('۱ از ۳')
    && document.getElementById('tour-text').textContent.includes('دکمه‌ی پاور'));
  document.getElementById('tour-next').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tour step 2 on servers, server-row target (wish #30)',
    document.getElementById('screen-servers').classList.contains('active')
    && document.getElementById('tour-ring').dataset.tourTarget.includes('[data-server]'));
  check('tour step 2 does not connect (wish #30)',
    document.getElementById('home-title').textContent === 'غیرفعال');
  document.getElementById('tour-next').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tour step 3 on settings, theme control target (wish #30)',
    document.getElementById('screen-settings').classList.contains('active')
    && document.getElementById('tour-ring').dataset.tourTarget === '#theme-segmented');
  check('last step button says تمام (wish #30)',
    document.getElementById('tour-next').textContent.trim() === 'تمام');
  document.getElementById('tour-next').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tour hidden after تمام (wish #30)', document.getElementById('tour-overlay').classList.contains('hidden'));
  check('tour flag set after completion (wish #30)', window.localStorage.getItem('meta-vpn-tour-done') === '1');
  // Replay row in Settings restarts the tour from step 1.
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.getElementById('tour-replay-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('replay row restarts tour at step 1 (wish #30)',
    !document.getElementById('tour-overlay').classList.contains('hidden')
    && document.getElementById('screen-home').classList.contains('active')
    && document.getElementById('tour-step-label').textContent.includes('۱ از ۳'));
  document.getElementById('tour-skip').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('skip hides the tour (wish #30)', document.getElementById('tour-overlay').classList.contains('hidden'));
  // With the flag set, a later login shows no tour.
  document.querySelector('[data-nav="profile"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.getElementById('logout-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  document.getElementById('login-identity').value = 'app_test';
  document.getElementById('login-password').value = 'TestMeta-2026!';
  document.getElementById('login-password-submit').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('tour does NOT show when the flag is set (wish #30)',
    document.getElementById('tour-overlay').classList.contains('hidden')
    && document.getElementById('screen-home').classList.contains('active'));

  // 18. WISH 31 — پیام‌های روز inbox (real panel notifications, mocked
  // here; the live broadcast + targeted + read flow is asserted in the
  // Chromium harness). Read state is server-side now: opening the inbox
  // refreshes it but marks nothing read — tapping an item does.
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('messages row exists in settings (wish #31)', !!document.getElementById('messages-row-btn'));
  check('unread badge shows ۱ for the real notification (wish #31)',
    !document.getElementById('messages-unread-badge').classList.contains('hidden')
    && document.getElementById('messages-unread-badge').textContent.trim() === '۱');
  document.getElementById('messages-row-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('messages row opens messages screen (wish #31)', document.getElementById('screen-messages').classList.contains('active'));
  // MPL-2.0 — licenses row in Settings opens the attribution screen and
  // names Xray-core (the tunnel core) + the repo source.
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('licenses row exists in settings (MPL)', !!document.getElementById('licenses-row-btn'));
  document.getElementById('licenses-row-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('licenses row opens licenses screen (MPL)', document.getElementById('screen-licenses').classList.contains('active'));
  check('licenses screen names Xray-core + MPL-2.0 + repo (MPL)',
    document.getElementById('screen-licenses').textContent.includes('Xray-core')
    && document.getElementById('screen-licenses').textContent.includes('MPL-2.0')
    && document.getElementById('screen-licenses').textContent.includes('chockcloll-commits/meta_vpn'));
  document.getElementById('licenses-back-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('licenses back returns to settings (MPL)', document.getElementById('screen-settings').classList.contains('active'));
  check('real notification renders in the list (wish #31)',
    document.getElementById('messages-list').textContent.includes('به Meta VPN خوش آمدید')
    && document.getElementById('messages-empty').classList.contains('hidden'));
  check('unread item carries an unread dot (wish #31)',
    document.querySelector('[data-notification-id="1"] .mv-unread-dot') !== null);
  check('opening the inbox does NOT mark read by itself (wish #31)',
    !document.getElementById('messages-unread-badge').classList.contains('hidden'));
  document.querySelector('[data-notification-id="1"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(100);
  check('tapping an item marks it read on the server (wish #31)',
    mockFetch.readPosts.includes(1));
  check('tapping an item clears the badge (wish #31)',
    document.getElementById('messages-unread-badge').classList.contains('hidden'));
  check('read item loses its unread dot (wish #31)',
    document.querySelector('[data-notification-id="1"] .mv-unread-dot') === null);
  document.getElementById('messages-back-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('back returns to settings (wish #31)', document.getElementById('screen-settings').classList.contains('active'));

  // 19. WISH 32 — adblock + direct routing for Iranian sites
  check('adblock toggle exists (wish #32)', !!document.getElementById('setting-adblock'));
  check('direct-ir toggle exists (wish #32)', !!document.getElementById('setting-direct-ir'));
  const adToggle = document.getElementById('setting-adblock');
  check('adblock defaults to off (wish #32)', adToggle.checked === false);
  adToggle.checked = true;
  adToggle.dispatchEvent(new window.Event('change', { bubbles: true }));
  check('adblock state persists in localStorage (wish #32)', window.localStorage.getItem('meta-vpn-adblock') === '1');
  const irToggle = document.getElementById('setting-direct-ir');
  check('direct-ir defaults to off (wish #32)', irToggle.checked === false);
  irToggle.checked = true;
  irToggle.dispatchEvent(new window.Event('change', { bubbles: true }));
  check('direct-ir state persists in localStorage (wish #32)', window.localStorage.getItem('meta-vpn-direct-ir') === '1');

  // 20. WISH 20 v2 — in-app color palette ("مداد رنگی"): a bottom sheet
  // (SV square + hue strip + live preview + shades), NOT the native OS
  // color sheet (v1 was rejected as ugly). The draft lives only in the
  // sheet until «تأیید»; «لغو» discards it. jsdom cannot resolve
  // stylesheet custom properties in getComputedStyle (proven: switching
  // to blue leaves --mv-primary at the mint value), so jsdom checks
  // assert the generated palette + wiring here; REAL computed
  // --mv-primary in light AND dark is asserted in the Chromium harness
  // (color-palette-verification/harness.mjs, palette mode).
  const swatch = document.getElementById('accent-custom-swatch');
  const sheet = document.getElementById('palette-sheet');
  check('custom pencil entry exists (wish #20 v2)', !!swatch);
  check('palette sheet exists, hidden by default (wish #20 v2)', !!sheet && sheet.classList.contains('hidden'));
  check('no native color input anywhere (wish #20 v2)', !document.querySelector('input[type="color"]'));
  check('pencil icon shown on the entry while a preset is active (wish #20 v2)',
    !!swatch.querySelector('.mv-custom-pencil') && !swatch.querySelector('.mv-custom-pencil').classList.contains('hidden'));
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  swatch.dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tapping the pencil opens the palette sheet (wish #20 v2)', !sheet.classList.contains('hidden'));
  const hexLabel = document.getElementById('palette-preview-hex');
  const preview = document.getElementById('palette-preview');
  check('live preview shows the current accent hex (wish #20 v2)',
    hexLabel && hexLabel.textContent.trim() === '#2DBE8C'
    && (preview.style.background === '#2dbe8c' || preview.style.background.includes('45, 190, 140')));
  check('five suggested shades rendered (wish #20 v2)',
    document.querySelectorAll('#palette-shades .palette-shade').length === 5);
  // Drag the SV square: stub the rect (jsdom has no layout) and dispatch
  // the pointer event the sheet listens for.
  const sv = document.getElementById('palette-sv');
  sv.getBoundingClientRect = () => ({ left: 0, top: 0, width: 200, height: 200, right: 200, bottom: 200, x: 0, y: 0 });
  const downType = typeof window.PointerEvent !== 'undefined' ? 'pointerdown' : 'mousedown';
  sv.dispatchEvent(new window.MouseEvent(downType, { clientX: 200, clientY: 0, bubbles: true }));
  // Top-right corner = full saturation + full brightness at the mint hue.
  check('dragging the SV square updates the live preview + hex (wish #20 v2)',
    hexLabel.textContent.trim() !== '#2DBE8C'
    && hexLabel.textContent.trim().startsWith('#00FF')
    && document.getElementById('palette-sv-thumb').style.left === '100%'
    && document.getElementById('palette-sv-thumb').style.top === '0%');
  // Drag the hue strip to blue.
  const hue = document.getElementById('palette-hue');
  hue.getBoundingClientRect = () => ({ left: 0, top: 0, width: 360, height: 16, right: 360, bottom: 16, x: 0, y: 0 });
  hue.dispatchEvent(new window.MouseEvent(downType, { clientX: 240, clientY: 8, bubbles: true }));
  check('dragging the hue strip changes the hue (wish #20 v2)',
    hexLabel.textContent.trim() === '#0000FF');
  // A suggested shade sets the draft.
  document.querySelector('#palette-shades .palette-shade').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tapping a suggested shade updates the draft (wish #20 v2)',
    hexLabel.textContent.trim() !== '#0000FF' && hexLabel.textContent.trim().startsWith('#'));
  // Cancel discards: sheet closes, accent + storage untouched.
  document.getElementById('palette-cancel').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('cancel closes the sheet without applying (wish #20 v2)',
    sheet.classList.contains('hidden')
    && document.documentElement.dataset.accent === 'mint'
    && window.localStorage.getItem('meta-vpn-accent') !== 'custom');
  // Reopen, pick violet, confirm: applies + persists.
  swatch.dispatchEvent(new window.Event('click', { bubbles: true }));
  sv.dispatchEvent(new window.MouseEvent(downType, { clientX: 170, clientY: 50, bubbles: true }));
  hue.dispatchEvent(new window.MouseEvent(downType, { clientX: 280, clientY: 8, bubbles: true }));
  const pickedHex = hexLabel.textContent.trim().toLowerCase();
  document.getElementById('palette-confirm').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('confirm closes the sheet and applies the custom accent (wish #20 v2)',
    sheet.classList.contains('hidden') && document.documentElement.dataset.accent === 'custom');
  const customStyle = document.getElementById('mv-custom-accent');
  check('generated custom palette style exists (wish #20 v2)', !!customStyle);
  check('custom palette carries the picked color as container (wish #20 v2)',
    customStyle && customStyle.textContent.includes(`--mv-primary-container:${pickedHex}`));
  check('custom palette has light + dark rules with item-24 surfaces (wish #20 v2)',
    customStyle && customStyle.textContent.includes(':root[data-accent="custom"]')
    && customStyle.textContent.includes('.dark[data-accent="custom"]')
    && /--mv-surface:color-mix\(in srgb, #[0-9a-f]{6} 6%, #ffffff\)/.test(customStyle.textContent)
    && customStyle.textContent.includes('color-mix(in srgb, var(--mv-primary) 7%, #0f1715)'));
  check('custom accent persists in localStorage (wish #20 v2)',
    window.localStorage.getItem('meta-vpn-accent') === 'custom'
    && window.localStorage.getItem('meta-vpn-custom-color') === pickedHex);
  check('entry shows the picked color while custom is active (wish #20 v2)',
    swatch.style.background === pickedHex
    || swatch.style.background.includes(`${parseInt(pickedHex.slice(1, 3), 16)}, ${parseInt(pickedHex.slice(3, 5), 16)}, ${parseInt(pickedHex.slice(5, 7), 16)}`));
  check('pencil hidden, check shown on the entry while custom is active (wish #20 v2)',
    swatch.querySelector('.mv-custom-pencil').classList.contains('hidden')
    && !swatch.querySelector('.mv-accent-check').classList.contains('hidden'));
  check('exactly one accent check visible, on the custom entry (wish #20 v2)',
    visibleChecks().length === 1
    && visibleChecks()[0].closest('[data-accent-btn]').dataset.accentBtn === 'custom');
  // Dark mode: the same pick also re-themes dark (dark rule present).
  document.querySelector('[data-theme-btn="dark"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  swatch.dispatchEvent(new window.Event('click', { bubbles: true }));
  hue.getBoundingClientRect = () => ({ left: 0, top: 0, width: 360, height: 16, right: 360, bottom: 16, x: 0, y: 0 });
  hue.dispatchEvent(new window.MouseEvent(downType, { clientX: 10, clientY: 8, bubbles: true }));
  const darkHex = hexLabel.textContent.trim().toLowerCase();
  document.getElementById('palette-confirm').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('custom palette re-derives in dark mode (wish #20 v2)',
    document.documentElement.classList.contains('dark')
    && customStyle.textContent.includes(`--mv-primary-container:${darkHex}`)
    && customStyle.textContent.includes('.dark[data-accent="custom"]'));
  document.querySelector('[data-theme-btn="light"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  // Persistence across a reload: fresh JSDOM seeded with the stored keys.
  const dom2 = new JSDOM(html, {
    url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
    runScripts: 'dangerously', beforeParse(window2) { window2.tailwind = { config: {} }; window2.fetch = mockFetch; },
  });
  const win2 = dom2.window; const doc2 = win2.document;
  vm.runInContext(appJs, dom2.getInternalVMContext());
  win2.localStorage.setItem('meta-vpn-token', 'mock-token');
  win2.localStorage.setItem('meta-vpn-identity', 'app_test');
  win2.localStorage.setItem('meta-vpn-accent', 'custom');
  win2.localStorage.setItem('meta-vpn-custom-color', '#7c3aed');
  doc2.dispatchEvent(new win2.Event('DOMContentLoaded'));
  check('custom color restores across reload (wish #20 v2)',
    doc2.documentElement.dataset.accent === 'custom'
    && !!doc2.getElementById('mv-custom-accent')
    && doc2.getElementById('mv-custom-accent').textContent.includes('--mv-primary-container:#7c3aed'));
  // Switching to a preset clears the custom state.
  document.querySelector('[data-accent-btn="mint"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('switching to a preset clears the custom state (wish #20 v2)',
    document.documentElement.dataset.accent === 'mint'
    && customStyle.textContent === ''
    && window.localStorage.getItem('meta-vpn-accent') === 'mint');
  check('mint default unchanged (wish #20 v2)',
    !css.includes('[data-accent="custom"]')
    && html.includes('--mv-primary-container: #2dbe8c'));

  // 21. Panel wiring — real API, no simulation left
  check('API base points at the live Meta panel',
    appJs.includes("const API_BASE = 'https://meta-api.zaramoklo.workers.dev/meta-api'"));
  check('login goes through POST /auth/login (not a local check)',
    appJs.includes("api.request('/auth/login'"));
  check('server list comes from GET /servers',
    appJs.includes("api.request('/servers'"));
  check('legacy GET /messages helper stays available (inbox no longer uses it)',
    appJs.includes("api.request('/messages'"));
  check('inbox reads GET /api/v2/notifications (not the legacy /messages)',
    appJs.includes("api.request('/api/v2/notifications'"));
  check('inbox marks read via POST /api/v2/notifications/:id/read',
    appJs.includes("/api/v2/notifications/${encodeURIComponent(id)}/read"));
  check('settings sync uses GET + POST /api/v2/settings',
    appJs.includes("api.request('/api/v2/settings'"));
  check('forced update reads GET /api/v2/splash',
    appJs.includes("api.request('/api/v2/splash'"));
  check('FCM token posts to /api/v2/fcm-token',
    appJs.includes("api.request('/api/v2/fcm-token'"));
  check('redeem posts form-encoded to /off-code-check',
    appJs.includes("api.request('/off-code-check'") && appJs.includes('form: true'));
  check('connect calls POST /connect with the server id',
    appJs.includes("api.request('/connect'") && appJs.includes('server_id: serverId'));
  check('session is validated via GET /auth/user on start',
    appJs.includes("api.request('/auth/user'"));
  check('JWT is stored under meta-vpn-token',
    appJs.includes("localStorage.setItem('meta-vpn-token'"));
  check('device id persists in localStorage (one id per install)',
    window.localStorage.getItem('meta-vpn-device-id') !== null);
  check('no fake sample servers left in app.js',
    !appJs.includes('frankfurt-01') && !appJs.includes('Frankfurt')
    && !appJs.includes('۱۶ سرور') && !appJs.includes('const COUNTRIES = ['));
  check('no fake invite code left in app.js',
    !appJs.includes('META-4812') && !appJs.includes('clipboard.writeText'));
  check('invite button points at the reseller instead of a fake code',
    appJs.includes('کد دعوت شخصی شما را نماینده‌ی فروش صادر می‌کند'));
  // Dead token drops to the login screen (fresh JSDOM, bad token).
  const dom3 = new JSDOM(html, {
    url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
    runScripts: 'dangerously',
    beforeParse(window3) { window3.tailwind = { config: {} }; window3.fetch = mockFetch; },
  });
  const win3 = dom3.window; const doc3 = win3.document;
  vm.runInContext(appJs, dom3.getInternalVMContext());
  win3.localStorage.setItem('meta-vpn-token', 'dead-token');
  win3.localStorage.setItem('meta-vpn-identity', 'app_test');
  doc3.dispatchEvent(new win3.Event('DOMContentLoaded'));
  await sleep(100);
  check('dead token drops back to the login screen',
    doc3.getElementById('screen-login').classList.contains('active')
    && win3.localStorage.getItem('meta-vpn-token') === null);
  // Android must allow the cleartext HTTP API base (owner chose HTTP + IP).
  const manifest = fs.readFileSync(path.join(root, 'android', 'app', 'src', 'main', 'AndroidManifest.xml'), 'utf-8');
  check('AndroidManifest allows cleartext traffic for the HTTP API base',
    manifest.includes('android:usesCleartextTraffic="true"'));

  // 22. Empty server list (panel with no upstreams yet) — the honest empty
  // state must still work even now that the live panel HAS servers.
  mockFetch.emptyServers = true;
  const dom4 = new JSDOM(html, {
    url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
    runScripts: 'dangerously',
    beforeParse(window4) { window4.tailwind = { config: {} }; window4.fetch = mockFetch; },
  });
  const win4 = dom4.window; const doc4 = win4.document;
  vm.runInContext(appJs, dom4.getInternalVMContext());
  win4.localStorage.setItem('meta-vpn-token', 'mock-token');
  win4.localStorage.setItem('meta-vpn-identity', 'app_test');
  doc4.dispatchEvent(new win4.Event('DOMContentLoaded'));
  await sleep(100);
  check('empty server list shows the honest empty state',
    doc4.getElementById('country-list').textContent.includes('هنوز سروری از سمت متا اضافه نشده است'));
  check('empty server list counts ۰ کشور • ۰ سرور',
    doc4.getElementById('servers-count').textContent.includes('۰ کشور'));
  check('home card shows the no-server state when the list is empty',
    doc4.getElementById('home-server-name').textContent.includes('سروری در دسترس نیست'));
  doc4.getElementById('power-btn').dispatchEvent(new win4.Event('click', { bubbles: true }));
  await sleep(100);
  check('power tap with no servers shows the honest no-server toast',
    doc4.getElementById('toast-message').textContent.includes('سروری برای اتصال در دسترس نیست')
    && doc4.getElementById('home-title').textContent === 'غیرفعال');
  mockFetch.emptyServers = false;

  // 23. Native tunnel bridge (MetaVpn Capacitor plugin) — mocked, because
  // jsdom has no Android runtime. The mock plugin records calls and
  // resolves connect; /connect returns a (mock) encrypted config here.
  // Section 19's toggle tests mutated MOCK_SETTINGS; reset so the tunnel
  // harness starts from the server defaults (adblock/direct-ir off).
  Object.assign(MOCK_SETTINGS, { adblock: false, direct_ir: false, kill_switch: false, auto_connect: true });
  mockFetch.connectInfo = 'MOCK-ENCRYPTED-INFO';
  const pluginCalls = { connect: [], disconnect: 0, setOptions: [], statusListeners: [] };
  let mockStatus = {
    state: 'connected', uplinkTotal: 1048576, downlinkTotal: 2097152,
    uplinkRate: 10240, downlinkRate: 20480, error: null, remainingGb: 9.5,
  };
  const dom5 = new JSDOM(html, {
    url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
    runScripts: 'dangerously',
    beforeParse(window5) {
      window5.tailwind = { config: {} };
      window5.fetch = mockFetch;
      window5.Capacitor = {
        isNativePlatform: () => true,
        Plugins: {
          MetaVpn: {
            connect: async (opts) => { pluginCalls.connect.push(opts); return { state: 'connected' }; },
            disconnect: async () => { pluginCalls.disconnect += 1; return { state: 'disconnected' }; },
            getStatus: async () => ({ ...mockStatus }),
            setOptions: async (opts) => { pluginCalls.setOptions.push(opts); return {}; },
            addListener: (event, cb) => { pluginCalls.statusListeners.push({ event, cb }); return { remove: () => {} }; },
          },
        },
      };
    },
  });
  const win5 = dom5.window; const doc5 = win5.document;
  vm.runInContext(appJs, dom5.getInternalVMContext());
  win5.localStorage.setItem('meta-vpn-token', 'mock-token');
  win5.localStorage.setItem('meta-vpn-identity', 'app_test');
  doc5.dispatchEvent(new win5.Event('DOMContentLoaded'));
  await sleep(100);
  check('tunnel harness: logged in with a real server list',
    doc5.getElementById('home-server-name').textContent.includes('آلمان'));
  doc5.getElementById('power-btn').dispatchEvent(new win5.Event('click', { bubbles: true }));
  check('tunnel: power tap enters connecting state',
    doc5.getElementById('home-title').textContent === 'در حال اتصال...');
  await sleep(100);
  check('tunnel: native connect resolves → home shows متصل',
    doc5.getElementById('home-title').textContent === 'متصل');
  check('tunnel: plugin.connect got the encrypted blob + token + settings',
    pluginCalls.connect.length === 1
    && pluginCalls.connect[0].config === 'MOCK-ENCRYPTED-INFO'
    && pluginCalls.connect[0].token === 'mock-token'
    && pluginCalls.connect[0].serverId === '11'
    && pluginCalls.connect[0].adblock === false
    && pluginCalls.connect[0].directIr === false);
  check('tunnel: status listener subscribed (vpnStatus)',
    pluginCalls.statusListeners.some((l) => l.event === 'vpnStatus'));
  await sleep(1100);
  check('tunnel: connected timer ticks (1 s)',
    doc5.getElementById('home-timer').textContent === '۰۰:۰۰:۰۱');
  check('tunnel: live speed readout appears in the server card',
    doc5.getElementById('home-server-ping').textContent.includes('↓')
    && doc5.getElementById('home-server-ping').textContent.includes('کیلوبایت/ثانیه'));
  check('tunnel: remaining GB from native status updates the profile',
    doc5.getElementById('profile-usage').textContent.includes('۰.۵'));
  check('plan elements (metered): NO volume card on Home (account section only)',
    doc5.getElementById('home-plan-card') === null
    && doc5.getElementById('home-plan-type') === null
    && doc5.getElementById('home-plan-bar') === null);
  check('plan elements (metered): profile usage bar tracks live tunnel metering (0.5/10 = 5%)',
    !doc5.getElementById('profile-usage-bar-wrap').classList.contains('hidden')
    && doc5.getElementById('profile-usage-bar').style.width === '5%'
    && doc5.getElementById('profile-usage-text').textContent.includes('۰.۵')
    && doc5.getElementById('profile-usage-text').textContent.includes('۱۰'));
  const adblock5 = doc5.getElementById('setting-adblock');
  adblock5.checked = true;
  adblock5.dispatchEvent(new win5.Event('change', { bubbles: true }));
  await sleep(50);
  check('tunnel: adblock toggle syncs live to the native tunnel',
    pluginCalls.setOptions.length >= 1 && pluginCalls.setOptions[pluginCalls.setOptions.length - 1].adblock === true);
  check('tunnel: kill-switch toggle exists in Settings',
    doc5.getElementById('setting-killswitch') !== null);
  doc5.getElementById('power-btn').dispatchEvent(new win5.Event('click', { bubbles: true }));
  await sleep(100);
  check('tunnel: power tap while connected disconnects',
    doc5.getElementById('home-title').textContent === 'غیرفعال'
    && doc5.getElementById('home-timer').textContent === '۰۰:۰۰:۰۰');
  check('tunnel: plugin.disconnect called once',
    pluginCalls.disconnect === 1);
  // Native permission error: VpnService consent needed → honest toast.
  win5.Capacitor.Plugins.MetaVpn.connect = async () => {
    throw { code: 'vpn_permission_required', message: 'VPN permission required' };
  };
  doc5.getElementById('power-btn').dispatchEvent(new win5.Event('click', { bubbles: true }));
  await sleep(100);
  check('tunnel: VPN-permission rejection stays disconnected with an honest toast',
    doc5.getElementById('home-title').textContent === 'غیرفعال'
    && doc5.getElementById('toast-message').textContent.includes('اجازهٔ VPN'));

  // 23b. Settings audit (2026-12-09): EVERY tunnel toggle must (1) persist
  // locally, (2) POST to the panel, AND (3) call Tunnel.setOptions live
  // with the correct payload — a toggle that only flips a checkbox is
  // cosmetic, not real.
  const toggleLive = async (id, jsKey, serverKey, value) => {
    mockFetch.settingsPosts.length = 0;
    const el = doc5.getElementById(id);
    el.checked = value;
    el.dispatchEvent(new win5.Event('change', { bubbles: true }));
    await sleep(80);
    const last = pluginCalls.setOptions[pluginCalls.setOptions.length - 1];
    const posted = mockFetch.settingsPosts.some((p) => p[serverKey] === value);
    const storedKey = { adblock: 'meta-vpn-adblock', directIr: 'meta-vpn-direct-ir', killSwitch: 'meta-vpn-killswitch', autoConnect: 'meta-vpn-autoconnect' }[jsKey];
    return last && last[jsKey] === value && posted
      && win5.localStorage.getItem(storedKey) === (value ? '1' : '0');
  };
  check('tunnel: direct-ir toggle → setOptions + POST + local (real, not cosmetic)',
    await toggleLive('setting-direct-ir', 'directIr', 'direct_ir', true));
  check('tunnel: kill-switch toggle → setOptions + POST + local (real, not cosmetic)',
    await toggleLive('setting-killswitch', 'killSwitch', 'kill_switch', true));
  check('tunnel: auto-connect toggle → setOptions + POST + local (real, not cosmetic)',
    await toggleLive('setting-auto-connect', 'autoConnect', 'auto_connect', false));
  check('tunnel: adblock-off also pushes a false payload live (not just on)',
    await toggleLive('setting-adblock', 'adblock', 'adblock', false));

  mockFetch.connectInfo = null;

  // 24. Unlimited plans — the panel returns is_unlimited + null GB caps;
  // the app must show نامحدود (never a 0 GB cap or "used up"), keep showing
  // the real used GB under «مصرف این دوره», and connect normally (no quota
  // gate). A native status with remainingGb null must not overwrite it.
  mockFetch.connectInfo = 'MOCK-ENCRYPTED-INFO';
  const dom6 = new JSDOM(html, {
    url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
    runScripts: 'dangerously',
    beforeParse(window6) {
      window6.tailwind = { config: {} };
      window6.fetch = mockFetch;
      window6.Capacitor = {
        isNativePlatform: () => true,
        Plugins: {
          MetaVpn: {
            connect: async () => ({ state: 'connected' }),
            disconnect: async () => ({ state: 'disconnected' }),
            getStatus: async () => ({
              state: 'connected', uplinkTotal: 0, downlinkTotal: 0,
              uplinkRate: 0, downlinkRate: 0, error: null, remainingGb: null,
            }),
            setOptions: async () => ({}),
            addListener: () => ({ remove: () => {} }),
          },
        },
      };
    },
  });
  const win6 = dom6.window; const doc6 = win6.document;
  vm.runInContext(appJs, dom6.getInternalVMContext());
  win6.localStorage.setItem('meta-vpn-token', 'mock-token-unlimited');
  win6.localStorage.setItem('meta-vpn-identity', 'unlim_test');
  doc6.dispatchEvent(new win6.Event('DOMContentLoaded'));
  await sleep(100);
  check('unlimited: plan line shows نامحدود, not a GB cap',
    doc6.getElementById('profile-plan-text').textContent.includes('نامحدود')
    && !doc6.getElementById('profile-plan-text').textContent.includes('گیگابایت'));
  check('unlimited: usage box still shows the real used GB (consumption)',
    doc6.getElementById('profile-usage').textContent.includes('۳.۵'));
  doc6.getElementById('power-btn').dispatchEvent(new win6.Event('click', { bubbles: true }));
  await sleep(100);
  check('unlimited: power tap connects (no quota gate in the app)',
    doc6.getElementById('home-title').textContent === 'متصل');
  await sleep(1100);
  check('unlimited: native null remainingGb never overwrites نامحدود',
    doc6.getElementById('profile-plan-text').textContent.includes('نامحدود')
    && doc6.getElementById('home-timer').textContent === '۰۰:۰۰:۰۱');
  check('plan elements (unlimited): NO volume card on Home (account section only)',
    doc6.getElementById('home-plan-card') === null
    && doc6.getElementById('home-plan-type') === null
    && doc6.getElementById('home-plan-bar') === null);
  check('plan elements (unlimited): usage bar hidden, profile shows نامحدود',
    doc6.getElementById('profile-usage-bar-track').classList.contains('hidden')
    && doc6.getElementById('profile-usage-text').textContent === 'نامحدود');
  // 25. Notifications / settings sync / FCM / forced update (2026-12-09).
  // Fresh JSDOMs so the mocks can be set per case.
  const freshDom = (capacitor) => {
    const d = new JSDOM(html, {
      url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
      runScripts: 'dangerously',
      beforeParse(w) {
        w.tailwind = { config: {} };
        w.fetch = mockFetch;
        if (capacitor) w.Capacitor = capacitor;
      },
    });
    vm.runInContext(appJs, d.getInternalVMContext());
    d.window.localStorage.setItem('meta-vpn-token', 'mock-token');
    d.window.localStorage.setItem('meta-vpn-identity', 'app_test');
    d.window.document.dispatchEvent(new d.window.Event('DOMContentLoaded'));
    return d;
  };
  // 25a. Settings sync: server wins on a restored session; a toggle
  // change posts immediately.
  Object.assign(MOCK_SETTINGS, { adblock: true, direct_ir: false, kill_switch: true, auto_connect: false });
  mockFetch.settingsPosts.length = 0;
  const dom7 = freshDom();
  const win7 = dom7.window; const doc7 = win7.document;
  await sleep(150);
  check('settings sync: server values applied to the toggles on login',
    doc7.getElementById('setting-adblock').checked === true
    && doc7.getElementById('setting-killswitch').checked === true
    && doc7.getElementById('setting-direct-ir').checked === false
    && doc7.getElementById('setting-auto-connect').checked === false);
  check('settings sync: server values persisted to localStorage',
    win7.localStorage.getItem('meta-vpn-adblock') === '1'
    && win7.localStorage.getItem('meta-vpn-killswitch') === '1'
    && win7.localStorage.getItem('meta-vpn-autoconnect') === '0');
  const ir7 = doc7.getElementById('setting-direct-ir');
  ir7.checked = true;
  ir7.dispatchEvent(new win7.Event('change', { bubbles: true }));
  await sleep(50);
  check('settings sync: toggling direct-ir posts to the panel immediately',
    mockFetch.settingsPosts.some((p) => p.direct_ir === true));
  check('settings sync: toggle still persists locally',
    win7.localStorage.getItem('meta-vpn-direct-ir') === '1');
  // A failed POST keeps the local value and leaves a pending patch for
  // the next launch: simulate by making the endpoint throw once.
  const origFetch = mockFetch;
  // (mockFetch is a function declaration; wrap it via a throwing stub on
  // window.fetch instead — jsdom's beforeParse already bound it, so use
  // a fresh dom with a failing settings POST.)
  const dom7b = new JSDOM(html, {
    url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
    runScripts: 'dangerously',
    beforeParse(w) {
      w.tailwind = { config: {} };
      w.fetch = (url, opts = {}) => {
        if (String(url).includes('/api/v2/settings') && (opts.method || 'GET').toUpperCase() === 'POST') {
          return Promise.resolve({ ok: false, status: 500, json: async () => ({}) });
        }
        return origFetch(url, opts);
      };
    },
  });
  const win7b = dom7b.window; const doc7b = win7b.document;
  vm.runInContext(appJs, dom7b.getInternalVMContext());
  win7b.localStorage.setItem('meta-vpn-token', 'mock-token');
  win7b.localStorage.setItem('meta-vpn-identity', 'app_test');
  doc7b.dispatchEvent(new win7b.Event('DOMContentLoaded'));
  await sleep(150);
  const ad7b = doc7b.getElementById('setting-adblock');
  ad7b.checked = false;
  ad7b.dispatchEvent(new win7b.Event('change', { bubbles: true }));
  await sleep(100);
  check('settings sync: failed POST keeps the local value',
    win7b.localStorage.getItem('meta-vpn-adblock') === '0');
  check('settings sync: failed POST leaves a pending patch for next launch',
    JSON.parse(win7b.localStorage.getItem('meta-vpn-settings-pending') || '{}').adblock === false);
  // 25b. Notifications in a fresh session: badge + tap-to-read.
  MOCK_NOTIFICATIONS.forEach((n) => { n.read = false; });
  mockFetch.readPosts.length = 0;
  const dom7c = freshDom();
  const win7c = dom7c.window; const doc7c = win7c.document;
  await sleep(150);
  check('notifications: unread badge shows ۱ after a restored session',
    !doc7c.getElementById('messages-unread-badge').classList.contains('hidden')
    && doc7c.getElementById('messages-unread-badge').textContent.trim() === '۱');
  doc7c.getElementById('messages-row-btn').dispatchEvent(new win7c.Event('click', { bubbles: true }));
  await sleep(100);
  check('notifications: inbox renders the server title + body',
    doc7c.getElementById('messages-list').textContent.includes('به Meta VPN خوش آمدید'));
  doc7c.querySelector('[data-notification-id="1"]').dispatchEvent(new win7c.Event('click', { bubbles: true }));
  await sleep(100);
  check('notifications: tap posts the read receipt',
    mockFetch.readPosts.includes(1));
  check('notifications: badge clears after the tap',
    doc7c.getElementById('messages-unread-badge').classList.contains('hidden'));
  // 25c. Forced update: min_version_code 3 blocks with no dismiss and
  // the panel's update link; last_version_code 3 alone is dismissible.
  // (This build is versionCode 2 / 1.1 since the 2026-12-20 final switch.)
  Object.assign(MOCK_SPLASH, { min_version_code: '3', force_update_version_code: '1', last_version_code: '3', link_update_app: 'https://example.com/meta.apk' });
  const dom8 = freshDom();
  const win8 = dom8.window; const doc8 = win8.document;
  await sleep(150);
  check('forced update: blocking screen appears when min_version_code > 2',
    !doc8.getElementById('update-screen').classList.contains('hidden'));
  check('forced update: no dismiss button in forced mode',
    doc8.getElementById('update-dismiss-btn').classList.contains('hidden'));
  check('forced update: panel update link is shown',
    doc8.getElementById('update-link').getAttribute('href') === 'https://example.com/meta.apk'
    && !doc8.getElementById('update-link').classList.contains('hidden'));
  check('forced update: title says اجباری',
    doc8.getElementById('update-title').textContent.includes('اجباری'));
  Object.assign(MOCK_SPLASH, { min_version_code: '1', force_update_version_code: '1', last_version_code: '3', link_update_app: '' });
  const dom9 = freshDom();
  const win9 = dom9.window; const doc9 = win9.document;
  await sleep(150);
  check('optional update: prompt appears when only last_version_code > 2',
    !doc9.getElementById('update-screen').classList.contains('hidden'));
  check('optional update: dismiss button is shown',
    !doc9.getElementById('update-dismiss-btn').classList.contains('hidden'));
  check('optional update: no link button when the panel gives no URL',
    doc9.getElementById('update-link').classList.contains('hidden'));
  doc9.getElementById('update-dismiss-btn').dispatchEvent(new win9.Event('click', { bubbles: true }));
  check('optional update: «بعداً» dismisses the prompt',
    doc9.getElementById('update-screen').classList.contains('hidden'));
  Object.assign(MOCK_SPLASH, { min_version_code: '1', force_update_version_code: '1', last_version_code: '1', link_update_app: '' });
  // 25d. FCM: no native plugin in any harness (web preview / jsdom) — the
  // client must never call /api/v2/fcm-token and never throw.
  check('FCM: no token posted without a native plugin (web preview no-op)',
    mockFetch.fcmPosts.length === 0);
  // With a (mocked) native PushNotifications plugin the registration flow
  // must request permission, register, and POST the token to the panel.
  // google-services.json (project meta-9387a) + the 7.0.7 plugin are
  // installed + cap-synced, so this is the live client path, not a stub.
  const fcmListeners = {};
  mockFetch.fcmPosts.length = 0;
  const domFcm = new JSDOM(html, {
    url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
    runScripts: 'dangerously',
    beforeParse(w) {
      w.tailwind = { config: {} };
      w.fetch = mockFetch;
      w.Capacitor = {
        isNativePlatform: () => true,
        Plugins: {
          MetaVpn: {
            connect: async () => ({ state: 'connected' }),
            disconnect: async () => ({ state: 'disconnected' }),
            getStatus: async () => ({ state: 'disconnected', uplinkTotal: 0, downlinkTotal: 0, uplinkRate: 0, downlinkRate: 0, error: null, remainingGb: null }),
            setOptions: async () => ({}),
            addListener: () => ({ remove: () => {} }),
          },
          PushNotifications: {
            requestPermissions: async () => ({ receive: 'granted' }),
            register: async () => {},
            addListener: (event, cb) => { fcmListeners[event] = cb; return { remove: () => {} }; },
          },
        },
      };
    },
  });
  const winFcm = domFcm.window; const docFcm = winFcm.document;
  vm.runInContext(appJs, domFcm.getInternalVMContext());
  winFcm.localStorage.setItem('meta-vpn-token', 'mock-token');
  winFcm.localStorage.setItem('meta-vpn-identity', 'app_test');
  docFcm.dispatchEvent(new winFcm.Event('DOMContentLoaded'));
  await sleep(150);
  check('FCM: registration listener subscribed on native (client live)',
    typeof fcmListeners.registration === 'function');
  fcmListeners.registration({ value: 'mock-fcm-token-123' });
  await sleep(100);
  check('FCM: token posted to the panel after registration',
    mockFetch.fcmPosts.some((b) => b.token === 'mock-fcm-token-123'));
  check('FCM: token stored locally so it is not re-posted',
    winFcm.localStorage.getItem('meta-vpn-fcm-token') === 'mock-fcm-token-123');
  fcmListeners.registration({ value: 'mock-fcm-token-123' });
  await sleep(100);
  check('FCM: same token is not posted twice',
    mockFetch.fcmPosts.filter((b) => b.token === 'mock-fcm-token-123').length === 1);
  // Permission denied → no registration, no token post.
  mockFetch.fcmPosts.length = 0;
  const domFcmDenied = new JSDOM(html, {
    url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
    runScripts: 'dangerously',
    beforeParse(w) {
      w.tailwind = { config: {} };
      w.fetch = mockFetch;
      w.Capacitor = {
        isNativePlatform: () => true,
        Plugins: {
          PushNotifications: {
            requestPermissions: async () => ({ receive: 'denied' }),
            register: async () => { throw new Error('should not be called'); },
            addListener: () => ({ remove: () => {} }),
          },
        },
      };
    },
  });
  const winFcmDenied = domFcmDenied.window; const docFcmDenied = winFcmDenied.document;
  vm.runInContext(appJs, domFcmDenied.getInternalVMContext());
  winFcmDenied.localStorage.setItem('meta-vpn-token', 'mock-token');
  winFcmDenied.localStorage.setItem('meta-vpn-identity', 'app_test');
  docFcmDenied.dispatchEvent(new winFcmDenied.Event('DOMContentLoaded'));
  await sleep(150);
  check('FCM: denied permission posts no token and never throws',
    mockFetch.fcmPosts.length === 0);
  // Push tap / received listeners: tapping a push re-checks /splash so a
  // forced-update notification opens the app on the update dialog.
  check('FCM: push tap + received listeners subscribed (update dialog on tap)',
    typeof fcmListeners.pushNotificationActionPerformed === 'function'
    && typeof fcmListeners.pushNotificationReceived === 'function');
  // Denied permission → the inbox shows the honest push note with a retry.
  docFcmDenied.getElementById('messages-row-btn').dispatchEvent(new winFcmDenied.Event('click', { bubbles: true }));
  await sleep(250);
  check('FCM: denied permission shows the honest push note in the inbox',
    !docFcmDenied.getElementById('messages-push-note').classList.contains('hidden')
    && docFcmDenied.getElementById('messages-push-note-text').textContent.includes('خاموش'));
  // 28. Error / empty states (blanket additions 2026-12-09).
  // Reseller note: hidden when the panel gives a link (dom8), shown
  // when it gives none (dom9) — never a dead end on the update screen.
  check('update screen: reseller note hidden when the panel gives a link',
    doc8.getElementById('update-reseller-note').classList.contains('hidden'));
  check('update screen: reseller note shown when the panel gives no link',
    !doc9.getElementById('update-reseller-note').classList.contains('hidden')
    && doc9.getElementById('update-reseller-note').textContent.includes('نمایندهٔ فروش'));
  // Inbox: loading + error + push-note elements exist and start hidden;
  // the push note never shows in the web preview (no native plugin).
  check('inbox: loading + error + push-note elements exist and start hidden',
    document.getElementById('messages-loading') !== null
    && document.getElementById('messages-loading').classList.contains('hidden')
    && document.getElementById('messages-error') !== null
    && document.getElementById('messages-error').classList.contains('hidden')
    && document.getElementById('messages-push-note') !== null
    && document.getElementById('messages-push-note').classList.contains('hidden'));
  check('inbox: push note hidden in the web preview (no native plugin)',
    document.getElementById('messages-push-note').classList.contains('hidden'));
  check('inbox: error row is a retry button',
    document.getElementById('messages-error').tagName === 'BUTTON');
  // Settings-sync failure: the honest toast copy exists at BOTH call
  // sites (fresh login + restored session) — the sync returns false on
  // failure and the toast says local settings are used instead.
  check('settings sync: failure toast wired at both login and restored-session call sites',
    (appJs.match(/تنظیمات سرور در دسترس نبود/g) || []).length === 2);
  check('update screen exists and is hidden by default',
    document.getElementById('update-screen') !== null
    && document.getElementById('update-screen').classList.contains('hidden'));

  // 26. Settings audit — auto-connect actually fires; devices are real.
  // Static: no invented demo data left in the Settings HTML.
  check('settings audit: no invented device names/counts left in index.html',
    !html.includes('Galaxy') && !html.includes('Redmi') && !html.includes('دیروز ۲۱:۱۵')
    && !html.includes('۵۸ برنامه') && !html.includes('۲ از ۳ دستگاه مجاز'));
  // Devices render from the real panel profile (dom7: MOCK_USER 1/1).
  check('settings audit: devices badge shows the REAL panel counts (۱ از ۱)',
    doc7.getElementById('settings-devices-badge').textContent.includes('۱ از ۱'));
  check('settings audit: devices cap shows the REAL max (سقف مجاز: ۱ دستگاه)',
    doc7.getElementById('settings-devices-cap').textContent.includes('سقف مجاز: ۱ دستگاه'));
  check('settings audit: this-device card rendered from the real device id',
    doc7.getElementById('settings-devices-list').textContent.includes('این دستگاه'));
  check('settings audit: guest state shows —, not fake counts',
    doc3.getElementById('settings-devices-badge').textContent.trim() === '—');
  // Auto-connect: a fresh dom with the mock tunnel, was-connected set,
  // and the server's auto_connect on must reconnect by itself on start.
  const autoDom = (serverSettings, wasConnected) => {
    const connectCalls = [];
    Object.assign(MOCK_SETTINGS, serverSettings);
    const d = new JSDOM(html, {
      url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
      runScripts: 'dangerously',
      beforeParse(w) {
        w.tailwind = { config: {} };
        w.fetch = mockFetch;
        w.Capacitor = {
          isNativePlatform: () => true,
          Plugins: {
            MetaVpn: {
              connect: async (opts) => { connectCalls.push(opts); return { state: 'connected' }; },
              disconnect: async () => ({ state: 'disconnected' }),
              getStatus: async () => ({ state: 'connected', uplinkTotal: 0, downlinkTotal: 0, uplinkRate: 0, downlinkRate: 0, error: null, remainingGb: null }),
              setOptions: async () => ({}),
              addListener: () => ({ remove: () => {} }),
            },
          },
        };
      },
    });
    const w = d.window;
    vm.runInContext(appJs, d.getInternalVMContext());
    w.localStorage.setItem('meta-vpn-token', 'mock-token');
    w.localStorage.setItem('meta-vpn-identity', 'app_test');
    w.localStorage.setItem('meta-vpn-was-connected', wasConnected ? '1' : '0');
    w.localStorage.setItem('meta-vpn-last-server', '11');
    d.window.document.dispatchEvent(new w.Event('DOMContentLoaded'));
    return { dom: d, win: w, doc: w.document, connectCalls };
  };
  mockFetch.connectInfo = 'MOCK-ENCRYPTED-INFO';
  const a10 = autoDom({ adblock: false, direct_ir: true, kill_switch: false, auto_connect: true }, true);
  await sleep(500);
  check('auto-connect: reconnects on start when it was connected + server auto_connect is on',
    a10.connectCalls.length === 1 && a10.connectCalls[0].serverId === '11');
  check('auto-connect: connect carries the synced tunnel settings (not stale local ones)',
    a10.connectCalls.length === 1 && a10.connectCalls[0].adblock === false
    && a10.connectCalls[0].directIr === true && a10.connectCalls[0].killSwitch === false
    && a10.connectCalls[0].config === 'MOCK-ENCRYPTED-INFO');
  check('auto-connect: home shows متصل after the automatic reconnect',
    a10.doc.getElementById('home-title').textContent === 'متصل');
  const a10b = autoDom({ adblock: false, direct_ir: false, kill_switch: false, auto_connect: false }, true);
  await sleep(500);
  check('auto-connect: does NOT reconnect when the server turned auto_connect off',
    a10b.connectCalls.length === 0
    && a10b.doc.getElementById('home-title').textContent === 'غیرفعال');
  const a10c = autoDom({ adblock: false, direct_ir: false, kill_switch: false, auto_connect: true }, false);
  await sleep(500);
  check('auto-connect: does NOT reconnect when it was not connected at close',
    a10c.connectCalls.length === 0
    && a10c.doc.getElementById('home-title').textContent === 'غیرفعال');

  // 27. Maintenance / change password / device logout / suggested
  // server / ping removal (2026-12-09).
  // 27a. Maintenance: splash maintenance_mode on blocks everything with
  // the panel's message and no bypass; off means normal flow.
  Object.assign(MOCK_SPLASH, { maintenance_mode: true, maintenance_message: 'تعمیرات برنامه‌ریزی‌شده تا ساعت ۱۲' });
  const domM = freshDom();
  const winM = domM.window; const docM = winM.document;
  await sleep(200);
  check('maintenance: blocking screen appears on launch when maintenance_mode is on',
    !docM.getElementById('maintenance-screen').classList.contains('hidden'));
  check('maintenance: panel message is shown',
    docM.getElementById('maintenance-message').textContent.includes('تعمیرات برنامه‌ریزی‌شده'));
  check('maintenance: no dismiss button exists (no bypass)',
    docM.getElementById('maintenance-dismiss-btn') === null);
  docM.getElementById('maintenance-retry-btn').dispatchEvent(new winM.Event('click', { bubbles: true }));
  await sleep(150);
  check('maintenance: retry while still on keeps the screen up',
    !docM.getElementById('maintenance-screen').classList.contains('hidden'));
  Object.assign(MOCK_SPLASH, { maintenance_mode: false, maintenance_message: '' });
  const domM2 = freshDom();
  const winM2 = domM2.window; const docM2 = winM2.document;
  await sleep(200);
  check('maintenance: screen stays hidden when maintenance_mode is off',
    docM2.getElementById('maintenance-screen').classList.contains('hidden'));
  // 27b. Change password: wrong current → Persian error, stays; correct
  // → success toast + back to profile. (Mock accepts TestMeta-2026!.)
  mockFetch.changePasswordPosts.length = 0;
  doc7.getElementById('change-password-row-profile').dispatchEvent(new win7.Event('click', { bubbles: true }));
  check('change password: profile row opens the change-password screen',
    doc7.getElementById('screen-change-password').classList.contains('active'));
  doc7.getElementById('change-password-current').value = 'wrongpass';
  doc7.getElementById('change-password-new').value = 'NewPass-2026!';
  doc7.getElementById('change-password-confirm').value = 'NewPass-2026!';
  doc7.getElementById('change-password-submit').dispatchEvent(new win7.Event('click', { bubbles: true }));
  await sleep(100);
  check('change password: wrong current password shows the Persian error',
    doc7.getElementById('screen-change-password').classList.contains('active')
    && doc7.getElementById('change-password-error').textContent.includes('رمز عبور فعلی اشتباه است'));
  doc7.getElementById('change-password-current').value = 'TestMeta-2026!';
  doc7.getElementById('change-password-submit').dispatchEvent(new win7.Event('click', { bubbles: true }));
  await sleep(100);
  check('change password: correct current posts form-encoded and returns to profile',
    mockFetch.changePasswordPosts.some((b) => b.current_password === 'TestMeta-2026!' && b.password === 'NewPass-2026!')
    && doc7.getElementById('screen-profile').classList.contains('active')
    && doc7.getElementById('toast-message').textContent.includes('رمز عبور با موفقیت تغییر کرد'));
  doc7.getElementById('change-password-row').dispatchEvent(new win7.Event('click', { bubbles: true }));
  check('change password: settings row opens the same screen',
    doc7.getElementById('screen-change-password').classList.contains('active'));
  doc7.getElementById('change-password-back-btn').dispatchEvent(new win7.Event('click', { bubbles: true }));
  check('change password: back returns to profile',
    doc7.getElementById('screen-profile').classList.contains('active'));
  // 27c. Device logout: the "this device" card logs this device out.
  check('device logout: this-device card has a logout action',
    doc7.querySelector('[data-device-logout]') !== null);
  doc7.querySelector('[data-device-logout]').dispatchEvent(new win7.Event('click', { bubbles: true }));
  await sleep(100);
  check('device logout: logging out this device returns to the login screen',
    doc7.getElementById('screen-login').classList.contains('active')
    && win7.localStorage.getItem('meta-vpn-token') === null);
  // 27d. Suggested server: the panel's flag picks Amsterdam (not the
  // hardcoded first server); the splash id overrides the flag.
  mockFetch.useSuggestedServers = true;
  Object.assign(MOCK_SPLASH, { suggested_server_id: '' });
  const domS = freshDom();
  const winS = domS.window; const docS = winS.document;
  await sleep(200);
  check('suggested: flagged server is featured + selected by default',
    docS.getElementById('featured-card').textContent.includes('آمستردام')
    && docS.getElementById('home-server-name').textContent.includes('آمستردام'));
  check('suggested: home chip says پیشنهادی متا for the suggested server',
    docS.getElementById('home-server-chip').textContent.includes('پیشنهادی متا'));
  Object.assign(MOCK_SPLASH, { suggested_server_id: '12' });
  const domS2 = freshDom();
  const winS2 = domS2.window; const docS2 = winS2.document;
  await sleep(200);
  check('suggested: splash suggested_server_id overrides the flag',
    docS2.getElementById('featured-card').textContent.includes('فرانکفورت ۰۲')
    && docS2.getElementById('home-server-name').textContent.includes('فرانکفورت ۰۲'));
  Object.assign(MOCK_SPLASH, { suggested_server_id: '' });
  mockFetch.useSuggestedServers = false;
  // 27e. Ping removal: no fake latency anywhere.
  check('ping removal: no «تست پینگ» label left in the app',
    !html.includes('تست پینگ') && !appJs.includes('pingBadge'));
  check('ping removal: featured card shows no تأخیر line',
    !docS2.getElementById('featured-card').textContent.includes('تأخیر'));
  check('ping removal: speed chip hidden while disconnected (no «—»)',
    docS2.getElementById('home-server-ping-wrap').classList.contains('hidden'));
  check('ping removal: server rows carry no latency text',
    ![...docS2.querySelectorAll('#country-list [data-server]')].some((r) => r.textContent.includes('ms') || r.textContent.includes('میلی‌ثانیه')));
  check('ping removal: pinned header shows the REAL count (۱ نود)',
    docS2.getElementById('pinned-count').textContent.includes('۱ نود'));

  // 29. Dialog / banner notifications + house ads (2026-12-09).
  // Two unread dialogs (newest first), one unread banner, one info item.
  const SAVED_NOTIFICATIONS = MOCK_NOTIFICATIONS.map((n) => ({ ...n }));
  MOCK_NOTIFICATIONS.length = 0;
  MOCK_NOTIFICATIONS.push(
    { id: 4, title: 'دیالوگ تازه', body: 'متن دیالوگ تازه', type: 'info', kind: 'dialog', button_text: 'فهمیدم', button_action: 'dismiss', action_url: '', action_label: '', created_at: '2026-12-09 05:00:00', read: false },
    { id: 3, title: 'دیالوگ لینک‌دار', body: 'متن دیالوگ لینک‌دار', type: 'info', kind: 'dialog', button_text: 'مشاهده', button_action: 'link', action_url: 'https://example.com/offer', action_label: '', created_at: '2026-12-09 04:00:00', read: false },
    { id: 2, title: 'بنر خانه', body: 'متن بنر خانه', type: 'info', kind: 'banner', button_text: '', button_action: 'dismiss', action_url: 'https://example.com/banner', action_label: 'مشاهده بنر', created_at: '2026-12-09 03:00:00', read: false },
    { id: 1, title: 'پیام ساده', body: 'متن پیام ساده', type: 'info', kind: 'info', button_text: '', button_action: 'dismiss', action_url: '', action_label: '', created_at: '2026-12-08 12:00:00', read: false },
  );
  mockFetch.readPosts.length = 0;
  mockFetch.adsCalls.length = 0;
  MOCK_ADS.home = { enabled: true, title: 'آگهی خانه', text: 'متن آگهی خانه', image: '', link: 'https://example.com/ad-home' };
  MOCK_ADS.servers = { enabled: true, title: 'آگهی سرورها', text: 'متن آگهی سرورها', image: 'https://example.com/broken.png', link: 'https://example.com/ad-servers' };
  const dom29 = freshDom();
  const win29 = dom29.window; const doc29 = win29.document;
  const opened29 = [];
  win29.open = (url) => { opened29.push(url); return null; };
  await sleep(200);
  check('dialog: newest unread dialog auto-shows on login/sync',
    !doc29.getElementById('dialog-message-screen').classList.contains('hidden')
    && doc29.getElementById('dialog-message-title').textContent === 'دیالوگ تازه');
  check('dialog: action button shows the panel button_text',
    doc29.getElementById('dialog-message-action').textContent === 'فهمیدم');
  check('banner: newest unread banner shows on Home',
    !doc29.getElementById('home-banner').classList.contains('hidden')
    && doc29.getElementById('home-banner-title').textContent === 'بنر خانه'
    && doc29.getElementById('home-banner-action').textContent === 'مشاهده بنر');
  check('ads: home slot renders when set (GET /api/v2/ads called on login)',
    mockFetch.adsCalls.length > 0
    && !doc29.getElementById('ad-slot-home').classList.contains('hidden')
    && doc29.getElementById('ad-slot-home').textContent.includes('آگهی خانه'));
  check('ads: servers slot renders when set',
    !doc29.getElementById('ad-slot-servers').classList.contains('hidden')
    && doc29.getElementById('ad-slot-servers').textContent.includes('آگهی سرورها'));
  // Banner tap opens the link WITHOUT marking read; dismiss marks read.
  doc29.getElementById('home-banner-body').dispatchEvent(new win29.Event('click', { bubbles: true }));
  check('banner: tapping the body opens action_url',
    opened29.includes('https://example.com/banner'));
  check('banner: tapping the body does NOT mark it read',
    !mockFetch.readPosts.includes(2));
  doc29.getElementById('home-banner-dismiss').dispatchEvent(new win29.Event('click', { bubbles: true }));
  await sleep(100);
  check('banner: dismiss marks it read server-side',
    mockFetch.readPosts.includes(2));
  check('banner: dismiss hides it (no unread banner left)',
    doc29.getElementById('home-banner').classList.contains('hidden'));
  // Dismissing the first dialog shows the next queued one; its link
  // action opens the URL and marks it read.
  doc29.getElementById('dialog-message-dismiss').dispatchEvent(new win29.Event('click', { bubbles: true }));
  await sleep(100);
  check('dialog: dismiss marks it read server-side',
    mockFetch.readPosts.includes(4));
  check('dialog: the next queued dialog shows after dismiss (one at a time)',
    !doc29.getElementById('dialog-message-screen').classList.contains('hidden')
    && doc29.getElementById('dialog-message-title').textContent === 'دیالوگ لینک‌دار');
  doc29.getElementById('dialog-message-action').dispatchEvent(new win29.Event('click', { bubbles: true }));
  await sleep(100);
  check('dialog: link action opens action_url',
    opened29.includes('https://example.com/offer'));
  check('dialog: link action marks it read and closes',
    mockFetch.readPosts.includes(3)
    && doc29.getElementById('dialog-message-screen').classList.contains('hidden'));
  // Inbox: kind badges + action labels; tapping a banner item shows it
  // on Home; tapping a dialog item re-opens it.
  doc29.getElementById('messages-row-btn').dispatchEvent(new win29.Event('click', { bubbles: true }));
  await sleep(150);
  const inbox29 = doc29.getElementById('messages-list').textContent;
  check('inbox: kind badges render per item (پیام / دیالوگ / بنر)',
    inbox29.includes('دیالوگ') && inbox29.includes('بنر') && inbox29.includes('پیام'));
  check('inbox: dialog button text + banner action label render',
    inbox29.includes('فهمیدم') && inbox29.includes('مشاهده بنر'));
  doc29.querySelector('[data-notification-id="2"]').dispatchEvent(new win29.Event('click', { bubbles: true }));
  await sleep(100);
  check('inbox: tapping a banner item shows it on Home',
    doc29.getElementById('screen-home').classList.contains('active')
    && !doc29.getElementById('home-banner').classList.contains('hidden')
    && doc29.getElementById('home-banner-title').textContent === 'بنر خانه');
  doc29.getElementById('home-banner-dismiss').dispatchEvent(new win29.Event('click', { bubbles: true }));
  await sleep(100);
  doc29.getElementById('messages-row-btn').dispatchEvent(new win29.Event('click', { bubbles: true }));
  await sleep(150);
  doc29.querySelector('[data-notification-id="4"]').dispatchEvent(new win29.Event('click', { bubbles: true }));
  await sleep(100);
  check('inbox: tapping a dialog item re-opens that dialog',
    !doc29.getElementById('dialog-message-screen').classList.contains('hidden')
    && doc29.getElementById('dialog-message-title').textContent === 'دیالوگ تازه');
  doc29.getElementById('dialog-message-dismiss').dispatchEvent(new win29.Event('click', { bubbles: true }));
  await sleep(100);
  // Ads: null slots stay hidden with zero height; a broken image hides
  // itself but keeps the text; tapping an ad opens its link.
  MOCK_ADS.home = null;
  MOCK_ADS.servers = null;
  const dom29b = freshDom();
  const win29b = dom29b.window; const doc29b = win29b.document;
  await sleep(200);
  check('ads: null slots stay hidden (no empty box)',
    doc29b.getElementById('ad-slot-home').classList.contains('hidden')
    && doc29b.getElementById('ad-slot-home').innerHTML === ''
    && doc29b.getElementById('ad-slot-servers').classList.contains('hidden')
    && doc29b.getElementById('ad-slot-servers').innerHTML === '');
  MOCK_ADS.home = { enabled: true, title: 'آگهی خانه', text: 'متن آگهی خانه', image: '', link: 'https://example.com/ad-home' };
  MOCK_ADS.servers = { enabled: true, title: 'آگهی سرورها', text: 'متن آگهی سرورها', image: 'https://example.com/broken.png', link: 'https://example.com/ad-servers' };
  const dom29c = freshDom();
  const win29c = dom29c.window; const doc29c = win29c.document;
  const opened29c = [];
  win29c.open = (url) => { opened29c.push(url); return null; };
  await sleep(200);
  const adImg = doc29c.querySelector('#ad-slot-servers img');
  check('ads: image renders when the slot has one', adImg !== null);
  adImg.dispatchEvent(new win29c.Event('error'));
  check('ads: broken image hides itself, text stays',
    adImg.style.display === 'none'
    && doc29c.getElementById('ad-slot-servers').textContent.includes('آگهی سرورها'));
  doc29c.querySelector('#ad-slot-home [data-ad-link]').dispatchEvent(new win29c.Event('click', { bubbles: true }));
  check('ads: tapping an ad opens its link',
    opened29c.includes('https://example.com/ad-home'));
  // Entering the Servers screen refreshes the ad slots.
  const adsBefore = mockFetch.adsCalls.length;
  doc29c.querySelector('[data-nav="servers"]').dispatchEvent(new win29c.Event('click', { bubbles: true, cancelable: true }));
  await sleep(100);
  check('ads: entering Servers refreshes GET /api/v2/ads',
    mockFetch.adsCalls.length > adsBefore);
  // Dialog with an «update» action and NO panel link shows the reseller
  // note (like the forced-update screen) instead of a dead button.
  MOCK_NOTIFICATIONS.length = 0;
  MOCK_NOTIFICATIONS.push(
    { id: 5, title: 'آپدیت جدید', body: 'نسخهٔ جدید منتشر شد', type: 'info', kind: 'dialog', button_text: 'به‌روزرسانی', button_action: 'update', action_url: '', action_label: '', created_at: '2026-12-09 05:30:00', read: false },
  );
  mockFetch.readPosts.length = 0;
  Object.assign(MOCK_SPLASH, { link_update_app: '' });
  const dom29d = freshDom();
  const win29d = dom29d.window; const doc29d = win29d.document;
  await sleep(200);
  check('dialog: update action auto-shows like any dialog',
    !doc29d.getElementById('dialog-message-screen').classList.contains('hidden'));
  doc29d.getElementById('dialog-message-action').dispatchEvent(new win29d.Event('click', { bubbles: true }));
  await sleep(100);
  check('dialog: update with no panel link shows the reseller note (no dead button)',
    !doc29d.getElementById('dialog-message-reseller-note').classList.contains('hidden')
    && doc29d.getElementById('dialog-message-action').classList.contains('hidden')
    && !doc29d.getElementById('dialog-message-screen').classList.contains('hidden'));
  // ...and with a panel link, the same action opens it and marks read.
  Object.assign(MOCK_SPLASH, { link_update_app: 'https://example.com/meta.apk' });
  const dom29e = freshDom();
  const win29e = dom29e.window; const doc29e = win29e.document;
  const opened29e = [];
  win29e.open = (url) => { opened29e.push(url); return null; };
  await sleep(200);
  doc29e.getElementById('dialog-message-action').dispatchEvent(new win29e.Event('click', { bubbles: true }));
  await sleep(100);
  check('dialog: update with a panel link opens it and marks read',
    opened29e.includes('https://example.com/meta.apk')
    && mockFetch.readPosts.includes(5)
    && doc29e.getElementById('dialog-message-screen').classList.contains('hidden'));
  Object.assign(MOCK_SPLASH, { link_update_app: '' });
  // FCM hooks: a received push refreshes the inbox AND shows the pending
  // dialog; a performed (tapped) push does the same.
  MOCK_NOTIFICATIONS.length = 0;
  MOCK_NOTIFICATIONS.push(
    { id: 6, title: 'دیالوگ پوش', body: 'رسیده با پوش', type: 'info', kind: 'dialog', button_text: 'باشه', button_action: 'dismiss', action_url: '', action_label: '', created_at: '2026-12-09 05:40:00', read: false },
  );
  mockFetch.readPosts.length = 0;
  const fcm29Listeners = {};
  const dom29f = new JSDOM(html, {
    url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
    runScripts: 'dangerously',
    beforeParse(w) {
      w.tailwind = { config: {} };
      w.fetch = mockFetch;
      w.Capacitor = {
        isNativePlatform: () => true,
        Plugins: {
          MetaVpn: {
            connect: async () => ({ state: 'connected' }),
            disconnect: async () => ({ state: 'disconnected' }),
            getStatus: async () => ({ state: 'disconnected', uplinkTotal: 0, downlinkTotal: 0, uplinkRate: 0, downlinkRate: 0, error: null, remainingGb: null }),
            setOptions: async () => ({}),
            addListener: () => ({ remove: () => {} }),
          },
          PushNotifications: {
            requestPermissions: async () => ({ receive: 'granted' }),
            register: async () => {},
            addListener: (event, cb) => { fcm29Listeners[event] = cb; return { remove: () => {} }; },
          },
        },
      };
    },
  });
  const win29f = dom29f.window; const doc29f = win29f.document;
  vm.runInContext(appJs, dom29f.getInternalVMContext());
  win29f.localStorage.setItem('meta-vpn-token', 'mock-token');
  win29f.localStorage.setItem('meta-vpn-identity', 'app_test');
  doc29f.dispatchEvent(new win29f.Event('DOMContentLoaded'));
  await sleep(200);
  check('FCM: pushNotificationReceived listener is subscribed',
    typeof fcm29Listeners.pushNotificationReceived === 'function');
  check('FCM: pushNotificationActionPerformed listener is subscribed',
    typeof fcm29Listeners.pushNotificationActionPerformed === 'function');
  // The login-time dialog (id 6) auto-showed on the restored session;
  // dismiss it first so the push path is tested one-at-a-time.
  check('FCM: login-time dialog auto-shows on the restored session',
    !doc29f.getElementById('dialog-message-screen').classList.contains('hidden')
    && doc29f.getElementById('dialog-message-title').textContent === 'دیالوگ پوش');
  doc29f.getElementById('dialog-message-dismiss').dispatchEvent(new win29f.Event('click', { bubbles: true }));
  await sleep(100);
  // A dialog that arrived AFTER login must appear when the push lands.
  MOCK_NOTIFICATIONS.push(
    { id: 7, title: 'دیالوگ پوش دوم', body: 'رسیده بعد از لاگین', type: 'info', kind: 'dialog', button_text: 'باشه', button_action: 'dismiss', action_url: '', action_label: '', created_at: '2026-12-09 05:41:00', read: false },
  );
  fcm29Listeners.pushNotificationReceived({});
  await sleep(150);
  check('FCM: received push refreshes the inbox and shows the pending dialog',
    !doc29f.getElementById('dialog-message-screen').classList.contains('hidden')
    && doc29f.getElementById('dialog-message-title').textContent === 'دیالوگ پوش دوم');
  doc29f.getElementById('dialog-message-dismiss').dispatchEvent(new win29f.Event('click', { bubbles: true }));
  await sleep(100);
  MOCK_NOTIFICATIONS.push(
    { id: 8, title: 'دیالوگ پوش سوم', body: 'رسیده با تپ روی پوش', type: 'info', kind: 'dialog', button_text: 'باشه', button_action: 'dismiss', action_url: '', action_label: '', created_at: '2026-12-09 05:42:00', read: false },
  );
  fcm29Listeners.pushNotificationActionPerformed({});
  await sleep(150);
  check('FCM: performed (tapped) push refreshes the inbox and shows the next pending dialog',
    !doc29f.getElementById('dialog-message-screen').classList.contains('hidden')
    && doc29f.getElementById('dialog-message-title').textContent === 'دیالوگ پوش سوم');
  // Restore the shared mocks for anything after this section.
  MOCK_NOTIFICATIONS.length = 0;
  SAVED_NOTIFICATIONS.forEach((n) => MOCK_NOTIFICATIONS.push({ ...n }));
  MOCK_ADS.home = null;
  MOCK_ADS.servers = null;

  // 30. "Everything real" audit (2026-12-09): no fake numbers, no
  // placeholders pretending to be features, no next-version toasts.
  // A placeholder child joins the mock Germany group — it must be
  // hidden entirely (not rendered greyed-out, not counted).
  MOCK_SERVERS.categories[0].servers[0].children.push(
    { id: 13, name: 'فرانکفورت ۰۳', is_placeholder: true },
  );
  const dom30 = freshDom();
  const win30 = dom30.window; const doc30 = win30.document;
  await sleep(200);
  check('audit: no fake ۹۹.۹٪ stability claim on Home',
    !doc30.getElementById('home-server-sub').textContent.includes('۹۹.۹')
    && !doc30.body.textContent.includes('۹۹.۹'));
  check('audit: placeholder server is hidden (not rendered, not counted)',
    doc30.querySelector('[data-server="13"]') === null
    && doc30.getElementById('servers-count').textContent.includes('۳ سرور')
    && doc30.querySelectorAll('#country-list [data-server]').length === 2);
  check('audit: ping chip hidden while nothing measured (no fake latency)',
    doc30.getElementById('home-server-ping-wrap').classList.contains('hidden'));
  check('audit: connection-history row is gone (was a next-version placeholder)',
    !doc30.body.textContent.includes('تاریخچه اتصال'));
  check('audit: no "next version" promise remains in the app',
    !doc30.body.textContent.includes('نسخهٔ بعد'));
  // Split tunneling opens its real page; in the preview (no native
  // plugin) it says honestly that the app list needs the Android app.
  doc30.querySelector('[data-nav="settings"]').dispatchEvent(new win30.Event('click', { bubbles: true, cancelable: true }));
  doc30.getElementById('split-tunneling-row').dispatchEvent(new win30.Event('click', { bubbles: true }));
  await sleep(50);
  check('split: settings row opens the real split-tunneling page',
    doc30.getElementById('screen-split').classList.contains('active'));
  check('split: preview shows the honest "Android app only" note, no fake app list',
    !doc30.getElementById('split-empty').classList.contains('hidden')
    && doc30.getElementById('split-empty').textContent.includes('فقط در اپ اندروید')
    && doc30.getElementById('split-list').children.length === 0);
  check('split: row subtitle shows the off state (no bypass selected)',
    doc30.getElementById('split-tunneling-sub').textContent.includes('دور زدن فیلترشکن'));
  doc30.getElementById('split-back-btn').dispatchEvent(new win30.Event('click', { bubbles: true }));
  check('split: back returns to Settings',
    doc30.getElementById('screen-settings').classList.contains('active'));

  // 31. TOUR FIX (2026-12-09) — fresh install: empty localStorage, first
  // login, the tour must appear at step 1 and stay until the user
  // finishes/skips it. Regression for the real-phone report: a tap on
  // the dim ~300ms after login (aimed at the power button the tour
  // points at) used to finish the tour before the user ever saw it.
  const dialogNote = {
    id: 901, title: 'اعلان مهم', body: 'دیالوگ تست تور.', type: 'info',
    kind: 'dialog', button_text: 'باشه', button_action: 'dismiss',
    action_url: '', action_label: '', created_at: '2026-12-09 12:00:00', read: false,
  };
  MOCK_NOTIFICATIONS.push(dialogNote);
  const freshInstallDom = () => {
    const d = new JSDOM(html, {
      url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
      runScripts: 'dangerously',
      beforeParse(w) { w.tailwind = { config: {} }; w.fetch = mockFetch; },
    });
    vm.runInContext(appJs, d.getInternalVMContext());
    // No token, no identity, no tour flag: a true fresh install.
    d.window.document.dispatchEvent(new d.window.Event('DOMContentLoaded'));
    return d;
  };
  const dom31 = freshInstallDom();
  const win31 = dom31.window; const doc31 = win31.document;
  await sleep(50);
  check('tour fix: fresh install lands on the login screen, tour flag absent',
    doc31.getElementById('screen-login').classList.contains('active')
    && win31.localStorage.getItem('meta-vpn-tour-done') === null);
  doc31.getElementById('login-identity').value = 'app_test';
  doc31.getElementById('login-password').value = 'TestMeta-2026!';
  doc31.getElementById('login-password-submit').dispatchEvent(new win31.Event('click', { bubbles: true }));
  await sleep(150);
  check('tour fix: tour visible at step 1 after the first login',
    !doc31.getElementById('tour-overlay').classList.contains('hidden')
    && doc31.getElementById('screen-home').classList.contains('active')
    && doc31.getElementById('tour-step-label').textContent.includes('۱ از ۳')
    && doc31.getElementById('tour-ring').dataset.tourTarget === '#power-btn');
  check('tour fix: flag NOT set by showing the tour (only finishing sets it)',
    win31.localStorage.getItem('meta-vpn-tour-done') === null);
  check('tour fix: pending dialog waits while the tour is open (never covers it)',
    doc31.getElementById('dialog-message-screen').classList.contains('hidden'));
  // The regression: a tap on the dim (e.g. aimed at the power button
  // right as the tour appears) must NOT finish the tour.
  doc31.getElementById('tour-dim').dispatchEvent(new win31.Event('click', { bubbles: true }));
  check('tour fix: tapping the dim does NOT end the tour or set the flag',
    !doc31.getElementById('tour-overlay').classList.contains('hidden')
    && win31.localStorage.getItem('meta-vpn-tour-done') === null);
  // Navigating away hides the tour but does not finish it; coming back
  // home re-shows the owed tour at step 1.
  doc31.querySelector('[data-nav="servers"]').dispatchEvent(new win31.Event('click', { bubbles: true, cancelable: true }));
  check('tour fix: navigating away hides the tour without setting the flag',
    doc31.getElementById('tour-overlay').classList.contains('hidden')
    && win31.localStorage.getItem('meta-vpn-tour-done') === null);
  doc31.querySelector('[data-nav="home"]').dispatchEvent(new win31.Event('click', { bubbles: true, cancelable: true }));
  check('tour fix: returning home re-shows the owed tour at step 1',
    !doc31.getElementById('tour-overlay').classList.contains('hidden')
    && doc31.getElementById('tour-step-label').textContent.includes('۱ از ۳'));
  doc31.getElementById('tour-next').dispatchEvent(new win31.Event('click', { bubbles: true }));
  check('tour fix: step 2 on servers after بعدی',
    doc31.getElementById('screen-servers').classList.contains('active')
    && doc31.getElementById('tour-ring').dataset.tourTarget.includes('[data-server]'));
  doc31.getElementById('tour-next').dispatchEvent(new win31.Event('click', { bubbles: true }));
  check('tour fix: step 3 on settings, button says تمام',
    doc31.getElementById('screen-settings').classList.contains('active')
    && doc31.getElementById('tour-ring').dataset.tourTarget === '#theme-segmented'
    && doc31.getElementById('tour-next').textContent.trim() === 'تمام');
  doc31.getElementById('tour-next').dispatchEvent(new win31.Event('click', { bubbles: true }));
  check('tour fix: تمام hides the tour and sets the flag exactly once',
    doc31.getElementById('tour-overlay').classList.contains('hidden')
    && win31.localStorage.getItem('meta-vpn-tour-done') === '1');
  check('tour fix: the deferred dialog appears right after the tour ends',
    !doc31.getElementById('dialog-message-screen').classList.contains('hidden'));
  doc31.getElementById('dialog-message-dismiss').dispatchEvent(new win31.Event('click', { bubbles: true }));
  check('tour fix: dismissing the deferred dialog closes it',
    doc31.getElementById('dialog-message-screen').classList.contains('hidden'));
  // Restored session: the inbox refresh lands BEFORE the splash timeout
  // starts the tour, so the dialog is already showing when the tour
  // starts — the tour must park it, not sit underneath it.
  dialogNote.read = false; // dom31's dismiss marked it read server-side
  const dom31b = freshDom();
  const win31b = dom31b.window; const doc31b = win31b.document;
  await sleep(200);
  check('tour fix: restored session shows the pending dialog first',
    !doc31b.getElementById('dialog-message-screen').classList.contains('hidden'));
  await sleep(3600);
  check('tour fix: tour starts over the dialog on first open (dialog parked)',
    !doc31b.getElementById('tour-overlay').classList.contains('hidden')
    && doc31b.getElementById('dialog-message-screen').classList.contains('hidden')
    && doc31b.getElementById('tour-step-label').textContent.includes('۱ از ۳'));
  MOCK_NOTIFICATIONS.splice(MOCK_NOTIFICATIONS.indexOf(dialogNote), 1);

  mockFetch.connectInfo = null;

  console.log(failures === 0 ? '\nALL SMOKE TESTS PASSED' : `\n${failures} SMOKE TEST(S) FAILED`);
  process.exit(failures === 0 ? 0 : 1);
})().catch((e) => { console.error('HARNESS ERROR', e); process.exit(2); });
