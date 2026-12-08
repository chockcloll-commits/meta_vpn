/* Smoke test for the Meta VPN web UI (www/).
   Loads www/index.html in jsdom, evals www/app.js, and exercises:
   navigation, the simulated connect flow, server-list rendering/search,
   theme switching, the login/splash flow, the accent picker, and the
   Stitch-defect fixes. Run `npm run build:css` first: several checks read
   the precompiled www/tailwind.css. */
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
const builtCssPath = path.join(root, 'www', 'tailwind.css');
if (!fs.existsSync(builtCssPath)) {
  console.log('FAIL  precompiled www/tailwind.css is missing — run `npm run build:css` first');
  process.exit(1);
}
const builtCss = fs.readFileSync(builtCssPath, 'utf-8');

const dom = new JSDOM(html, {
  url: 'http://localhost/',
  pretendToBeVisual: true,
  virtualConsole: vc,
  runScripts: 'dangerously',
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
// The app gates on login: seed a signed-in session so init lands on home.
window.localStorage.setItem('meta-vpn-logged-in', '1');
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
  check('overflow-x locked in styles.css', css.includes('overflow-x: hidden'));

  // 13. BUG 6 + BUG 7 — disconnected title is dark in light mode; version is 1.0
  const titleCls = document.getElementById('home-title').className;
  check('disconnected title is not white-on-light (bug #6)', titleCls.includes('text-on-surface'), `class: ${titleCls}`);
  check('version reads ۱.۰ everywhere (bug #7)',
    [...document.querySelectorAll('.mv-app-version')].every((el) => el.textContent === 'نسخه ۱.۰'));

  // 14. WISH 4 — accent picker re-themes and persists
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.querySelector('[data-accent-btn="blue"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('accent picker sets data-accent=blue', document.documentElement.dataset.accent === 'blue');
  check('accent persists in localStorage', window.localStorage.getItem('meta-vpn-accent') === 'blue');
  document.querySelector('[data-accent-btn="mint"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('accent picker restores mint', document.documentElement.dataset.accent === 'mint');

  // 15. WISH 5 — splash fades out; login flow works end to end
  check('splash hides after launch', document.getElementById('splash').classList.contains('mv-splash-hide'));
  check('splash is removed from layout after fade (bug #15)',
    document.getElementById('splash').style.display === 'none');
  document.querySelector('[data-nav="profile"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.getElementById('logout-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('logout shows login screen and hides bottom nav',
    document.getElementById('screen-login').classList.contains('active')
    && document.getElementById('bottom-nav').classList.contains('hidden'));
  document.getElementById('login-identity').value = '09123456789';
  document.getElementById('login-send-code').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('send code advances to step 2', !document.getElementById('login-step-2').classList.contains('hidden'));
  document.querySelectorAll('.login-code-digit').forEach((d, i) => { d.value = String((i + 1) % 10); });
  document.getElementById('login-verify').dispatchEvent(new window.Event('click', { bubbles: true }));
  await sleep(1200);
  check('code verify signs in and shows home', document.getElementById('screen-home').classList.contains('active')
    && !document.getElementById('bottom-nav').classList.contains('hidden'));

  // 16. BUG 14 — no runtime CDN: Tailwind precompiled, text fonts bundled
  check('no Google Fonts links in index.html (bug #14)',
    !html.includes('fonts.googleapis.com') && !html.includes('fonts.gstatic.com'));
  check('no Tailwind Play CDN or inline config in index.html (bug #14)',
    !html.includes('cdn.tailwindcss.com') && !html.includes('tailwind.config ='));
  check('precompiled tailwind.css is linked (bug #14)', html.includes('href="tailwind.css"'));
  check('tailwind.config.js exists with the design tokens',
    fs.existsSync(path.join(root, 'tailwind.config.js'))
    && fs.readFileSync(path.join(root, 'tailwind.config.js'), 'utf-8').includes('darkMode: "class"'));
  for (const f of ['vazirmatn-arabic.woff2', 'vazirmatn-latin.woff2', 'plus-jakarta-sans-latin.woff2']) {
    const buf = fs.readFileSync(path.join(root, 'www', 'fonts', f));
    check(`bundled text font ${f} is a real woff2`,
      buf.length > 5000 && buf.slice(0, 4).toString() === 'wOF2', `${buf.length} bytes`);
  }
  check('@font-face for Vazirmatn + Plus Jakarta Sans with font-display: swap',
    css.includes("font-family: 'Vazirmatn'") && css.includes("font-family: 'Plus Jakarta Sans'")
    && css.includes('font-display: swap') && css.includes('fonts/vazirmatn-arabic.woff2')
    && css.includes('fonts/plus-jakarta-sans-latin.woff2'));
  check('built tailwind.css contains the token utilities',
    builtCss.includes('.bg-surface') && builtCss.includes('.text-on-surface')
    && builtCss.includes('font-headline-md') && builtCss.includes('.dark'));

  // 17. BUG 14 + 15 — splash shows ~3s and has a tidy, polished layout
  check('splash timeout is ~3s in app.js (bug #14)',
    /setTimeout\([\s\S]*?,\s*3000\)/.test(appJs) && appJs.includes('removeSplash'));
  check('splash fades via transitionend to display:none (bug #15)',
    appJs.includes("addEventListener('transitionend'"));
  check('splash layout is tidy: glow + text block + dots (bug #15)',
    document.querySelector('#splash .mv-splash-glow')
    && document.querySelector('#splash .mv-splash-text')
    && document.querySelector('#splash .mv-splash-title')
    && document.querySelector('#splash .mv-splash-sub')
    && document.querySelector('#splash .mv-splash-dots'));

  // 18. BUG 16 — standard document scrolling (no flex body, block screens)
  check('body is not a flex column (bug #16)', !document.body.className.includes('flex'));
  check('.screen.active displays as block (bug #16)', css.includes('.screen.active { display: block; }'));
  check('html/body declare overflow-y: auto (bug #16)', css.includes('overflow-y: auto'));
  for (const id of ['screen-home', 'screen-servers', 'screen-settings', 'screen-profile']) {
    const main = document.querySelector(`#${id} main`);
    check(`${id} main clears the fixed bottom nav (pb-28)`, main && main.className.includes('pb-28'));
  }

  // 19. BUG 17 — shield is gone; the "M" mark is everywhere
  check('no shield SVG path remains in index.html (bug #17)', !html.includes('M12 2l8 3v6c0 5-3.5 9.4-8 11'));
  check('no shield material icon remains (bug #17)', !html.includes('>shield<'));
  check('M mark used in splash, login, 3 headers + home header (bug #17)',
    (html.match(/mv-m-grad-/g) || []).length >= 6, `found ${(html.match(/mv-m-grad-/g) || []).length}`);
  check('Meta logo wordmark still in all three sub-headers (bug #17)',
    document.querySelectorAll('svg[aria-label="Meta logo"]').length === 3);
  check('bottom-nav home tab uses an inline home SVG, not the shield (bug #17)',
    !!document.querySelector('#bottom-nav [data-nav="home"] svg'));

  // 20. BUG 18 — the accent really re-themes in BOTH light and dark mode.
  // Replicates the real cascade: built tailwind.css first, then the inline
  // token <style> (which loads after it in index.html).
  {
    const st = document.createElement('style');
    st.textContent = builtCss;
    const inline = document.querySelector('head style');
    inline.parentNode.insertBefore(st, inline);
    const primary = () => window.getComputedStyle(document.documentElement).getPropertyValue('--mv-primary').trim();
    check('accent mint/light resolves to mint (bug #18)', primary() === '#006c4c', `got ${primary()}`);
    document.documentElement.setAttribute('data-accent', 'blue');
    check('accent blue/LIGHT re-themes --mv-primary (bug #18)', primary() === '#1d4ed8', `got ${primary()}`);
    document.documentElement.classList.add('dark');
    check('accent blue/DARK re-themes --mv-primary (bug #18)', primary() === '#60a5fa', `got ${primary()}`);
    document.documentElement.setAttribute('data-accent', 'mint');
    check('accent mint/DARK resolves to mint (bug #18)', primary() === '#5fd6ae', `got ${primary()}`);
    document.documentElement.classList.remove('dark');
    document.documentElement.removeAttribute('data-accent');
  }
  // 20b. BUG 18 ext — no leftover green on accent surfaces in the built CSS.
  // The only allowed green hex is the mint swatch dot utility (.bg-[#2dbe8c]).
  {
    const flat = builtCss.replace(/\s+/g, '');
    const bad = ['#006c4c', '#f0fcf6', '#e4f1ea', '#eaf7f0', '#0b1512', '#131e1a',
      '#3d4a42', '#6c7a72', '#bbcac0', 'rgba(0,108,76'].filter((s) => flat.includes(s));
    check('built CSS has no leftover green on accent surfaces (bug #18 ext)', bad.length === 0, bad.join(', '));
    check('the one green in built CSS is the mint swatch utility only',
      (flat.match(/#2dbe8c/g) || []).length === 1);
  }

  // 21. BUG 19 — connected rippling rings are bright and glowing
  check('connected rings use a strong border + glow (bug #19)',
    css.includes('--mv-primary-container) 88%') && css.includes('box-shadow: 0 0 18px'));

  console.log(failures === 0 ? '\nALL SMOKE TESTS PASSED' : `\n${failures} SMOKE TEST(S) FAILED`);
  process.exit(failures === 0 ? 0 : 1);
})().catch((e) => { console.error('HARNESS ERROR', e); process.exit(2); });
