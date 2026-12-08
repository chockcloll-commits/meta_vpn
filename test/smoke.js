/* Smoke test for the Meta VPN web UI (www/).
   Loads www/index.html in jsdom, evals www/app.js, and exercises:
   navigation, the simulated connect flow, server-list rendering/search,
   theme switching, and the three Stitch-defect fixes. */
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

const dom = new JSDOM(html, {
  url: 'http://localhost/',
  pretendToBeVisual: true,
  virtualConsole: vc,
  runScripts: 'dangerously',
  // The Tailwind CDN script is not fetched in this harness; stub its global
  // so the inline tailwind.config block in index.html does not throw.
  beforeParse(window) { window.tailwind = { config: {} }; },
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
document.dispatchEvent(new window.Event('DOMContentLoaded'));

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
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
  check('Meta wordmark SVG in all three sub-headers', logos.length === 3, `found ${logos.length}`);
  const imgPlaceholder = document.body.textContent.includes('img') && [...document.querySelectorAll('header')].some((h) => h.textContent.trim() === 'img');
  check('no "img" placeholder in headers (fix #3)', !imgPlaceholder);

  // 4. Server list rendered (fix #1: rebuilt, no overlap possible — static layout)
  const countryGroups = document.querySelectorAll('#country-list > div');
  check('6 country groups rendered', countryGroups.length === 6, `found ${countryGroups.length}`);
  const allRows = document.querySelectorAll('#pinned-list [data-server], #country-list [data-server]');
  check('server rows present (pinned + expanded Germany)', allRows.length >= 6, `found ${allRows.length}`);
  const rows = document.querySelectorAll('#country-list [data-server]');
  check('Germany group expanded by default shows 4 servers', rows.length === 4, `found ${rows.length}`);
  const pinned = document.querySelectorAll('#pinned-list [data-server]');
  check('2 pinned servers', pinned.length === 2, `found ${pinned.length}`);
  check('featured card mentions Frankfurt', document.getElementById('featured-card').textContent.includes('فرانکفورت'));

  // 5. Search filters
  const search = document.getElementById('server-search');
  search.value = 'ترکیه';
  search.dispatchEvent(new window.Event('input', { bubbles: true }));
  const afterSearch = document.querySelectorAll('#country-list > div');
  check('search "ترکیه" narrows to 1 country group', afterSearch.length === 1, `found ${afterSearch.length}`);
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

  // 7. Simulated connect flow: disconnected -> connecting -> connected, timer runs
  document.getElementById('power-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('power tap enters connecting state', document.getElementById('home-title').textContent === 'در حال اتصال...');
  await sleep(2100);
  check('reaches connected state after handshake', document.getElementById('home-title').textContent === 'متصل');
  check('server ping badge shows connected', document.getElementById('home-server-ping').textContent === 'متصل');
  await sleep(2100);
  const t = document.getElementById('home-timer').textContent;
  check('connection timer counts up', t !== '۰۰:۰۰:۰۰', `timer: ${t}`);

  // 8. Disconnect returns to idle
  document.getElementById('power-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('power tap disconnects', document.getElementById('home-title').textContent === 'غیرفعال');
  check('timer resets after disconnect', document.getElementById('home-timer').textContent === '۰۰:۰۰:۰۰');

  // 9. Theme switching (settings segmented control)
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.querySelector('[data-theme-btn="dark"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('dark theme applies .dark to <html>', document.documentElement.classList.contains('dark'));
  document.querySelector('[data-theme-btn="light"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('light theme removes .dark', !document.documentElement.classList.contains('dark'));

  // 10. Selecting a server updates the home card
  document.querySelector('[data-nav="servers"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  // Istanbul group is collapsed; expand Turkey first via its header
  document.querySelector('[data-country="tr"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  document.querySelector('[data-server="istanbul-01"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('selecting Istanbul updates home server name', document.getElementById('home-server-name').textContent.includes('استانبول'));

  console.log(failures === 0 ? '\nALL SMOKE TESTS PASSED' : `\n${failures} SMOKE TEST(S) FAILED`);
  process.exit(failures === 0 ? 0 : 1);
})().catch((e) => { console.error('HARNESS ERROR', e); process.exit(2); });
